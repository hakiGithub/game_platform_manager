package com.gameplatform.plugin.service;

import com.gameplatform.hostaccess.CommandResult;
import com.gameplatform.hostaccess.RemoteHost;

import com.gameplatform.deploy.DeploymentAccess;
import com.gameplatform.entity.GameMetadata;
import com.gameplatform.mapper.GameMetadataMapper;
import com.gameplatform.plugin.service.FileAccessService.FileInfo;
import com.gameplatform.vo.InstanceVO;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * InstanceFileService 的 core 模块实现。
 *
 * <p>路由策略：
 * <ul>
 *   <li>Native（linuxgsm）→ 委托 {@link FileAccessService}（SFTP）</li>
 *   <li>Docker（docker / docker-compose / linuxgsm-docker）→ 委托 {@link RemoteHost} + docker exec/cp</li>
 * </ul>
 *
 * <p>SSH 凭据：统一经 {@link DeploymentAccess#credentials} 解析（解密私钥/密码、端口默认 22）。
 *
 * @author GamePlatform
 * @version 1.0.0
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class InstanceFileServiceImpl extends AbstractInstanceFileService {

    private final InstanceQueryService instanceQueryService;
    private final FileAccessService fileAccessService;
    private final RemoteHost remoteHost;
    private final DeploymentAccess deployAccess;
    private final ContainerIdResolver containerIdResolver;
    private final GameMetadataMapper gameMetadataMapper;

    @Override
    protected InstanceQueryService getInstanceQueryService() {
        return instanceQueryService;
    }

    @Override
    protected FileRoute buildRoute(InstanceVO instance, String safeRel) {
        String deployType = deployAccess.classify(instance.getDeployType()).getCode();
        if (deployAccess.isNativeDeploy(deployType)) {
            String resolvedPath = joinPath(instance.getInstallPath(), safeRel);
            return FileRoute.nativeRoute(instance.getId(), instance.getHostId(),
                deployType, safeRel, resolvedPath);
        }
        if (deployAccess.isDockerDeploy(deployType)) {
            // 容器身份与工作目录分别可能来自 configInfo 和 runtimeMetadata：
            // 认领实例的 containerId/containerName 只写在 runtimeMetadata，
            // 而 containerWorkDir 通常由用户在 configInfo 中补充。合并后统一解析，
            // 避免已认领容器被错误回退成 game-instance-{id}。
            Map<String, Object> metadata = new HashMap<>();
            if (instance.getRuntimeMetadata() != null) {
                metadata.putAll(instance.getRuntimeMetadata());
            }
            if (instance.getConfigInfo() != null) {
                metadata.putAll(instance.getConfigInfo());
            }
            String containerWorkDir = getString(metadata, "containerWorkDir",
                getString(metadata, "workDir", defaultContainerWorkDir(deployType)));
            // 老实例 configInfo 未记录 workingDir 时，containerWorkDir 会回退到默认值 "/"，
            // 导致路径解析错误（如 /left4dead2/... 而非 /l4d2/left4dead2/...）。
            // 此时从游戏元数据 deployConfig.<deployType>.workingDir 回退读取。
            if (containerWorkDir == null || containerWorkDir.isBlank() || "/".equals(containerWorkDir)) {
                String gameWorkingDir = resolveWorkingDirFromMetadata(instance.getGameCode(), deployType);
                if (gameWorkingDir != null && !gameWorkingDir.isBlank() && !"/".equals(gameWorkingDir)) {
                    containerWorkDir = gameWorkingDir;
                }
            }
            String containerId = resolveContainerId(instance, metadata);
            String resolvedPath = joinPath(containerWorkDir, safeRel);
            return FileRoute.dockerRoute(instance.getId(), instance.getHostId(),
                deployType, safeRel, resolvedPath, containerId);
        }
        throw new UnsupportedOperationException("不支持的部署类型: " + deployType);
    }

    // ===== 路由辅助方法 =====

    private String defaultContainerWorkDir(String deployType) {
        return switch (deployType) {
            case "docker" -> "/home/steam";
            case "docker-compose" -> "/";
            case "linuxgsm-docker" -> "/app";
            default -> "/";
        };
    }

    /**
     * 从游戏元数据 deployConfig.<deployType>.workingDir 回退读取容器工作目录。
     *
     * <p>用于老实例：部署时未将 workingDir 写入 configInfo，导致 buildRoute 回退到默认值 "/"，
     * 路径解析错误。此方法从 l4d2.yml 等游戏配置的 workingDir 字段获取真实路径（如 /l4d2）。
     *
     * @param gameCode 游戏代码（如 l4d2）
     * @param deployType 部署类型（docker / docker-compose / linuxgsm-docker）
     * @return workingDir 配置值；元数据不存在或字段缺失时返回 null
     */
    private String resolveWorkingDirFromMetadata(String gameCode, String deployType) {
        if (gameCode == null || gameCode.isBlank()) return null;
        try {
            GameMetadata meta = gameMetadataMapper.selectByGameCode(gameCode);
            if (meta == null || meta.getDeployConfig() == null) return null;
            Map<String, Object> deployConfig = meta.getDeployConfig();
            String configKey = switch (deployType) {
                case "docker" -> "docker";
                case "docker-compose" -> "docker-compose";
                case "linuxgsm-docker" -> "linuxgsm-docker";
                default -> null;
            };
            if (configKey == null) return null;
            Object configObj = deployConfig.get(configKey);
            if (!(configObj instanceof Map<?, ?> configMap)) return null;
            Object workingDir = configMap.get("workingDir");
            return workingDir != null ? workingDir.toString() : null;
        } catch (Exception e) {
            log.warn("从游戏元数据获取 workingDir 失败 gameCode={}, deployType={}, err={}",
                    gameCode, deployType, e.getMessage());
            return null;
        }
    }

    /**
     * 解析容器标识（委托 {@link ContainerIdResolver}，供控制台等复用）。
     */
    private String resolveContainerId(InstanceVO instance, Map<String, Object> metadata) {
        return containerIdResolver.resolve(instance, metadata);
    }

    /**
     * 解析容器名：兼容多种命名风格。
     * containerName → CONTAINER_NAME → container_name
     */
    private String resolveContainerName(Map<String, Object> metadata) {
        return containerIdResolver.resolveContainerName(metadata);
    }

    // ===== 文本读写 =====

    @Override
    public String readTextFile(long instanceId, String relativePath) {
        return readTextFile(instanceId, relativePath, Charset.defaultCharset());
    }

    @Override
    public String readTextFile(long instanceId, String relativePath, Charset charset) {
        FileRoute route = resolveRoute(instanceId, relativePath);
        if (route.isNative()) {
            return fileAccessService.readTextFile(route.hostId, route.resolvedPath, charset);
        }
        return dockerReadTextFile(route, charset);
    }

    @Override
    public void writeTextFile(long instanceId, String relativePath, String content) {
        writeTextFile(instanceId, relativePath, content, Charset.defaultCharset());
    }

    @Override
    public void writeTextFile(long instanceId, String relativePath, String content, Charset charset) {
        FileRoute route = resolveRoute(instanceId, relativePath);
        if (route.isNative()) {
            fileAccessService.writeTextFile(route.hostId, route.resolvedPath, content, charset);
            return;
        }
        dockerWriteTextFile(route, content, charset);
    }

    // ===== 二进制读写 =====

    @Override
    public byte[] downloadFileToMemory(long instanceId, String relativePath) {
        FileRoute route = resolveRoute(instanceId, relativePath);
        if (route.isNative()) {
            return fileAccessService.downloadFileToMemory(route.hostId, route.resolvedPath);
        }
        // Docker: docker cp 到宿主临时路径（docker cp 的目标必须在宿主机，
        // 传本地 Windows 路径会被解析成容器引用报 "copying between containers"），
        // 再经 SFTP 读回内存
        String tempHostPath = "/tmp/.gp-download-" + UUID.randomUUID();
        try {
            CommandResult r = executeOnHost(route.hostId,
                "docker cp " + route.containerId + ":" + shellQuote(route.resolvedPath) + " " + tempHostPath);
            if (r.getExitCode() != 0) {
                throw new RuntimeException("docker cp 失败: " + r.getError());
            }
            return fileAccessService.downloadFileToMemory(route.hostId, tempHostPath);
        } finally {
            cleanupRemoteTemp(route.hostId, tempHostPath);
        }
    }

    @Override
    public byte[] getFileBytes(long instanceId, String relativePath, long offset, long length) {
        FileRoute route = resolveRoute(instanceId, relativePath);
        if (route.isNative()) {
            return fileAccessService.getFileBytes(route.hostId, route.resolvedPath, offset, length);
        }
        // Docker: 用 tail -c + dd 读取字节范围，base64 编码避免传输损坏
        long start = offset >= 0 ? offset + 1 : 1;
        String innerCmd = String.format(
            "tail -c +%d %s 2>/dev/null | dd bs=1 count=%d 2>/dev/null | base64 -w0",
            start, shellQuote(route.resolvedPath), length);
        CommandResult r = execDocker(route, innerCmd);
        if (r.getExitCode() != 0) {
            throw new RuntimeException("读取容器文件字节失败: " + r.getError());
        }
        return Base64.getDecoder().decode(r.getOutput().trim());
    }

    // ===== 上传/下载 =====

    @Override
    public void uploadLocalFile(long instanceId, String relativePath, String localPath,
                                FileTransferProgressCallback callback) {
        uploadLocalFile(instanceId, relativePath, localPath, -1, callback);
    }

    @Override
    public void uploadLocalFile(long instanceId, String relativePath, String localPath,
                                int mode, FileTransferProgressCallback callback) {
        FileRoute route = resolveRoute(instanceId, relativePath);
        if (route.isNative()) {
            if (mode >= 0) {
                CommandResult chmod = remoteHost.exec(route.hostId,
                        "chmod " + formatMode(mode) + " " + shellQuote(localPath));
                if (chmod.getExitCode() != 0) {
                    throw new RuntimeException("设置本地文件权限失败: " + chmod.getError());
                }
            }
            fileAccessService.uploadLocalFile(route.hostId, route.resolvedPath, localPath, callback);
            return;
        }
        // Docker: 先 SFTP 上传到主机 temp（进度覆盖此段），再 docker cp 进容器（无进度）
        String tempHostPath = "/tmp/.gp-upload-" + UUID.randomUUID();
        try {
            boolean uploaded = remoteHost.upload(
                route.hostId, localPath, tempHostPath, callback);
            if (!uploaded) {
                throw new RuntimeException("SFTP 上传到主机临时路径失败: " + tempHostPath);
            }
            if (mode >= 0) {
                CommandResult chmod = remoteHost.exec(route.hostId,
                        "chmod " + formatMode(mode) + " " + shellQuote(tempHostPath));
                if (chmod.getExitCode() != 0) {
                    throw new RuntimeException("设置容器文件权限失败: " + chmod.getError());
                }
            }
            // docker cp 不会自动创建父目录，需要先 mkdir -p
            String parentDir = route.resolvedPath;
            int lastSlash = parentDir.lastIndexOf('/');
            if (lastSlash > 0) {
                parentDir = parentDir.substring(0, lastSlash);
                remoteHost.exec(
                    route.hostId, "docker exec " + route.containerId + " mkdir -p " + shellQuote(parentDir));
            }
            CommandResult r = remoteHost.exec(
                route.hostId, "docker cp " + shellQuote(tempHostPath) + " " + route.containerId + ":" + shellQuote(route.resolvedPath));
            if (r.getExitCode() != 0) {
                throw new RuntimeException("docker cp 进容器失败: " + r.getError());
            }
        } finally {
            cleanupRemoteTemp(route.hostId, tempHostPath);
        }
    }

    private static String formatMode(int mode) {
        if (mode < 0 || mode > 07777) {
            throw new IllegalArgumentException("非法 POSIX 权限: " + Integer.toOctalString(mode));
        }
        return String.format("%04o", mode);
    }

    @Override
    public void downloadFile(long instanceId, String relativePath, String localPath,
                             FileTransferProgressCallback callback) {
        FileRoute route = resolveRoute(instanceId, relativePath);
        if (route.isNative()) {
            fileAccessService.downloadFile(route.hostId, route.resolvedPath, localPath, callback);
            return;
        }
        // Docker: docker cp 到主机 temp（无进度），再 SFTP 下载到本地（进度覆盖此段）
        String tempHostPath = "/tmp/.gp-download-" + UUID.randomUUID();
        try {
            CommandResult r = remoteHost.exec(
                route.hostId, "docker cp " + route.containerId + ":" + shellQuote(route.resolvedPath) + " " + shellQuote(tempHostPath));
            if (r.getExitCode() != 0) {
                throw new RuntimeException("docker cp 失败: " + r.getError());
            }
            boolean downloaded = remoteHost.download(
                route.hostId, tempHostPath, localPath, callback);
            if (!downloaded) {
                throw new RuntimeException("SFTP 下载主机临时文件失败: " + tempHostPath);
            }
        } finally {
            cleanupRemoteTemp(route.hostId, tempHostPath);
        }
    }

    // ===== 文件管理 =====

    @Override
    public void deleteFile(long instanceId, String relativePath) {
        FileRoute route = resolveRoute(instanceId, relativePath);
        if (route.isNative()) {
            fileAccessService.deleteFile(route.hostId, route.resolvedPath);
            return;
        }
        execDocker(route, "rm -f " + shellQuote(route.resolvedPath));
    }

    @Override
    public void moveFile(long instanceId, String oldRelativePath, String newRelativePath) {
        FileRoute srcRoute = resolveRoute(instanceId, oldRelativePath);
        FileRoute dstRoute = resolveRoute(instanceId, newRelativePath);
        if (srcRoute.isNative() != dstRoute.isNative()) {
            throw new UnsupportedOperationException("跨 Native/Docker 移动不支持");
        }
        if (srcRoute.isNative()) {
            fileAccessService.moveFile(srcRoute.hostId, srcRoute.resolvedPath, dstRoute.resolvedPath);
            return;
        }
        execDocker(srcRoute, "mv " + shellQuote(srcRoute.resolvedPath) + " " + shellQuote(dstRoute.resolvedPath));
    }

    @Override
    public void copyFile(long instanceId, String srcRelativePath, String dstRelativePath) {
        FileRoute srcRoute = resolveRoute(instanceId, srcRelativePath);
        FileRoute dstRoute = resolveRoute(instanceId, dstRelativePath);
        if (srcRoute.isNative() != dstRoute.isNative()) {
            throw new UnsupportedOperationException("跨 Native/Docker 复制不支持");
        }
        if (srcRoute.isNative()) {
            // FileAccessService 无 copyFile，用 download+upload 中转
            Path temp = null;
            try {
                temp = Files.createTempFile("gp-copy-", ".bin");
                fileAccessService.downloadFile(srcRoute.hostId, srcRoute.resolvedPath,
                    temp.toAbsolutePath().toString());
                fileAccessService.uploadLocalFile(dstRoute.hostId, dstRoute.resolvedPath,
                    temp.toAbsolutePath().toString());
            } catch (IOException e) {
                throw new RuntimeException("复制文件失败", e);
            } finally {
                deleteTempQuietly(temp);
            }
            return;
        }
        execDocker(srcRoute, "cp " + shellQuote(srcRoute.resolvedPath) + " " + shellQuote(dstRoute.resolvedPath));
    }

    @Override
    public boolean exists(long instanceId, String relativePath) {
        FileRoute route = resolveRoute(instanceId, relativePath);
        if (route.isNative()) {
            return fileAccessService.exists(route.hostId, route.resolvedPath);
        }
        CommandResult r = execDocker(route,
            "test -e " + shellQuote(route.resolvedPath) + " && echo yes || echo no");
        return r.getOutput().trim().equals("yes");
    }

    @Override
    public FileInfo getFileInfo(long instanceId, String relativePath) {
        FileRoute route = resolveRoute(instanceId, relativePath);
        if (route.isNative()) {
            return fileAccessService.getFileInfo(route.hostId, route.resolvedPath);
        }
        // Docker: docker exec stat
        CommandResult r = execDocker(route,
            "stat -c '%n|%s|%Y' " + shellQuote(route.resolvedPath));
        if (r.getExitCode() != 0) {
            return null;
        }
        String[] parts = r.getOutput().trim().split("\\|");
        FileInfo info = new FileInfo();
        String resolved = route.resolvedPath;
        info.setName(resolved.substring(resolved.lastIndexOf('/') + 1));
        info.setPath(resolved);
        info.setDirectory(false);
        info.setSize(parts.length > 1 ? parseLongSafe(parts[1]) : 0);
        info.setLastModified(parts.length > 2 ? parseLongSafe(parts[2]) * 1000 : 0);
        return info;
    }

    // ===== 目录管理 =====

    @Override
    public List<FileInfo> listFiles(long instanceId, String relativePath) {
        FileRoute route = resolveRoute(instanceId, relativePath);
        if (route.isNative()) {
            return fileAccessService.listFiles(route.hostId, route.resolvedPath);
        }
        // Docker: 优先用 GNU find 输出明确字段（尤其权限），BusyBox find 不支持
        // -printf 时回退 ls -la；解析失败不能伪装成空目录。
        String path = shellQuote(route.resolvedPath);
        CommandResult r = execDocker(route,
                "find " + path + " -mindepth 1 -maxdepth 1 "
                        + "-printf '%y\\t%m\\t%s\\t%T@\\t%f\\n'");
        if (r.getExitCode() == 0) {
            List<FileInfo> parsed = parseFindOutput(r.getOutput(), route.resolvedPath);
            if (parsed != null) {
                return parsed;
            }
        }
        CommandResult fallback = execDocker(route,
                "ls -la " + path);
        if (fallback.getExitCode() != 0) {
            return List.of();
        }
        return parseLsOutput(fallback.getOutput(), route.resolvedPath);
    }

    @Override
    public void createDirectory(long instanceId, String relativePath) {
        FileRoute route = resolveRoute(instanceId, relativePath);
        if (route.isNative()) {
            fileAccessService.createDirectory(route.hostId, route.resolvedPath);
            return;
        }
        execDocker(route, "mkdir -p " + shellQuote(route.resolvedPath));
    }

    @Override
    public void deleteDirectory(long instanceId, String relativePath, boolean recursive) {
        FileRoute route = resolveRoute(instanceId, relativePath);
        if (route.isNative()) {
            fileAccessService.deleteDirectory(route.hostId, route.resolvedPath, recursive);
            return;
        }
        // Linux rmdir 不支持 -r/-f，删除目录（含递归）统一使用 rm -rf；
        // 非递归删除空目录可用 rmdir，但插件目录通常非空，统一按递归处理。
        execDocker(route, "rm -rf " + shellQuote(route.resolvedPath));
    }

    @Override
    public void copyDirectory(long instanceId, String srcRelativePath, String dstRelativePath) {
        FileRoute srcRoute = resolveRoute(instanceId, srcRelativePath);
        FileRoute dstRoute = resolveRoute(instanceId, dstRelativePath);
        if (srcRoute.isNative() != dstRoute.isNative()) {
            throw new UnsupportedOperationException("跨 Native/Docker 目录复制不支持");
        }
        // 注意：此处不删除目标目录本身，仅合并/覆盖内容，避免误删游戏根目录。
        // 调用方（如插件启用）如需清理应先自行处理。
        if (srcRoute.isNative()) {
            String cmd = "mkdir -p " + shellQuote(dstRoute.resolvedPath)
                    + " && cp -rT " + shellQuote(srcRoute.resolvedPath)
                    + " " + shellQuote(dstRoute.resolvedPath);
            CommandResult r = remoteHost.exec(srcRoute.hostId, cmd);
            if (r.getExitCode() != 0) {
                throw new RuntimeException("Native 目录复制失败: " + r.getError());
            }
            return;
        }
        // Docker: 容器内 cp -rT 合并到目标目录
        execDocker(srcRoute,
                "mkdir -p " + shellQuote(dstRoute.resolvedPath)
                        + " && cp -rT " + shellQuote(srcRoute.resolvedPath)
                        + " " + shellQuote(dstRoute.resolvedPath));
    }

    // ===== 流式增量 =====

    @Override
    public long tailFile(long instanceId, String relativePath, long offset,
                         Charset charset, Consumer<String> lineConsumer) {
        FileRoute route = resolveRoute(instanceId, relativePath);
        if (route.isNative()) {
            return fileAccessService.tailFile(route.hostId, route.resolvedPath,
                offset, charset, lineConsumer);
        }
        // Docker: 读取从 offset 字节开始的新内容，用 base64 编码避免字符集损坏
        FileInfo info = getFileInfo(instanceId, relativePath);
        if (info == null) {
            return offset;
        }
        long currentSize = info.getSize();
        if (currentSize <= offset) {
            return offset;
        }
        String innerCmd = String.format(
            "tail -c +%d %s 2>/dev/null | base64 -w0", offset + 1, shellQuote(route.resolvedPath));
        CommandResult r = execDocker(route, innerCmd);
        if (r.getExitCode() != 0) {
            throw new RuntimeException("tail 容器文件失败: " + r.getError());
        }
        byte[] bytes = Base64.getDecoder().decode(r.getOutput().trim());
        String content = new String(bytes, charset);
        for (String line : content.split("\n", -1)) {
            lineConsumer.accept(line);
        }
        return currentSize;
    }

    @Override
    protected FileAccessService.CommandResult executeHostCommand(long hostId, String command) {
        return toCommandResult(remoteHost.exec(hostId, command));
    }

    @Override
    protected FileAccessService.CommandResult executeDockerCommand(FileRoute route, String innerCommand) {
        return toCommandResult(execDocker(route, innerCommand));
    }

    // ===== 文件摘要 =====

    @Override
    public String computeDigest(long instanceId, String relativePath, String algorithm) {
        if (!algorithm.matches("[A-Za-z0-9-]+")) {
            throw new IllegalArgumentException("非法算法名: " + algorithm);
        }
        try {
            MessageDigest.getInstance(algorithm);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalArgumentException("不支持的摘要算法: " + algorithm, e);
        }
        FileRoute route = resolveRoute(instanceId, relativePath);
        String sumCmd = digestCommand(algorithm);
        if (route.isNative()) {
            CommandResult r = remoteHost.exec(
                route.hostId, sumCmd + " " + route.resolvedPath);
            if (r.getExitCode() == 127) {
                throw new UnsupportedOperationException("主机不支持 " + sumCmd + " 命令");
            }
            if (r.getExitCode() != 0) {
                throw new RuntimeException("摘要计算失败: " + r.getError());
            }
            return r.getOutput().trim().split("\\s+")[0];
        }
        // Docker: docker cp 到主机 temp + *sum + 清理
        String tempHostPath = "/tmp/.gp-digest-" + UUID.randomUUID();
        try {
            CommandResult cp = remoteHost.exec(
                route.hostId, "docker cp " + route.containerId + ":" + shellQuote(route.resolvedPath) + " " + shellQuote(tempHostPath));
            if (cp.getExitCode() != 0) {
                throw new RuntimeException("docker cp 失败: " + cp.getError());
            }
            CommandResult sum = remoteHost.exec(
                route.hostId, sumCmd + " " + tempHostPath);
            if (sum.getExitCode() == 127) {
                throw new UnsupportedOperationException("主机不支持 " + sumCmd + " 命令");
            }
            if (sum.getExitCode() != 0) {
                throw new RuntimeException("摘要计算失败: " + sum.getError());
            }
            return sum.getOutput().trim().split("\\s+")[0];
        } finally {
            cleanupRemoteTemp(route.hostId, tempHostPath);
        }
    }

    private static String digestCommand(String algorithm) {
        return switch (algorithm.toUpperCase().replace("_", "-")) {
            case "MD5" -> "md5sum";
            case "SHA-1" -> "sha1sum";
            case "SHA-224" -> "sha224sum";
            case "SHA-256" -> "sha256sum";
            case "SHA-384" -> "sha384sum";
            case "SHA-512" -> "sha512sum";
            default -> throw new IllegalArgumentException("不支持的命令行摘要算法: " + algorithm);
        };
    }

    // ===== Docker 辅助方法 =====

    /**
     * 在容器内执行命令（docker exec sh -c '...'）。
     * 单引号转义遵循 POSIX 规则：' → '\''
     */
    private CommandResult execDocker(FileRoute route, String innerCmd) {
        String escaped = innerCmd.replace("'", "'\\''");
        String cmd = "docker exec " + route.containerId + " sh -c '" + escaped + "'";
        CommandResult r = executeOnHost(route.hostId, cmd);
        if (r.getExitCode() != 0 && !innerCmd.startsWith("test -e")) {
            log.warn("docker exec 失败: cmd={}, exit={}, stderr={}",
                innerCmd, r.getExitCode(), r.getError());
        }
        return r;
    }

    /**
     * 读取容器内文本文件：用 base64 编码避免字符集在传输中损坏。
     */
    private String dockerReadTextFile(FileRoute route, Charset charset) {
        CommandResult r = execDocker(route, "base64 -w0 " + shellQuote(route.resolvedPath));
        if (r.getExitCode() != 0) {
            throw new RuntimeException("读取容器文件失败: " + r.getError());
        }
        byte[] bytes = Base64.getDecoder().decode(r.getOutput().trim());
        return new String(bytes, charset);
    }

    /**
     * 写入容器内文本文件：用 base64 编码内容后解码写入，避免特殊字符问题。
     */
    private void dockerWriteTextFile(FileRoute route, String content, Charset charset) {
        // 内容经 SFTP 流式写宿主临时文件，再 docker cp 进容器：
        // 避免把大内容内联进 docker exec 命令参数（大清单触发 Argument list too long）
        String tempHostPath = "/tmp/.gp-write-" + UUID.randomUUID();
        try {
            fileAccessService.writeTextFile(route.hostId, tempHostPath, content, charset);
            String parentDir = route.resolvedPath;
            int lastSlash = parentDir.lastIndexOf('/');
            if (lastSlash > 0) {
                parentDir = parentDir.substring(0, lastSlash);
                remoteHost.exec(
                    route.hostId, "docker exec " + route.containerId + " mkdir -p " + shellQuote(parentDir));
            }
            CommandResult r = remoteHost.exec(
                route.hostId, "docker cp " + shellQuote(tempHostPath) + " " + route.containerId + ":"
                        + shellQuote(route.resolvedPath));
            if (r.getExitCode() != 0) {
                throw new RuntimeException("docker cp 进容器失败: " + r.getError());
            }
        } finally {
            cleanupRemoteTemp(route.hostId, tempHostPath);
        }
    }

    /**
     * 解析 ls -la 输出为 FileInfo 列表（跳过 total 行与 . / .. 条目）。
     */
    private List<FileInfo> parseLsOutput(String lsOutput, String basePath) {
        return lsOutput.lines()
            .filter(line -> !line.startsWith("total"))
            .filter(line -> !line.isEmpty())
            .map(line -> {
                String[] parts = line.split("\\s+", 9);
                if (parts.length < 9) return null;
                String name = parts[8];
                if (".".equals(name) || "..".equals(name)) return null;
                FileInfo info = new FileInfo();
                info.setName(name);
                info.setPath(basePath + "/" + name);
                info.setDirectory(parts[0].startsWith("d"));
                info.setPermissions(parts[0]);
                info.setSize(parseLongSafe(parts[4]));
                return info;
            })
            .filter(Objects::nonNull)
            .toList();
    }

    /**
     * 解析 GNU find -printf 输出：type、八进制权限、字节数、epoch 秒、名称。
     * 返回 null 表示至少一行格式不符，由调用方回退 ls。
     */
    private List<FileInfo> parseFindOutput(String findOutput, String basePath) {
        if (findOutput == null || findOutput.isBlank()) {
            return List.of();
        }
        List<FileInfo> result = new ArrayList<>();
        for (String line : findOutput.lines().toList()) {
            if (line.isBlank()) {
                continue;
            }
            String[] parts = line.split("\\t", 5);
            if (parts.length != 5) {
                return null;
            }
            FileInfo info = new FileInfo();
            info.setName(parts[4]);
            info.setPath(basePath + "/" + parts[4]);
            info.setDirectory("d".equals(parts[0]));
            info.setPermissions(formatOctalPermissions(parts[1]));
            info.setSize(parseLongSafe(parts[2]));
            try {
                info.setLastModified((long) (Double.parseDouble(parts[3]) * 1000));
            } catch (NumberFormatException e) {
                return null;
            }
            result.add(info);
        }
        return result;
    }

    private String formatOctalPermissions(String octal) {
        int perms;
        try {
            perms = Integer.parseInt(octal, 8);
        } catch (NumberFormatException e) {
            return null;
        }
        StringBuilder sb = new StringBuilder(10);
        sb.append((perms & 0400) != 0 ? 'r' : '-');
        sb.append((perms & 0200) != 0 ? 'w' : '-');
        sb.append((perms & 0100) != 0 ? 'x' : '-');
        sb.append((perms & 0040) != 0 ? 'r' : '-');
        sb.append((perms & 0020) != 0 ? 'w' : '-');
        sb.append((perms & 0010) != 0 ? 'x' : '-');
        sb.append((perms & 0004) != 0 ? 'r' : '-');
        sb.append((perms & 0002) != 0 ? 'w' : '-');
        sb.append((perms & 0001) != 0 ? 'x' : '-');
        return sb.toString();
    }

    // ===== SSH 连接辅助 =====

    /**
     * 在指定主机上执行 SSH 命令。
     */
    private CommandResult executeOnHost(long hostId, String command) {
        return remoteHost.exec(hostId, command);
    }

    private FileAccessService.CommandResult toCommandResult(com.gameplatform.hostaccess.CommandResult source) {
        FileAccessService.CommandResult result = new FileAccessService.CommandResult();
        result.setSuccess(source.isSuccess());
        result.setExitCode(source.getExitCode());
        result.setOutput(source.getOutput());
        result.setError(source.getError());
        return result;
    }

    /**
     * 对 shell 参数进行简单转义，避免路径中包含空格或特殊字符导致命令解析错误。
     */
    protected String shellQuote(String value) {
        if (value == null || value.isEmpty()) {
            return "''";
        }
        return "'" + value.replace("'", "'\\''") + "'";
    }

    /**
     * 清理远程主机临时文件（best-effort，失败仅告警）。
     */
    private void cleanupRemoteTemp(long hostId, String tempHostPath) {
        try {
            remoteHost.exec(hostId, "rm -f " + tempHostPath);
        } catch (Exception e) {
            log.warn("清理远程临时文件失败: {}", tempHostPath, e);
        }
    }

    // ===== 通用工具 =====

    private String getString(Map<String, Object> map, String key, String defaultVal) {
        Object v = map.get(key);
        if (v == null) return defaultVal;
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? defaultVal : s;
    }

    private long parseLongSafe(String s) {
        try {
            return Long.parseLong(s.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private void deleteTempQuietly(Path temp) {
        if (temp != null) {
            try {
                Files.deleteIfExists(temp);
            } catch (IOException ignored) {
            }
        }
    }
}
