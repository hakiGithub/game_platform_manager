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

    /**
     * 两种传输实现。它们是无状态委派对象（不是 Spring bean），只依赖本类已有的
     * {@code fileAccessService} / {@code remoteHost}，因此在这里惰性创建即可，
     * 不必为一个「按路由二选一」引入工厂层。
     */
    private volatile HostFileTransport hostTransport;
    private volatile ContainerFileTransport containerTransport;

    private HostFileTransport hostTransport() {
        if (hostTransport == null) {
            hostTransport = new HostFileTransport(fileAccessService, remoteHost);
        }
        return hostTransport;
    }

    private ContainerFileTransport containerTransport() {
        if (containerTransport == null) {
            containerTransport = new ContainerFileTransport(remoteHost, fileAccessService);
        }
        return containerTransport;
    }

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

    // ===== 传输选择（唯一的分支点） =====

    /**
     * 按路由选传输：宿主机文件系统 or 容器内。
     *
     * <p>整个类里**只有这一处**根据 {@code route.isNative()} 分流。改造前有 22 处，
     * 每个文件操作都要自己问一次「我在哪种传输上」，新增运行时就得再乘一遍分支。
     *
     * @param route 已解析的路由
     * @return 对应的传输实现
     */
    private InstanceFileTransport transportOf(FileRoute route) {
        return route.isNative() ? hostTransport() : containerTransport();
    }

    /**
     * 两条路由必须落在同一种传输上（跨宿主/容器移动、复制不支持）。
     */
    private InstanceFileTransport assertSameTransport(FileRoute a, FileRoute b, String action) {
        if (a.isNative() != b.isNative()) {
            throw new UnsupportedOperationException("跨 Native/Docker " + action + "不支持");
        }
        return transportOf(a);
    }

    // ===== 文本读写 =====

    @Override
    public String readTextFile(long instanceId, String relativePath) {
        return readTextFile(instanceId, relativePath, Charset.defaultCharset());
    }

        @Override
    public String readTextFile(long instanceId, String relativePath, Charset charset) {
        FileRoute route = resolveRoute(instanceId, relativePath);
        return transportOf(route).readTextFile(route, charset);
    }

    @Override
    public void writeTextFile(long instanceId, String relativePath, String content) {
        writeTextFile(instanceId, relativePath, content, Charset.defaultCharset());
    }

        @Override
    public void writeTextFile(long instanceId, String relativePath, String content, Charset charset) {
        FileRoute route = resolveRoute(instanceId, relativePath);
        transportOf(route).writeTextFile(route, content, charset);
    }

    // ===== 二进制读写 =====

        @Override
    public byte[] downloadFileToMemory(long instanceId, String relativePath) {
        FileRoute route = resolveRoute(instanceId, relativePath);
        return transportOf(route).downloadFileToMemory(route);
    }

        @Override
    public byte[] getFileBytes(long instanceId, String relativePath, long offset, long length) {
        FileRoute route = resolveRoute(instanceId, relativePath);
        return transportOf(route).getFileBytes(route, offset, length);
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
        transportOf(route).uploadLocalFile(route, localPath, mode, callback);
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
        transportOf(route).downloadFile(route, localPath, callback);
    }

    // ===== 文件管理 =====

        @Override
    public void deleteFile(long instanceId, String relativePath) {
        FileRoute route = resolveRoute(instanceId, relativePath);
        transportOf(route).deleteFile(route);
    }

        @Override
    public void moveFile(long instanceId, String oldRelativePath, String newRelativePath) {
        FileRoute srcRoute = resolveRoute(instanceId, oldRelativePath);
        FileRoute dstRoute = resolveRoute(instanceId, newRelativePath);
        assertSameTransport(srcRoute, dstRoute, "移动").moveFile(srcRoute, dstRoute);
    }

        @Override
    public void copyFile(long instanceId, String srcRelativePath, String dstRelativePath) {
        FileRoute srcRoute = resolveRoute(instanceId, srcRelativePath);
        FileRoute dstRoute = resolveRoute(instanceId, dstRelativePath);
        assertSameTransport(srcRoute, dstRoute, "复制").copyFile(srcRoute, dstRoute);
    }

        @Override
    public boolean exists(long instanceId, String relativePath) {
        FileRoute route = resolveRoute(instanceId, relativePath);
        return transportOf(route).exists(route);
    }

        @Override
    public FileInfo getFileInfo(long instanceId, String relativePath) {
        FileRoute route = resolveRoute(instanceId, relativePath);
        return transportOf(route).getFileInfo(route);
    }

    // ===== 目录管理 =====

        @Override
    public List<FileInfo> listFiles(long instanceId, String relativePath) {
        FileRoute route = resolveRoute(instanceId, relativePath);
        return transportOf(route).listFiles(route);
    }

        @Override
    public void createDirectory(long instanceId, String relativePath) {
        FileRoute route = resolveRoute(instanceId, relativePath);
        transportOf(route).createDirectory(route);
    }

        @Override
    public void deleteDirectory(long instanceId, String relativePath, boolean recursive) {
        FileRoute route = resolveRoute(instanceId, relativePath);
        transportOf(route).deleteDirectory(route, recursive);
    }

        @Override
    public void copyDirectory(long instanceId, String srcRelativePath, String dstRelativePath) {
        FileRoute srcRoute = resolveRoute(instanceId, srcRelativePath);
        FileRoute dstRoute = resolveRoute(instanceId, dstRelativePath);
        // 不删除目标目录本身，仅合并/覆盖内容，避免误删游戏根目录
        assertSameTransport(srcRoute, dstRoute, "目录复制").copyDirectory(srcRoute, dstRoute);
    }

    // ===== 流式增量 =====

        @Override
    public long tailFile(long instanceId, String relativePath, long offset,
                         Charset charset, Consumer<String> lineConsumer) {
        FileRoute route = resolveRoute(instanceId, relativePath);
        return transportOf(route).tailFile(route, offset, charset, lineConsumer);
    }

    @Override
    protected FileAccessService.CommandResult executeHostCommand(long hostId, String command) {
        return toCommandResult(remoteHost.exec(hostId, command));
    }

    /**
     * 容器内执行命令（SDK 抽象方法，供 Archive 导入 / Patch 安装等复用）。
     *
     * <p>委托给 {@link ContainerFileTransport} —— 让 {@code docker exec} 字面量
     * 仍然只出现在那一个类里。
     */
    @Override
    protected FileAccessService.CommandResult executeDockerCommand(FileRoute route, String innerCommand) {
        return containerTransport().execInContainerCommand(route, innerCommand);
    }

    // ===== 文件摘要 =====

    @Override
    public String computeDigest(long instanceId, String relativePath, String algorithm) {
        // 校验留在本层：这是入参契约，与传输无关
        if (!algorithm.matches("[A-Za-z0-9-]+")) {
            throw new IllegalArgumentException("非法算法名: " + algorithm);
        }
        try {
            MessageDigest.getInstance(algorithm);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalArgumentException("不支持的摘要算法: " + algorithm, e);
        }
        FileRoute route = resolveRoute(instanceId, relativePath);
        return transportOf(route).computeDigest(route, algorithm);
    }


    // ===== Docker 辅助方法 =====

    // ===== SSH 连接辅助 =====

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
