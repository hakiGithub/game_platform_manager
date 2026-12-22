package com.gameplatform.steam302;

import com.gameplatform.hostaccess.CommandResult;

import com.gameplatform.util.SudoAwareSshRunner;
import com.gameplatform.common.exception.BusinessException;
import com.gameplatform.config.Steam302Properties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * Steam302 安装执行器（任务中心异步调用）
 *
 * <p>步骤：探测 Docker → 解析镜像（本地有则免拉取）→ 建数据目录 →
 * 起容器（host 网络 + /etc/hosts 读写挂载 + 数据卷）→ 等待 CLI 自签证书生成 →
 * 按发行版信任 CA 到宿主机信任库。docker 命令权限被拒时自动经 sudo 提权重试。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class Steam302InstallExecutor {

    /** docker pull 单独放宽（国内网络拉镜像较慢） */
    private static final long PULL_TIMEOUT_MS = 10 * 60 * 1000L;
    /** docker 命令的常规超时 */
    private static final long DOCKER_TIMEOUT_MS = 60_000;
    /** 信任库安装命令可能较慢（重建信任链） */
    private static final long TRUST_TIMEOUT_MS = 120_000;
    /** 证书探测（openssl 握手）超时 */
    private static final long PROBE_TIMEOUT_MS = 20_000;
    /** docker registry 的 SNI，用于探测 443 实际提供的证书 */
    private static final String PROBE_SERVER_NAME = "registry-1.docker.io";
    /** 需要建立 certs.d 信任的 registry 域名（blob 走 cloudflare） */
    private static final String[] DOCKER_REGISTRY_HOSTS = {
            "registry-1.docker.io",
            "auth.docker.io",
            "production.cloudflare.docker.com",
    };
    /** 系统信任库落地路径（文件名固定，isCertTrusted 依赖它判定状态） */
    private static final String TRUST_STORE_DEB =
            "/usr/local/share/ca-certificates/steam302-steamcommunityCA.crt";
    private static final String TRUST_STORE_RHEL =
            "/etc/pki/ca-trust/source/anchors/steam302-steamcommunityCA.pem";

    private final Steam302Properties props;
    private final SudoAwareSshRunner runner;
    private final Steam302HostsSync hostsSync;

    /**
     * 安装进度监听（TaskContext 适配）
     */
    public interface ProgressListener {
        void onProgress(int percent, String message);

        void onLog(String message);

        boolean isCancelled();
    }

    public void execute(Long hostId, ProgressListener progress) {
        String image = props.getImage();
        String dataDir = props.getDataDir();
        String container = props.getContainerName();

        progress.onProgress(5, "探测 Docker 环境");
        CommandResult dockerVersion = runDocker(hostId, "docker version --format '{{.Server.Version}}'", DOCKER_TIMEOUT_MS);
        if (!dockerVersion.isSuccess()) {
            throw new BusinessException("主机未安装 Docker 或当前账号无权访问（"
                    + firstLine(dockerVersion.getError()) + "），请先安装 Docker");
        }
        progress.onLog("Docker 版本: " + firstLine(dockerVersion.getOutput()));

        progress.onProgress(15, "解析镜像 " + image);
        CommandResult inspect = runDocker(hostId, "docker image inspect " + image, DOCKER_TIMEOUT_MS);
        if (!inspect.isSuccess()) {
            progress.onLog("本地无镜像，开始拉取（可能耗时较长）...");
            CommandResult pull = runDocker(hostId, "docker pull " + image, PULL_TIMEOUT_MS);
            if (!pull.isSuccess()) {
                throw new BusinessException("拉取镜像失败: " + image + " - " + firstLine(pull.getError()));
            }
        } else {
            progress.onLog("使用本地已有镜像");
        }

        progress.onProgress(40, "准备数据目录 " + dataDir);
        CommandResult mkdir = runner.runPrivileged(hostId,
                "mkdir -p " + dataDir, DOCKER_TIMEOUT_MS);
        if (!mkdir.isSuccess()) {
            throw new BusinessException("创建数据目录失败: " + dataDir + " - " + firstLine(mkdir.getError()));
        }

        progress.onProgress(50, "清理旧容器");
        runDocker(hostId, "docker rm -f " + container, DOCKER_TIMEOUT_MS);

        progress.onProgress(55, "启动容器");
        // 注意：不挂载 /etc/hosts——CLI 的 rename 原子替换对单文件挂载点必然 EBUSY，
        // hosts 劫持由 Steam302HostsSync 在宿主机侧管理（ADR-0019 修订）
        String runCmd = "docker run -d --name " + container
                + " --restart unless-stopped"
                + " --network host"
                + " -v " + dataDir + ":/data"
                + " " + image;
        CommandResult run = runDocker(hostId, runCmd, DOCKER_TIMEOUT_MS);
        if (!run.isSuccess()) {
            throw new BusinessException("启动容器失败: " + firstLine(run.getError()));
        }

        progress.onProgress(70, "等待证书生成");
        String caPath = dataDir + "/steamcommunityCA.pem";
        boolean certReady = false;
        long deadline = System.currentTimeMillis() + props.getCertWaitTimeoutSeconds() * 1000;
        while (System.currentTimeMillis() < deadline) {
            if (progress.isCancelled()) {
                throw new BusinessException("安装任务已取消");
            }
            CommandResult check = runner.run(hostId, "test -f " + caPath, 10_000);
            if (check.isSuccess()) {
                certReady = true;
                break;
            }
            try {
                Thread.sleep(2000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new BusinessException("安装任务被中断");
            }
        }
        if (!certReady) {
            throw new BusinessException("等待证书生成超时（" + props.getCertWaitTimeoutSeconds()
                    + "s），请检查容器日志: docker logs " + container);
        }

        progress.onProgress(85, "关闭工具自动改写 hosts");
        ensurePlatformManagedHosts(hostId, dataDir, progress);

        progress.onProgress(88, "停止容器并写入 hosts 劫持条目");
        CommandResult stop = runDocker(hostId,
                "docker stop " + container, DOCKER_TIMEOUT_MS);
        if (!stop.isSuccess()) {
            throw new BusinessException("写入 hosts 前停止容器失败: " + firstLine(stop.getError()));
        }
        int synced = hostsSync.syncFromCaddyfile(hostId);
        progress.onLog(synced >= 0 ? "已写入 " + synced + " 条 hosts 劫持条目"
                : "hosts 劫持条目已就绪（无变化）");

        progress.onProgress(92, "重新启动容器并等待代理就绪");
        CommandResult start = runDocker(hostId,
                "docker start " + container, DOCKER_TIMEOUT_MS);
        if (!start.isSuccess()) {
            throw new BusinessException("hosts 写入后启动容器失败: " + firstLine(start.getError()));
        }
        awaitProxyReady(hostId);

        // 信任必须建立在「443 实际在用的那份 CA」上：端口可能被另一个 Steam302 实例占着，
        // 那时装 dataDir 里的静态 CA 会让所有经代理的 docker pull 报 x509 unknown authority。
        progress.onProgress(95, "确认 443 实际使用的 CA 并建立信任");
        String servingCa = resolveServingCa(hostId, caPath, progress);
        String trustWarning = trustCertificateToStore(hostId, servingCa);
        if (trustWarning != null) {
            progress.onLog(trustWarning);
        }
        progress.onLog(trustDockerDaemon(hostId, servingCa));
        progress.onLog(verifyDockerRegistryTrust(hostId, progress));
        hostsSync.verifyCurrentMode(hostId);

        progress.onProgress(100, "安装完成");
        progress.onLog("Steam302 部署完成，容器: " + container + "，数据目录: " + dataDir);
    }

    /**
     * 平台在宿主机侧管理 hosts，工具自身的 Auto_Modify_Hosts 必须关闭。
     *
     * <p>否则 CLI 会周期性尝试改写 /etc/hosts；在 WSL 的 hosts 挂载/rename 场景下
     * 会反复失败，并把平台写入的 LAN 条目覆盖回 127.0.0.1，造成状态与实际不一致。</p>
     */
    private void ensurePlatformManagedHosts(Long hostId, String dataDir, ProgressListener progress) {
        String iniPath = dataDir + "/S302.ini";
        CommandResult current = runner.run(hostId, "cat " + iniPath, DOCKER_TIMEOUT_MS);
        if (!current.isSuccess()) {
            throw new BusinessException("读取 S302.ini 失败，无法关闭自动改写 hosts: " + firstLine(current.getError()));
        }
        String content = current.getOutput();
        // 先判断"有没有这一项"，不能拿"内容是否变化"当存在性判据：
        // 已经等于 Auto_Modify_Hosts = 0 时替换结果与原文件相同，会被误判成缺项而安装失败。
        if (!content.matches("(?s).*(?m)^Auto_Modify_Hosts\\s*=.*")) {
            throw new BusinessException("S302.ini 缺少 Auto_Modify_Hosts 配置项，无法保证平台独占 hosts 管理"
                    + "；remediation: 检查 " + iniPath + " 是否为完整的 Steam302 配置，"
                    + "或重新安装 Steam302 后重试");
        }
        String updated = content.replaceAll(
                "(?m)^Auto_Modify_Hosts\\s*=.*$",
                "Auto_Modify_Hosts            = 0");
        if (updated.equals(content)) {
            progress.onLog("Auto_Modify_Hosts 已为 0，hosts 由平台统一管理");
            return;
        }
        runner.writeFilePrivileged(hostId, iniPath, updated, DOCKER_TIMEOUT_MS);
        progress.onLog("已关闭 Auto_Modify_Hosts，hosts 由平台统一管理");
    }

    /**
     * 将「实际在服务的 CA」装入宿主机信任库；返回 null 表示成功，否则返回可容忍的警告文案。
     *
     * <p>固定文件名 {@code steam302-steamcommunityCA.crt/.pem}，{@code isCertTrusted}
     * 依赖它判定状态，换名会让状态显示为未信任。</p>
     */
    private String trustCertificateToStore(Long hostId, String caPath) {
        CommandResult deb = runner.runPrivileged(hostId,
                "test -d /usr/local/share/ca-certificates && echo DEB", 10_000);
        CommandResult rhel = runner.runPrivileged(hostId,
                "test -d /etc/pki/ca-trust/source/anchors && echo RHEL", 10_000);

        String trustCmd;
        String distro;
        if (deb.isSuccess() && deb.getOutput().contains("DEB")) {
            distro = "Debian/Ubuntu";
            // 源可能已经是信任库里的同名文件（resolveServingCa 从信任库挑中它时），
            // cp 同文件会报 "are the same file" 并让整个信任步骤失败。
            trustCmd = "if [ \"$(readlink -f " + caPath + ")\" != \"$(readlink -f "
                    + TRUST_STORE_DEB + ")\" ]; then cp " + caPath + " " + TRUST_STORE_DEB + "; fi"
                    + " && update-ca-certificates";
        } else if (rhel.isSuccess() && rhel.getOutput().contains("RHEL")) {
            distro = "RHEL/CentOS";
            trustCmd = "if [ \"$(readlink -f " + caPath + ")\" != \"$(readlink -f "
                    + TRUST_STORE_RHEL + ")\" ]; then cp " + caPath + " " + TRUST_STORE_RHEL + "; fi"
                    + " && update-ca-trust extract";
        } else {
            return "未识别的发行版信任库，CA 证书未自动信任；请手动安装 " + caPath;
        }

        CommandResult trust = runner.runPrivileged(hostId, trustCmd, TRUST_TIMEOUT_MS);
        if (!trust.isSuccess()) {
            return "CA 证书信任失败（" + distro + "）: " + firstLine(trust.getError())
                    + "；请手动安装 " + caPath;
        }
        log.info("CA 证书已信任: hostId={}, distro={}", hostId, distro);
        return null;
    }

    /**
     * 为 dockerd 单独建立 certs.d 信任：Go 程序只在进程启动时加载系统信任库，
     * 主机上先于本安装存在的 dockerd 不会感知新装的 CA（pull 报 x509 unknown authority）。
     * certs.d 由 docker 按次读取，无需重启 daemon。
     *
     * <p>{@code caPath} 必须是「443 实际在用的那份 CA」——不是安装包里的静态
     * {@code steamcommunityCA.pem}。容器重建/换实例后该文件可能是旧 CA，
     * 装错会让所有经代理的 pull 失败，而且报错只说 unknown authority，很难归因。</p>
     */
    private String trustDockerDaemon(Long hostId, String caPath) {
        CommandResult check = runner.run(hostId, "test -f " + caPath + " && echo YES", 10_000);
        if (!check.isSuccess() || !check.getOutput().contains("YES")) {
            return "CA 证书不存在，跳过 dockerd 信任配置: " + caPath;
        }
        CommandResult hasDocker = runner.run(hostId, "test -d /etc/docker && echo YES", 10_000);
        if (!hasDocker.isSuccess() || !hasDocker.getOutput().contains("YES")) {
            return "未检测到 /etc/docker，跳过 dockerd 信任配置";
        }
        String cmd = "for r in " + String.join(" ", DOCKER_REGISTRY_HOSTS) + "; do"
                + " mkdir -p /etc/docker/certs.d/$r && cp " + caPath + " /etc/docker/certs.d/$r/ca.crt; done;"
                + " md5sum " + caPath + " | cut -d' ' -f1";
        CommandResult r = runner.runPrivileged(hostId, cmd, 30_000);
        if (!r.isSuccess()) {
            return "dockerd certs.d 信任配置失败: " + firstLine(r.getError());
        }
        String want = r.getOutput() == null ? "" : r.getOutput().strip();
        // 装完回读，确认 certs.d 里确实是我们认为的那份 CA（挂载/权限问题会让 cp 静默失效）
        CommandResult back = runner.runPrivileged(hostId,
                "md5sum /etc/docker/certs.d/" + PROBE_SERVER_NAME + "/ca.crt | cut -d' ' -f1", 10_000);
        String got = back.isSuccess() && back.getOutput() != null ? back.getOutput().strip() : "";
        if (!want.isEmpty() && !want.equals(got)) {
            return "dockerd certs.d 写入校验失败（expected=" + want + ", actual=" + got
                    + "）；remediation: 检查 /etc/docker/certs.d 是否只读或由其他工具管理";
        }
        return "已为 dockerd 配置 certs.d 信任（" + DOCKER_REGISTRY_HOSTS.length + " 个域名，CA 校验通过）";
    }

    /**
     * 等待代理端口就绪（host 网络下工具的端口转发监听 80/443）。
     *
     * <p>就绪判据是「能建立 TLS 连接」，不是「ss 里有监听」。WSL 的 mirrored
     * 网络模式下 443 可能由宿主侧进程（Windows 上的 Steam302）提供服务，
     * 此时 WSL 内部的 {@code ss -tln} 看不到该监听，但连接完全可用；
     * 只看 ss 会误判成未就绪。</p>
     *
     * <p>必须硬失败：443 不可用时 hosts 劫持已写好，流量会指向不存在的代理，
     * 表现为「curl/拉镜像直接 connection refused」。以前只 WARN 放过，
     * 安装任务会显示成功但加速实际不可用。</p>
     */
    private void awaitProxyReady(Long hostId) {
        long deadline = System.currentTimeMillis() + 30_000;
        while (System.currentTimeMillis() < deadline) {
            if (isProxyReachable(hostId)) {
                return;
            }
            try {
                Thread.sleep(2000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new BusinessException("安装任务被中断");
            }
        }
        CommandResult d = runner.run(hostId,
                "ss -tlnp 2>/dev/null | grep -E ':(443|80) ' || true", 10_000);
        String listening = d.isSuccess() && d.getOutput() != null ? d.getOutput().strip() : "";
        throw new BusinessException("Steam302 重启后 443 无法连接，加速不可用"
                + (listening.isEmpty() ? "（宿主 443 无监听）" : "（当前监听: " + firstLine(listening) + "）")
                + "；remediation: 确认 443/80 未被其他进程占用"
                + "（WSL mirrored 网络下 Windows 侧的 Steam302 会占住这两个端口，"
                + "本实例容器将 bind 失败；两者只能有一个在服务），"
                + "并检查容器日志: docker logs " + props.getContainerName());
    }

    /** 443 是否可建 TLS 连接（兼容 ss 看不到宿主侧监听的情况） */
    private boolean isProxyReachable(Long hostId) {
        String cmd = "if command -v openssl >/dev/null 2>&1; then"
                + " echo | timeout 5 openssl s_client -connect 127.0.0.1:443 -servername "
                + PROBE_SERVER_NAME + " >/dev/null 2>&1 && echo REACHABLE;"
                + " elif command -v curl >/dev/null 2>&1; then"
                + " curl -sk -o /dev/null -m 5 https://127.0.0.1:443/ && echo REACHABLE;"
                + " else (ss -tln 2>/dev/null || netstat -tln 2>/dev/null) | grep -q ':443 ' && echo REACHABLE;"
                + " fi";
        CommandResult r = runner.run(hostId, cmd, PROBE_TIMEOUT_MS);
        return r.isSuccess() && r.getOutput() != null && r.getOutput().contains("REACHABLE");
    }

    /**
     * 实测 docker pull 是否真的信得过代理改写的 registry，必要时重启 dockerd。
     *
     * <p>两个实测结论决定这里必须做「真拉取 + 可能重启」而不是只写文件：</p>
     * <ul>
     *   <li>{@code /etc/docker/certs.d} 在部分安装形态下**完全不生效**
     *       （本仓库验证机：写对写错都无影响，只有系统信任库 + 重启 dockerd 才改变行为）；</li>
     *   <li>dockerd 只在启动时加载系统信任库，{@code update-ca-certificates}
     *       之后不重启，新 CA 不会被感知。</li>
     * </ul>
     *
     * <p>重启策略：默认**不**自动重启 dockerd（会连带重启主机所有容器，超出安装任务
     * 的授权范围），改为抛出带可照做指引的错误；把
     * {@code game-platform.steam302.restart-docker-on-cert-mismatch} 设为 true 才自动重启。</p>
     */
    private String verifyDockerRegistryTrust(Long hostId, ProgressListener progress) {
        String probe = probeRegistryPull(hostId);
        if (probe == null) {
            log.info("docker registry 信任探测通过: hostId={}", hostId);
            return "docker pull 探测通过（registry-1.docker.io 证书已被信任）";
        }
        String manualFix = "在宿主机执行 sudo systemctl restart docker"
                + "（dockerd 只在启动时加载系统信任库，update-ca-certificates 之后不重启不会生效），"
                + "然后重试 docker pull 验证";
        if (!props.isRestartDockerOnCertMismatch()) {
            // 区分两种失败：CA 已装对（只差重启） vs CA 本身没装对
            boolean caInstalled = isCaTrustedBySystem(hostId);
            throw new BusinessException((caInstalled
                    ? "CA 已正确安装，但 dockerd 尚未加载它（dockerd 只在启动时读系统信任库）："
                    : "docker pull 仍不受信任（CA 可能未正确安装）：")
                    + probe
                    + "；remediation: " + manualFix
                    + "；如需平台自动重启，设置 game-platform.steam302.restart-docker-on-cert-mismatch=true");
        }
        progress.onLog("docker pull 探测失败，自动重启 dockerd 以加载新 CA: " + probe);
        CommandResult restart = runner.runPrivileged(hostId,
                "systemctl restart docker || service docker restart", DOCKER_TIMEOUT_MS);
        if (!restart.isSuccess()) {
            throw new BusinessException("docker pull 仍不可用（" + probe + "），且重启 dockerd 失败: "
                    + firstLine(restart.getError()) + "；remediation: " + manualFix);
        }
        String after = probeRegistryPull(hostId);
        if (after == null) {
            return "重启 dockerd 后 docker pull 探测通过";
        }
        throw new BusinessException("重启 dockerd 后 docker pull 仍失败（" + after + "）"
                + "；remediation: 确认 443 代理正常工作（curl -I https://registry-1.docker.io/v2/），"
                + "并核对 /etc/docker/certs.d 与系统信任库装的是同一份 CA");
    }

    /** 系统信任库里是否已有 Steam302 的 CA（用于区分「只差重启」与「CA 没装对」） */
    private boolean isCaTrustedBySystem(Long hostId) {
        CommandResult r = runner.runPrivileged(hostId,
                "grep -l 'Steamcommunity302' /etc/ssl/certs/*.pem 2>/dev/null | head -1", 10_000);
        if (r.isSuccess() && r.getOutput() != null && !r.getOutput().isBlank()) {
            return true;
        }
        CommandResult dir = runner.runPrivileged(hostId,
                "test -f /usr/local/share/ca-certificates/steam302-steamcommunityCA.crt -o"
                        + " -f /etc/pki/ca-trust/source/anchors/steam302-steamcommunityCA.pem"
                        + " && echo YES", 10_000);
        return dir.isSuccess() && dir.getOutput() != null && dir.getOutput().contains("YES");
    }

    /**
     * 用一个不存在的 tag 探测 registry 连通与证书信任。
     *
     * <p>镜像名必须**不带** registry 前缀：写 {@code registry-1.docker.io/library/xxx}
     * 时 docker 走的是完全不同的解析路径，实测返回 {@code 502 Bad Gateway}
     * 而不做 TLS 校验，会把"证书没装对"误判成探测通过。只有裸名
     * （{@code library/xxx}）才会真正去连 Docker Hub 并走证书链校验。</p>
     *
     * @return null 表示证书链与连通都 OK，否则返回失败摘要
     */
    private String probeRegistryPull(Long hostId) {
        String cmd = "docker pull library/alpine:__steam302_probe__ 2>&1 | tail -1";
        CommandResult r = runDocker(hostId, cmd, 60_000);
        String out = (r.getOutput() == null ? "" : r.getOutput())
                + (r.getError() == null ? "" : r.getError());
        if (out.contains("x509") || out.contains("certificate signed by unknown authority")
                || out.contains("tls: failed to verify")) {
            return "TLS 证书不受信任: " + firstLine(out);
        }
        if (out.contains("connection refused") || out.contains("no such host")
                || out.contains("dial tcp") || out.contains("502")
                || out.contains("503") || out.contains("Bad Gateway")) {
            return "无法连到 registry（代理未就绪或上游不可用）: " + firstLine(out);
        }
        // 只有明确的「manifest/tag 不存在」才算链路通；其余一律视为未通过，
        // 避免把未知错误当成成功（曾因把 502 当通过而误报安装成功）。
        if (out.contains("manifest unknown") || out.contains("not found")
                || out.contains("pull access denied") || out.contains("unauthorized")) {
            return null;
        }
        return "探测结果无法判定，视为未通过: " + firstLine(out);
    }

    /**
     * 找出「443 上实际提供 TLS 的那份 CA」，返回它在宿主机上的路径。
     *
     * <p>踩过的坑：443 被另一个 Steam302 实例（WSL mirrored 网络下 Windows 侧那份最常见）
     * 占着时，本实例容器 bind 失败，但「443 在监听」判定照样通过；此前装的是本实例
     * dataDir 里那份静态 CA，而握手拿到的是别人的证书 → 所有经代理的 docker pull
     * 都报 {@code x509: certificate signed by unknown authority}，且报错不含任何
     * 归属线索，极难归因。</p>
     *
     * <p>做法：抓 443 叶子证书的 Authority Key Identifier，在候选 CA 里找
     * Subject Key Identifier 相同的那个。命中别的实例的 CA 时回报并采用它
     * （此时该实例才是真正在服务的代理）；一个都对不上则硬失败。</p>
     */
    private String resolveServingCa(Long hostId, String caPath, ProgressListener progress) {
        String servingAki = null;
        long deadline = System.currentTimeMillis() + 30_000;
        while (System.currentTimeMillis() < deadline) {
            servingAki = fetchServingCaAki(hostId);
            if (servingAki != null) {
                break;
            }
            try {
                Thread.sleep(2000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new BusinessException("安装任务被中断");
            }
        }
        if (servingAki == null) {
            throw new BusinessException("无法探测 443 上的 TLS 证书（openssl 不可用或握手失败）"
                    + "；remediation: 在宿主机执行 openssl s_client -connect 127.0.0.1:443 "
                    + "-servername " + PROBE_SERVER_NAME + " 排查");
        }

        // 候选顺序：本实例 dataDir 的 CA 优先，其次系统信任库里的 Steam302 系列 CA
        CommandResult list = runner.run(hostId,
                "ls /usr/local/share/ca-certificates/*.crt /usr/local/share/ca-certificates/*.pem"
                        + " /etc/pki/ca-trust/source/anchors/*.pem 2>/dev/null || true", 10_000);
        java.util.List<String> candidates = new java.util.ArrayList<>();
        candidates.add(caPath);
        if (list.isSuccess() && list.getOutput() != null) {
            for (String line : list.getOutput().split("\n")) {
                String p = line.strip();
                if (!p.isEmpty() && p.toLowerCase().contains("steam") && !candidates.contains(p)) {
                    candidates.add(p);
                }
            }
        }

        for (String candidate : candidates) {
            String ski = readCertKeyId(hostId, "openssl x509 -in " + candidate,
                    "Subject Key Identifier");
            if (ski == null || !ski.equalsIgnoreCase(servingAki)) {
                continue;
            }
            if (candidate.equals(caPath)) {
                log.info("Steam302 443 证书校验通过: hostId={}, keyId={}", hostId, servingAki);
            } else {
                progress.onLog("注意：443 由另一个 Steam302 实例提供服务，改用其 CA: " + candidate
                        + "（keyId=" + servingAki + "）；本实例容器可能未能绑定 80/443，"
                        + "若需由本实例代理，请先停掉占用端口的实例");
                log.warn("443 服务方 CA 与 dataDir CA 不一致: hostId={}, 采用={}, dataDirCa={}",
                        hostId, candidate, caPath);
            }
            return candidate;
        }

        throw new BusinessException("443 上的证书找不到对应 CA（AKI=" + servingAki + "），"
                + "无法为 dockerd 建立正确信任；已尝试: " + String.join(", ", candidates)
                + "；remediation: 停掉占用 80/443 的其他 Steam302 实例后重装，"
                + "或手动把签发该证书的 CA 放进 /etc/docker/certs.d/"
                + PROBE_SERVER_NAME + "/ca.crt");
    }

    /** 取 443 上 TLS 叶子的 Authority Key Identifier（去掉冒号与空白），失败返回 null */
    private String fetchServingCaAki(Long hostId) {
        String cmd = "if ! command -v openssl >/dev/null 2>&1; then echo NO_OPENSSL; exit 0; fi;"
                + " openssl s_client -connect 127.0.0.1:443 -servername " + PROBE_SERVER_NAME
                + " </dev/null 2>/dev/null | openssl x509 -noout -text 2>/dev/null"
                + " | grep -A1 'Authority Key Identifier' | tail -1";
        return normalizeKeyId(hostId, cmd);
    }

    /** 从证书文件里读指定 Key Identifier 扩展 */
    private String readCertKeyId(Long hostId, String prefix, String extension) {
        String cmd = "if ! command -v openssl >/dev/null 2>&1; then echo NO_OPENSSL; exit 0; fi;"
                + " " + prefix + " -noout -text 2>/dev/null | grep -A1 '" + extension + "' | tail -1";
        return normalizeKeyId(hostId, cmd);
    }

    private String normalizeKeyId(Long hostId, String command) {
        CommandResult r = runner.run(hostId, command, PROBE_TIMEOUT_MS);
        if (!r.isSuccess()) {
            return null;
        }
        String v = r.getOutput() == null ? "" : r.getOutput().replace(":", "").replaceAll("\\s", "");
        return v.matches("[0-9A-Fa-f]{8,}") ? v.toUpperCase() : null;
    }

    /**
     * 执行 docker 命令：先直跑，权限被拒（不在 docker 组）时经 sudo 提权重试
     */
    private CommandResult runDocker(Long hostId, String command, long timeoutMs) {
        CommandResult direct = runner.run(hostId, command, timeoutMs);
        if (direct.isSuccess()) {
            return direct;
        }
        String err = direct.getError() == null ? "" : direct.getError();
        if (err.contains("permission denied") || err.contains("Permission denied")) {
            return runner.runPrivileged(hostId, command, timeoutMs);
        }
        return direct;
    }

    private String firstLine(String s) {
        if (s == null || s.isBlank()) {
            return "未知错误";
        }
        return s.strip().split("\n")[0];
    }
}
