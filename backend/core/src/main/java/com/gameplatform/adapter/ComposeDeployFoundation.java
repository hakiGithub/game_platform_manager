package com.gameplatform.adapter;

import com.gameplatform.entity.Host;
import com.gameplatform.hostaccess.CommandResult;
import lombok.extern.slf4j.Slf4j;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Compose 编排的共享实现。
 *
 * <p>「用 Compose 编排一台游戏服务器」这套规则只有一份实现，住在这里；
 * {@link DockerComposeAdapter} 与 {@link LinuxGsmDockerAdapter} 退化为两种
 * <b>风味</b>（flavour）——只回答「我的模板从哪来、我有哪些额外注入、我的默认
 * 目录前缀是什么」，不再各自持有一份副本。
 *
 * <p>本类拥有的规则（改动只需改这里）：
 * <ul>
 *   <li>项目名与工作目录解析（含 {@code ~} 展开）</li>
 *   <li>Compose 命令探测与回退（{@code docker compose} → {@code docker-compose}）</li>
 *   <li>compose 文件规范化管线：顶级 volumes 声明 → 端口映射注入 → 风味注入 → 宿主机证书挂载</li>
 *   <li>compose 文件与 .env 文件的远程写入</li>
 *   <li>{@code start / stop / logs / uninstall / cleanup} 的项目级命令编排</li>
 *   <li>.env 内容生成、ANSI 剥离、SSH 错误摘要</li>
 * </ul>
 *
 * <p>曾经只长在一种风味上的「通用」行为（日志取回的 shortname 兜底、端口映射注入、
 * 必需 CA 证书挂载）现已上提为两种风味共有：修一次「日志取回」不该只到达一种部署类型。
 *
 * <p>与 ADR-0010（资源覆盖）、ADR-0020（重启语义）的关系：这两条规则的落点在本类
 * 的接口方法上，而不是在风味上，避免再次出现「一种部署方式改了、另一种没改」。
 *
 * @see ComposeFlavour
 */
@Slf4j
public abstract class ComposeDeployFoundation extends AbstractDeployAdapter {

    /** Compose 编排固定写这个文件名，两种风味一致。 */
    protected static final String COMPOSE_FILE = "docker-compose.yml";

    /**
     * 主机级 Compose 命令缓存：hostId → 实际命令（"docker compose" 或 "docker-compose"）。
     * 避免每次部署都重复探测同一台主机。
     */
    private final ConcurrentHashMap<Long, String> composeCommandCache = new ConcurrentHashMap<>();

    // ==================== 风味契约 ====================

    /**
     * 默认项目名前缀。实际项目名 = {@code 前缀 + instanceId}，
     * 用户显式给了 {@code config.projectName} 时以用户值为准。
     */
    protected abstract String projectNamePrefix();

    /**
     * 未指定 {@code config.workDir} / {@code config.installPath} 时的默认工作目录模板。
     *
     * @param instanceId 实例ID
     * @return 默认工作目录（可含 {@code ~} 前缀，由 {@link #resolveWorkDir} 展开）
     */
    protected abstract String defaultWorkDir(Long instanceId);

    /**
     * 风味专属的 compose 内容注入。默认不注入。
     *
     * <p>在顶级 volumes 声明之后、端口映射与宿主机证书挂载之前执行。
     *
     * @param content compose 内容
     * @param config  部署配置
     * @return 注入后的内容
     */
    protected String injectFlavourMounts(String content, Map<String, Object> config) {
        return content;
    }

    // ==================== 风味开关 ====================

    /** 风味名称，用于进度/错误文案（如「Docker Compose」「LinuxGSM Docker」）。 */
    protected abstract String flavourLabel();

    /**
     * 是否需要按 user 端口覆盖注入 {@code ports:}。
     *
     * <p>只对「模板默认 {@code network_mode: host}」的风味有意义；bridge 风味由模板自己
     * 声明端口，再注入会造成重复映射。默认关闭。
     */
    protected boolean injectsPortMappings() {
        return false;
    }

    /**
     * 是否需要无条件注入宿主机 CA 证书挂载。
     *
     * <p>用于 entrypoint 必须访问外网下载框架的镜像；与 {@code mountHostCerts} 无关。默认关闭。
     */
    protected boolean requiresHostCaCert() {
        return false;
    }

    /**
     * compose 文件写入后执行风味专属后置动作（如资源 override）。默认没有。
     *
     * @param host     远程主机
     * @param workDir  远程工作目录
     * @param config   部署配置
     * @param template compose 模板原文
     */
    protected void afterComposeUpload(Host host, String workDir, Map<String, Object> config, String template) {
        // 默认无
    }

    /**
     * 编排（compose）日志里选服务的兜底键：{@code serviceName} → {@code shortname} → 全部服务。
     *
     * <p>这个兜底曾只长在一种风味上，导致「日志取回」的修复只到达一种部署类型。
     * 现在两种风味共用同一条链：模板作者习惯写哪个键都能取到日志。
     */
    protected String logServiceName(Map<String, Object> config) {
        return getConfigString(config, "serviceName", getConfigString(config, "shortname", ""));
    }

    // ==================== 生命周期编排（两种风味共用一份） ====================

    /**
     * {@code compose start}。容器可能停在 {@code exited}，{@code start} 对它有效。
     */
    public boolean startProject(Long instanceId, Map<String, Object> config) {
        ComposeProject project = composeProject(instanceId, config);
        if (project == null) {
            return false;
        }
        CommandResult result = executeCommand(project.host(),
                String.format("cd %s && COMPOSE_HTTP_TIMEOUT=300 %s -p %s start",
                        project.workDir(), project.composeCmd(), project.projectName()), 60000);
        return result.isSuccess();
    }

    /**
     * {@code compose stop}（停止并保留容器，与 docker 类部署语义一致）。
     */
    public boolean stopProject(Long instanceId, Map<String, Object> config) {
        ComposeProject project = composeProject(instanceId, config);
        if (project == null) {
            return false;
        }
        CommandResult result = executeCommand(project.host(),
                String.format("cd %s && COMPOSE_HTTP_TIMEOUT=300 %s -p %s stop",
                        project.workDir(), project.composeCmd(), project.projectName()), 120000);
        return result.isSuccess();
    }

    /**
     * 项目日志（{@code compose logs --no-color --tail N}）。
     *
     * <p>服务名解析与 ANSI 剥离都走本类，两种风味得到同一份日志取回行为。
     */
    public String projectLogs(Long instanceId, Map<String, Object> config, int lines) {
        ComposeProject project = composeProject(instanceId, config);
        if (project == null) {
            return "";
        }
        String serviceName = logServiceName(config);
        String serviceArg = serviceName.isEmpty() ? "" : " " + serviceName;

        // 使用 --no-color 禁用 ANSI 颜色控制字符，避免前端显示乱码
        CommandResult result = executeCommand(project.host(),
                String.format("cd %s && COMPOSE_HTTP_TIMEOUT=300 %s -p %s logs --no-color --tail %d%s",
                        project.workDir(), project.composeCmd(), project.projectName(), lines, serviceArg),
                30000);
        return stripAnsiCodes(result.getOutput());
    }

    /**
     * {@code compose down} + 可选 {@code down -v} + 删除工作目录。
     *
     * <p>「卸载」的两条链路（down 结果、卷清理结果、工作目录结果）只有一份判定逻辑：
     * 任一环节失败即返回 {@code partialSuccess} 或 {@code failed}，并给出残留路径。
     */
    public UninstallResult uninstallProject(
            Long instanceId, Map<String, Object> config, DeployProgressCallback callback) {
        String label = flavourLabel();
        notifyStageStart(callback, "UNINSTALL", "开始卸载 " + label + " 服务");

        InstanceHostInfo info = getInstanceHostInfo(instanceId);
        if (info == null) {
            notifyError(callback, "实例或主机不存在", "UNINSTALL", false);
            return UninstallResult.failed("实例或主机不存在", null);
        }

        Host host = info.host();
        String projectName = getProjectName(instanceId, config);
        String workDir = getWorkDir(instanceId, config);

        try {
            workDir = resolveRemovableWorkDir(host, workDir);
        } catch (IllegalArgumentException e) {
            String message = "工作目录不安全，已取消卸载: " + e.getMessage();
            notifyError(callback, message, "UNINSTALL", false);
            return UninstallResult.failed(message, null);
        }

        try {
            String composeCmd = getComposeCommand(host);
            notifyProgress(callback, 30, "UNINSTALL", "停止并删除服务");
            CommandResult downResult = executeCommand(host,
                    String.format("cd %s && COMPOSE_HTTP_TIMEOUT=300 %s -p %s down",
                            shellQuote(workDir), composeCmd, shellQuote(projectName)), 120000);
            if (!downResult.isSuccess()) {
                notifyError(callback, "停止服务失败: " + downResult.getError(), "UNINSTALL", true);
            }

            notifyProgress(callback, 60, "UNINSTALL", "清理数据");
            // 是否删除卷
            CommandResult volumeResult = null;
            if (getConfigBoolean(config, "removeVolumes", false)) {
                volumeResult = executeCommand(host,
                        String.format("cd %s && COMPOSE_HTTP_TIMEOUT=300 %s -p %s down -v",
                                shellQuote(workDir), composeCmd, shellQuote(projectName)), 120000);
                if (!volumeResult.isSuccess()) {
                    notifyError(callback, "清理数据卷失败: " + volumeResult.getError(), "UNINSTALL", true);
                }
            }

            notifyProgress(callback, 80, "UNINSTALL", "删除工作目录");
            UninstallResult workDirResult = removeResolvedWorkDir(host, workDir);

            boolean allSucceeded = downResult.isSuccess()
                    && (volumeResult == null || volumeResult.isSuccess())
                    && workDirResult.isFullySuccessful();
            if (!allSucceeded) {
                StringBuilder message = new StringBuilder("卸载未完全完成");
                if (!downResult.isSuccess()) {
                    message.append("；停止/删除服务失败: ").append(summarizeCommandError(downResult));
                }
                if (volumeResult != null && !volumeResult.isSuccess()) {
                    message.append("；清理数据卷失败: ").append(summarizeCommandError(volumeResult));
                }
                if (!workDirResult.isFullySuccessful()) {
                    message.append("；").append(workDirResult.message());
                }
                UninstallResult result = downResult.isSuccess() || workDirResult.isFullySuccessful()
                        ? UninstallResult.partialSuccess(message.toString(), workDirResult.residualPath())
                        : UninstallResult.failed(message.toString(), workDirResult.residualPath());
                notifyStageComplete(callback, "UNINSTALL", false, result.message());
                return result;
            }

            notifyProgress(callback, 100, "UNINSTALL", "卸载完成");
            String successMessage = label + " 服务卸载成功";
            notifyStageComplete(callback, "UNINSTALL", true, successMessage);
            return UninstallResult.success(successMessage);

        } catch (Exception e) {
            log.error("{} 卸载失败", label, e);
            notifyError(callback, "卸载异常: " + e.getMessage(), "UNINSTALL", false);
            return UninstallResult.failed("卸载异常: " + e.getMessage(), workDir);
        }
    }

    /**
     * {@code compose down --remove-orphans} + 删除工作目录 + 清理未使用卷/网络。
     */
    public boolean cleanupProject(Long instanceId, Map<String, Object> config, DeployProgressCallback callback) {
        notifyStageStart(callback, "CLEANUP", "开始清理 " + flavourLabel() + " 残留资源");

        InstanceHostInfo info = getInstanceHostInfo(instanceId);
        if (info == null) {
            notifyStageComplete(callback, "CLEANUP", true, "实例不存在，无需清理");
            return true;
        }

        Host host = info.host();
        String projectName = getProjectName(instanceId, config);
        String workDir = getWorkDir(instanceId, config);

        try {
            workDir = resolveRemovableWorkDir(host, workDir);
        } catch (IllegalArgumentException e) {
            String message = "工作目录不安全，已取消清理: " + e.getMessage();
            notifyError(callback, message, "CLEANUP", false);
            return false;
        }

        try {
            String composeCmd = getComposeCommand(host);
            executeCommand(host,
                    String.format("cd %s && COMPOSE_HTTP_TIMEOUT=300 %s -p %s down --remove-orphans 2>/dev/null || true",
                            shellQuote(workDir), composeCmd, shellQuote(projectName)), 120000);

            UninstallResult workDirResult = removeResolvedWorkDir(host, workDir);
            if (!workDirResult.isFullySuccessful()) {
                notifyError(callback, workDirResult.message(), "CLEANUP", true);
                notifyStageComplete(callback, "CLEANUP", false, workDirResult.message());
                return false;
            }

            executeCommand(host, "docker volume prune -f 2>/dev/null || true", 30000);
            executeCommand(host, "docker network prune -f 2>/dev/null || true", 30000);

            notifyStageComplete(callback, "CLEANUP", true, "清理完成");
            return true;

        } catch (Exception e) {
            log.error("{} 清理失败", flavourLabel(), e);
            notifyError(callback, "清理异常: " + e.getMessage(), "CLEANUP", true);
            return false;
        }
    }

    /**
     * 项目坐标：一个 compose 项目就是「主机 + 工作目录 + 项目名 + compose 命令」。
     * 实例或主机不存在时返回 {@code null}。
     */
    protected record ComposeProject(Host host, String projectName, String workDir, String composeCmd) {
    }

    protected ComposeProject composeProject(Long instanceId, Map<String, Object> config) {
        InstanceHostInfo info = getInstanceHostInfo(instanceId);
        if (info == null) {
            return null;
        }
        Host host = info.host();
        return new ComposeProject(host,
                getProjectName(instanceId, config),
                getWorkDir(instanceId, config),
                getComposeCommand(host));
    }

    // ==================== 项目名与工作目录 ====================

    /**
     * 项目名：显式覆盖优先，否则按风味前缀 + 实例ID。
     */
    protected String getProjectName(Long instanceId, Map<String, Object> config) {
        String customName = getConfigString(config, "projectName", "");
        if (!customName.isEmpty()) {
            return customName;
        }
        return String.format("%s%d", projectNamePrefix(), instanceId);
    }

    /**
     * 工作目录，优先级：{@code config.workDir}（显式覆盖） &gt; {@code config.installPath}
     * （实例字段） &gt; 风味默认目录。
     *
     * <p>返回值可能以 {@code ~} 开头；落盘前必须经 {@link #resolveWorkDir} 展开。
     */
    protected String getWorkDir(Long instanceId, Map<String, Object> config) {
        String customDir = getConfigString(config, "workDir", "");
        if (!customDir.isEmpty()) {
            return customDir;
        }
        String installPath = getConfigString(config, "installPath", "");
        if (!installPath.isEmpty()) {
            return installPath;
        }
        return defaultWorkDir(instanceId);
    }

    /**
     * 把 {@code ~} 展开为绝对路径。SFTP 不展开 {@code ~}，必须先问宿主机的 {@code $HOME}。
     */
    protected String resolveWorkDir(Host host, String workDir) {
        if (workDir == null || !workDir.startsWith("~")) {
            return workDir;
        }
        try {
            CommandResult homeResult = executeCommand(host, "echo $HOME");
            if (homeResult.isSuccess()) {
                String home = homeResult.getOutput().trim();
                if (!home.isEmpty() && home.startsWith("/")) {
                    String resolved = home + workDir.substring(1);
                    log.info("展开家目录简写: {} -> {}", workDir, resolved);
                    return resolved;
                }
            }
        } catch (Exception e) {
            log.warn("展开家目录简写失败: {}, 使用原路径", workDir);
        }
        return workDir;
    }

    // ==================== Compose 命令探测 ====================

    /**
     * 探测远程主机支持的 Compose 命令，按主机缓存。
     *
     * <p>优先级：{@code docker compose}（CLI 插件） &gt; {@code docker-compose}（独立二进制）
     * &gt; {@code docker compose}（兜底，让后续错误信息更可读）。
     */
    protected String getComposeCommand(Host host) {
        return composeCommandCache.computeIfAbsent(host.getId(), hostId -> {
            CommandResult pluginResult = executeCommand(host, "docker compose version 2>/dev/null", 10000);
            if (pluginResult.isSuccess() && pluginResult.getOutput().toLowerCase().contains("compose")) {
                log.info("主机 {} 使用 docker compose（CLI 插件）", hostId);
                return "docker compose";
            }
            CommandResult binaryResult = executeCommand(host, "docker-compose version 2>/dev/null", 10000);
            if (binaryResult.isSuccess() && binaryResult.getOutput().toLowerCase().contains("compose")) {
                log.info("主机 {} 使用 docker-compose（独立二进制）", hostId);
                return "docker-compose";
            }
            log.warn("主机 {} 未检测到 Compose 命令，默认使用 docker compose", hostId);
            return "docker compose";
        });
    }

    // ==================== compose 内容规范化 ====================

    /**
     * 把 compose 模板规范化后写进远程工作目录。
     *
     * <p>管线固定为：顶级 volumes 声明补全 → 端口映射注入（风味开关）→ 风味专属注入 →
     * 宿主机证书挂载注入（风味开关 + {@code mountHostCerts}）→ 写远程。
     * 任何一种 compose 部署都走这同一条管线。
     *
     * @return 是否写入成功
     */
    protected boolean uploadComposeFile(Host host, String workDir, String content, Map<String, Object> config) {
        try {
            // 1. 确保 compose 文件包含顶级 volumes 声明（命名卷缺失会被严格校验拒绝）
            content = ensureVolumesDeclaration(content);
            // 2. 用户改了端口 → host 网络模式失效，切 bridge + ports（仅 host 模板风味需要）
            if (injectsPortMappings()) {
                content = injectPortMappings(content, config);
            }
            // 3. 风味专属注入
            content = injectFlavourMounts(content, config);
            // 4. 风味要求的无条件 CA 证书挂载
            if (requiresHostCaCert()) {
                content = injectHostCaCertMount(content);
            }
            // 5. 按需注入宿主机 SSL 证书 + /etc/hosts 挂载（用于反向代理场景）
            content = injectHostCertsMount(content, config);

            String remotePath = workDir + "/" + COMPOSE_FILE;
            boolean uploaded = writeRemoteText(host, content, remotePath, "compose");

            if (uploaded) {
                afterComposeUpload(host, workDir, config, content);
            }
            return uploaded;
        } catch (Exception e) {
            log.error("上传 Compose 文件失败", e);
            return false;
        }
    }

    /**
     * 确保 compose 文件包含顶级 {@code volumes} 声明。
     *
     * <p>模板里用了命名卷（如 {@code ${DATA_VOLUME:-xxx}}）却没声明时，严格校验会拒绝：
     * "Named volume xxx is used in service but no declaration was found in the volumes section"。
     * 幂等：已有顶级声明时原样返回。
     */
    protected String ensureVolumesDeclaration(String content) {
        if (content == null || content.isEmpty()) {
            return content;
        }

        // 已有顶级 volumes 声明（行首 volumes:，无缩进）→ 无需处理
        java.util.regex.Pattern topVolumesPattern = java.util.regex.Pattern.compile("(?m)^volumes:\\s*$");
        if (topVolumesPattern.matcher(content).find()) {
            return content;
        }

        // 提取命名卷默认值：${DATA_VOLUME:-xxx} → xxx
        java.util.regex.Matcher matcher = java.util.regex.Pattern
                .compile("\\$\\{DATA_VOLUME:-([^}]+)\\}").matcher(content);
        java.util.LinkedHashSet<String> volumeNames = new java.util.LinkedHashSet<>();
        while (matcher.find()) {
            volumeNames.add(matcher.group(1).trim());
        }
        if (volumeNames.isEmpty()) {
            return content;
        }

        StringBuilder volumesBlock = new StringBuilder("volumes:\n");
        for (String name : volumeNames) {
            volumesBlock.append("  ").append(name).append(":\n");
        }
        volumesBlock.append("\n");

        // services: 必须在行首（顶级 key）时才插入
        int servicesIdx = content.indexOf("services:");
        if (servicesIdx < 0) {
            log.warn("compose 模板未找到 services: 标记，volumes 声明将插入到文件开头");
            return volumesBlock + content;
        }
        int lineStart = servicesIdx;
        while (lineStart > 0 && content.charAt(lineStart - 1) != '\n') {
            lineStart--;
        }
        if (lineStart != servicesIdx) {
            log.warn("compose 模板中 services: 有缩进，未注入 volumes 声明");
            return content;
        }

        log.info("注入顶级 volumes 声明: {}", volumeNames);
        return content.substring(0, lineStart) + volumesBlock + content.substring(lineStart);
    }

    /**
     * 按需注入宿主机 SSL 证书 + {@code /etc/hosts} 挂载。
     *
     * <p>{@code config.mountHostCerts=true} 时，在每个 service 的 volumes 列表末尾追加：
     * <pre>
     *   - {hostCertPath}:/etc/ssl/certs/ca-certificates.crt:ro
     *   - /etc/hosts:/etc/hosts:ro
     * </pre>
     * 证书让容器信任宿主机 CA，避免反向代理下的 "unable to get local issuer certificate"；
     * hosts 让容器直接读宿主机解析，避免域名解析到 127.0.0.1。
     *
     * <p>证书与 hosts 各自独立幂等：已存在的跳过，缺失的补上（两者可能被独立注入过）。
     */
    protected String injectHostCertsMount(String content, Map<String, Object> config) {
        if (content == null || content.isEmpty()) {
            return content;
        }

        Object mountFlag = config.get("mountHostCerts");
        boolean mountHostCerts = Boolean.TRUE.equals(mountFlag)
                || (mountFlag instanceof String && "true".equalsIgnoreCase((String) mountFlag));
        if (!mountHostCerts) {
            return content;
        }

        String hostCertPath = getConfigString(config, "hostCertPath", "/etc/ssl/certs/ca-certificates.crt");
        return injectServiceVolumeMounts(content,
                List.of(hostCertPath + ":/etc/ssl/certs/ca-certificates.crt:ro", "/etc/hosts:/etc/hosts:ro"),
                "mountHostCerts=true 但未在 compose 中找到 service volumes 块，证书挂载未注入");
    }

    /**
     * 无条件注入宿主机 CA 证书挂载（幂等：已存在同名挂载则跳过）。
     *
     * <p>与 {@link #injectHostCertsMount} 的区别只在「要不要注入」——这里不看
     * {@code mountHostCerts}，因为某些镜像的 entrypoint 依赖访问外网下载框架，CA 证书是基本运行需求。
     * 两条路径共用 {@link #injectServiceVolumeMounts}，因此挂载写法只有一份。
     */
    protected String injectHostCaCertMount(String content) {
        return injectServiceVolumeMounts(content,
                List.of("/etc/ssl/certs/ca-certificates.crt:/etc/ssl/certs/ca-certificates.crt:ro"),
                "未找到 service volumes 块，无法注入 CA 证书挂载");
    }

    /** service 级 volumes 块：列表项缩进比 volumes: 多 2 空格。 */
    private static final java.util.regex.Pattern SERVICE_VOLUMES_BLOCK =
            java.util.regex.Pattern.compile("(?m)(^( {2,})volumes:\\s*\\n)((?:\\2 +- [^\\n]+\\n?)+)");

    /**
     * 往每个 service 的 volumes 列表末尾追加挂载项（各自幂等：块内已有同项则跳过）。
     *
     * <p>compose 挂载注入的唯一实现：证书、hosts、以及风味专属挂载都走这里，
     * 不再各写一份正则。
     *
     * @param entries           要追加的挂载项（{@code 宿主:容器[:ro]}）
     * @param missingBlockWarning 找不到任何 service volumes 块时的告警文案
     * @return 注入后的内容；找不到 volumes 块时原样返回
     */
    protected String injectServiceVolumeMounts(String content, List<String> entries, String missingBlockWarning) {
        if (content == null || content.isEmpty() || entries == null || entries.isEmpty()) {
            return content;
        }

        java.util.regex.Matcher matcher = SERVICE_VOLUMES_BLOCK.matcher(content);
        StringBuffer sb = new StringBuffer();
        boolean injected = false;
        while (matcher.find()) {
            String itemIndent = matcher.group(2) + "  ";
            String newBlock = matcher.group(3);
            if (!newBlock.endsWith("\n")) {
                newBlock += "\n";
            }
            for (String entry : entries) {
                if (!newBlock.contains("- " + entry)) {
                    newBlock += itemIndent + "- " + entry + "\n";
                    injected = true;
                }
            }
            matcher.appendReplacement(sb, java.util.regex.Matcher.quoteReplacement(matcher.group(1) + newBlock));
        }
        matcher.appendTail(sb);

        if (injected) {
            log.info("已注入 compose 挂载: {}", entries);
            return sb.toString();
        }
        log.warn(missingBlockWarning);
        return content;
    }

    /**
     * 按需注入端口映射（从 {@code network_mode: host} 切到 bridge + {@code ports:}）。
     *
     * <p>host 网络模式下，用户在部署向导里改的端口不会生效。本方法检测
     * {@code portConfig} 与 {@code defaultPorts} 的差异：
     * <ul>
     *   <li>全部端口与默认值相同 → 保持 host 模式（推荐，避免端口映射遗漏）</li>
     *   <li>任一端口被修改 → 移除 {@code network_mode: host}，注入 {@code 宿主端口:容器端口}</li>
     * </ul>
     * 两种 compose 风味共用这一份：它不是风味差异，而是「用户改了端口」这一事实的后果。
     *
     * @param content compose 内容
     * @param config  部署配置（需包含 {@code defaultPorts}，端口字段展开在顶层）
     * @return 处理后的 compose 内容
     */
    @SuppressWarnings("unchecked")
    protected String injectPortMappings(String content, Map<String, Object> config) {
        if (content == null || content.isEmpty()) {
            return content;
        }

        // 必须存在 network_mode: host 才需要处理（非 host 模式说明模板已自定义端口映射）
        if (!content.contains("network_mode: host")) {
            return content;
        }

        Object defaultPortsObj = config.get("defaultPorts");
        if (!(defaultPortsObj instanceof Map) || ((Map<String, Object>) defaultPortsObj).isEmpty()) {
            log.info("[PortMapping] 未提供 defaultPorts，保持 host 网络模式");
            return content;
        }
        Map<String, Object> defaultPorts = (Map<String, Object>) defaultPortsObj;

        List<String> portMappings = new java.util.ArrayList<>();
        boolean hasPortDiff = false;
        for (Map.Entry<String, Object> entry : defaultPorts.entrySet()) {
            String key = entry.getKey();
            if (entry.getValue() == null) {
                continue;
            }
            int containerPort;
            try {
                containerPort = Integer.parseInt(entry.getValue().toString());
            } catch (NumberFormatException e) {
                continue;
            }
            int hostPort = containerPort;
            Object userValObj = config.get(key);
            if (userValObj != null) {
                try {
                    hostPort = Integer.parseInt(userValObj.toString());
                } catch (NumberFormatException e) {
                    hostPort = containerPort;
                }
            }
            if (hostPort != containerPort) {
                hasPortDiff = true;
                log.info("[PortMapping] 端口 {} 被修改: 容器 {} -> 宿主 {}", key, containerPort, hostPort);
            }
            // 无论是否修改，都生成映射项（host 模式下所有端口都暴露，切到 bridge 也应全部映射）
            portMappings.add(String.format("\"%d:%d\"", hostPort, containerPort));
            portMappings.add(String.format("\"%d:%d/udp\"", hostPort, containerPort));
        }

        if (!hasPortDiff) {
            log.info("[PortMapping] 所有端口与默认值相同，保持 host 网络模式");
            return content;
        }

        String newContent = content.replaceAll("(?m)^\\s*network_mode:\\s*host\\s*\\n", "");
        log.info("[PortMapping] 检测到端口修改，从 host 模式切换为 bridge + 端口映射");

        StringBuilder portsBlock = new StringBuilder();
        String portsIndent = "    "; // 4 空格缩进（service 下属性）
        portsBlock.append(portsIndent).append("ports:\n");
        for (String mapping : portMappings) {
            portsBlock.append(portsIndent).append("  - ").append(mapping).append("\n");
        }

        // 在 "    image:" 行之前插入 ports 块（image 几乎是所有 service 的首个属性）
        newContent = newContent.replaceFirst("(?m)^(    image:)",
                java.util.regex.Matcher.quoteReplacement(portsBlock.toString()) + "$1");

        log.info("[PortMapping] 已注入端口映射:\n{}", portsBlock);
        return newContent;
    }

    // ==================== .env 文件 ====================

    /**
     * 生成 .env 内容：遍历 {@code config.variables} 元信息，用户输入优先、默认值次之。
     *
     * @throws RuntimeException 必填变量没有值时
     */
    @SuppressWarnings("unchecked")
    protected String generateEnvFileContent(Map<String, Object> config) {
        StringBuilder envContent = new StringBuilder();
        Object variablesObj = config.get("variables");
        if (variablesObj == null) {
            return envContent.toString();
        }

        List<Map<String, Object>> variables;
        if (variablesObj instanceof List) {
            variables = (List<Map<String, Object>>) variablesObj;
        } else {
            // JsonTypeHandler 会把 JSON 数组解析成 Map<String,Object>（key 为 "0"/"1"/...）
            try {
                com.fasterxml.jackson.databind.ObjectMapper mapper = new com.fasterxml.jackson.databind.ObjectMapper();
                variables = mapper.convertValue(variablesObj,
                        new com.fasterxml.jackson.core.type.TypeReference<List<Map<String, Object>>>() {});
                log.info("variables 配置类型异常 {}，已通过 Jackson 转换为 List", variablesObj.getClass());
            } catch (Exception e) {
                log.warn("variables 配置类型异常且转换失败: {} - {}", variablesObj.getClass(), e.getMessage());
                return envContent.toString();
            }
        }

        for (Map<String, Object> var : variables) {
            String name = (String) var.get("name");
            if (name == null || name.isEmpty()) {
                continue;
            }
            String defaultValue = var.get("defaultValue") != null ? var.get("defaultValue").toString() : "";
            boolean required = Boolean.TRUE.equals(var.get("required"));

            Object userValue = config.get(name);
            String value = userValue != null ? userValue.toString() : defaultValue;

            if (value.isEmpty() && required) {
                throw new RuntimeException("必填变量 " + name + " 未提供值");
            }
            envContent.append(name).append("=").append(value).append("\n");
        }
        return envContent.toString();
    }

    /**
     * 把 .env 内容写进远程工作目录。内容为空时不落盘。
     */
    protected boolean uploadEnvFile(Host host, String workDir, String content) {
        if (content == null || content.isEmpty()) {
            return true;
        }
        try {
            String remotePath = workDir + "/.env";
            boolean uploaded = writeRemoteText(host, content, remotePath, "env");
            if (uploaded) {
                log.info(".env 文件上传成功: {}", remotePath);
            }
            return uploaded;
        } catch (Exception e) {
            log.error("上传 .env 文件失败", e);
            return false;
        }
    }

    /**
     * 用跨平台临时文件（{@code java.io.tmpdir}）中转一次远程文本写入。
     * Windows 上没有 {@code /tmp}，所以不能用写死的临时目录。
     *
     * @param host       远程主机
     * @param content    文件内容
     * @param remotePath 远程目标绝对路径
     * @param tempPrefix 本地临时文件名前缀（便于排查残留）
     * @return 是否写入成功
     */
    private boolean writeRemoteText(Host host, String content, String remotePath, String tempPrefix)
            throws Exception {
        String tmpDir = System.getProperty("java.io.tmpdir");
        java.io.File tempFile = new java.io.File(tmpDir,
                tempPrefix + "-" + System.currentTimeMillis() + ".txt");
        java.nio.file.Files.write(tempFile.toPath(),
                content.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        try {
            return uploadFile(host, tempFile.getAbsolutePath(), remotePath);
        } finally {
            java.nio.file.Files.deleteIfExists(tempFile.toPath());
        }
    }

    // ==================== 输出清理 ====================

    /** 去掉 ANSI 颜色/控制序列，用于把远程输出回显给用户。 */
    protected String stripAnsiCodes(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        return text.replaceAll("\u001B\\[[0-9;]*[a-zA-Z]", "");
    }
}
