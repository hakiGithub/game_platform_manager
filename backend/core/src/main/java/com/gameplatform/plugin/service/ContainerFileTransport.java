package com.gameplatform.plugin.service;

import com.gameplatform.hostaccess.CommandResult;
import com.gameplatform.hostaccess.RemoteHost;
import com.gameplatform.plugin.service.AbstractInstanceFileService.FileRoute;
import com.gameplatform.plugin.service.FileAccessService.FileInfo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * 容器内文件传输：目标路径在容器里，必须经 {@code docker exec} / {@code docker cp} 读写。
 *
 * <p>**全仓库只有这个类出现 {@code docker exec} / {@code docker cp} 字面量**
 * （用于文件读写；Docker 管理 API 与控制台不在其列）。改造前这两类命令散落在
 * {@code InstanceFileServiceImpl} 的 24 处，每个文件操作都要先问一次「我是不是容器」。
 *
 * <p>三个重复出现的技巧集中在这里：
 * <ol>
 *   <li>读文本走 {@code base64 -w0}，避免字符集在 SSH 传输中损坏</li>
 *   <li>大内容写走「SFTP 到宿主临时文件 → {@code docker cp} 进容器」，避免
 *       {@code Argument list too long}</li>
 *   <li>取字节范围走 {@code tail -c | dd | base64}，容器内没有随机访问 API</li>
 * </ol>
 */
@Slf4j
@RequiredArgsConstructor
public class ContainerFileTransport implements InstanceFileTransport {

    private final RemoteHost remoteHost;
    private final FileAccessService fileAccessService;

    @Override
    public String name() {
        return "docker";
    }

    // ==================== 文本 ====================

    @Override
    public String readTextFile(FileRoute route, Charset charset) {
        CommandResult r = execInContainer(route, "base64 -w0 " + shellQuote(route.resolvedPath));
        if (r.getExitCode() != 0) {
            throw new RuntimeException("读取容器文件失败: " + r.getError());
        }
        return new String(Base64.getDecoder().decode(r.getOutput().trim()), charset);
    }

    @Override
    public void writeTextFile(FileRoute route, String content, Charset charset) {
        // 内容经 SFTP 写宿主临时文件，再 docker cp 进容器：
        // 不把大内容内联进 docker exec 参数（会触发 Argument list too long）
        String tempHostPath = "/tmp/.gp-write-" + UUID.randomUUID();
        try {
            fileAccessService.writeTextFile(route.hostId, tempHostPath, content, charset);
            String parentDir = parentOf(route.resolvedPath);
            if (parentDir != null) {
                remoteHost.exec(route.hostId,
                        "docker exec " + route.containerId + " mkdir -p " + shellQuote(parentDir));
            }
            copyIntoContainer(route, tempHostPath);
        } finally {
            cleanupTemp(route.hostId, tempHostPath);
        }
    }

    // ==================== 字节 ====================

    @Override
    public byte[] downloadFileToMemory(FileRoute route) {
        // docker cp 的目标必须在宿主机（传本地 Windows 路径会被当成容器引用），再经 SFTP 读回
        String tempHostPath = "/tmp/.gp-download-" + UUID.randomUUID();
        try {
            copyOutOfContainer(route, tempHostPath);
            return fileAccessService.downloadFileToMemory(route.hostId, tempHostPath);
        } finally {
            cleanupTemp(route.hostId, tempHostPath);
        }
    }

    @Override
    public byte[] getFileBytes(FileRoute route, long offset, long length) {
        // 容器内没有随机访问 API：tail -c 定位起点，dd 截长度，base64 防传输损坏
        long start = offset >= 0 ? offset + 1 : 1;
        String innerCmd = String.format(
                "tail -c +%d %s 2>/dev/null | dd bs=1 count=%d 2>/dev/null | base64 -w0",
                start, shellQuote(route.resolvedPath), length);
        CommandResult r = execInContainer(route, innerCmd);
        if (r.getExitCode() != 0) {
            throw new RuntimeException("读取容器文件字节失败: " + r.getError());
        }
        return Base64.getDecoder().decode(r.getOutput().trim());
    }

    // ==================== 上传/下载 ====================

    @Override
    public void uploadLocalFile(FileRoute route, String localPath, int mode,
                                FileTransferProgressCallback callback) {
        // 先 SFTP 上传到宿主 temp（进度覆盖这一段），再 docker cp 进容器（无进度）
        String tempHostPath = "/tmp/.gp-upload-" + UUID.randomUUID();
        try {
            boolean uploaded = remoteHost.upload(route.hostId, localPath, tempHostPath, callback);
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
            copyIntoContainer(route, tempHostPath);
        } finally {
            cleanupTemp(route.hostId, tempHostPath);
        }
    }

    @Override
    public void downloadFile(FileRoute route, String localPath,
                             FileTransferProgressCallback callback) {
        String tempHostPath = "/tmp/.gp-download-" + UUID.randomUUID();
        try {
            copyOutOfContainer(route, tempHostPath);
            fileAccessService.downloadFile(route.hostId, tempHostPath, localPath, callback);
        } finally {
            cleanupTemp(route.hostId, tempHostPath);
        }
    }

    // ==================== 单条目操作 ====================

    @Override
    public void deleteFile(FileRoute route) {
        execInContainer(route, "rm -f " + shellQuote(route.resolvedPath));
    }

    @Override
    public void moveFile(FileRoute from, FileRoute to) {
        execInContainer(from, "mv " + shellQuote(from.resolvedPath) + " " + shellQuote(to.resolvedPath));
    }

    @Override
    public void copyFile(FileRoute from, FileRoute to) {
        execInContainer(from, "cp -a " + shellQuote(from.resolvedPath) + " " + shellQuote(to.resolvedPath));
    }

    @Override
    public boolean exists(FileRoute route) {
        CommandResult r = execInContainer(route, "test -e " + shellQuote(route.resolvedPath));
        return r.getExitCode() == 0;
    }

    @Override
    public FileInfo getFileInfo(FileRoute route) {
        CommandResult r = execInContainer(route, "ls -la " + shellQuote(route.resolvedPath));
        if (r.getExitCode() != 0) {
            throw new RuntimeException("读取容器文件信息失败: " + r.getError());
        }
        List<FileInfo> infos = parseLsOutput(r.getOutput(), parentOf(route.resolvedPath));
        return infos.isEmpty() ? null : infos.get(0);
    }

    @Override
    public List<FileInfo> listFiles(FileRoute route) {
        // 优先 GNU find -printf（字段明确，尤其权限）；BusyBox 不支持时回退 ls -la。
        // 解析失败不能伪装成空目录 —— 那会让「插件列表为空」看起来像正常结果。
        String path = shellQuote(route.resolvedPath);
        CommandResult r = execInContainer(route,
                "find " + path + " -mindepth 1 -maxdepth 1 "
                        + "-printf '%y\\t%m\\t%s\\t%T@\\t%f\\n'");
        if (r.getExitCode() == 0) {
            List<FileInfo> parsed = parseFindOutput(r.getOutput(), route.resolvedPath);
            if (parsed != null) {
                return parsed;
            }
        }
        CommandResult fallback = execInContainer(route, "ls -la " + path);
        if (fallback.getExitCode() != 0) {
            return List.of();
        }
        return parseLsOutput(fallback.getOutput(), route.resolvedPath);
    }

    /** GNU find -printf 输出 → FileInfo；任一行格式不符返回 null（由调用方回退 ls）。 */
    private List<FileInfo> parseFindOutput(String findOutput, String basePath) {
        if (findOutput == null || findOutput.isBlank()) {
            return List.of();
        }
        List<FileInfo> result = new ArrayList<>();
        for (String line : findOutput.lines().toList()) {
            if (line.isBlank()) {
                continue;
            }
            String[] parts = line.split("\t", 5);
            if (parts.length != 5) {
                return null;
            }
            FileInfo info = new FileInfo();
            info.setName(parts[4]);
            info.setPath(basePath + "/" + parts[4]);
            info.setDirectory("d".equals(parts[0]));
            info.setPermissions(formatOctalPermissions(parts[1]));
            try {
                info.setSize(Long.parseLong(parts[2]));
            } catch (NumberFormatException e) {
                info.setSize(0L);
            }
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

    @Override
    public void createDirectory(FileRoute route) {
        execInContainer(route, "mkdir -p " + shellQuote(route.resolvedPath));
    }

    @Override
    public void deleteDirectory(FileRoute route, boolean recursive) {
        execInContainer(route, (recursive ? "rm -rf " : "rmdir ") + shellQuote(route.resolvedPath));
    }

    @Override
    public void copyDirectory(FileRoute from, FileRoute to) {
        execInContainer(from, "cp -a " + shellQuote(from.resolvedPath) + " " + shellQuote(to.resolvedPath));
    }

    // ==================== 增量读 / 摘要 ====================

    @Override
    public long tailFile(FileRoute route, long offset, Charset charset, Consumer<String> consumer) {
        // 容器内日志跟随：按行读，起点用 tail -c +N
        long start = offset >= 0 ? offset + 1 : 1;
        CommandResult r = execInContainer(route,
                "tail -c +" + start + " " + shellQuote(route.resolvedPath) + " 2>/dev/null");
        if (r.getExitCode() != 0 || r.getOutput() == null || r.getOutput().isEmpty()) {
            return offset;
        }
        String output = r.getOutput();
        output.lines().forEach(consumer);
        return offset + output.getBytes(charset).length;
    }

    @Override
    public String computeDigest(FileRoute route, String algorithm) {
        String sumCmd = digestCommand(algorithm);
        // 统一「docker cp 到宿主再算」：容器镜像不一定带 *sum，两条路径只走一条更好预测
        String tempHostPath = "/tmp/.gp-digest-" + UUID.randomUUID();
        try {
            copyOutOfContainer(route, tempHostPath);
            CommandResult sum = remoteHost.exec(route.hostId,
                    sumCmd + " " + tempHostPath);  // 自生成的 /tmp 路径不含特殊字符，不加引号
            if (sum.getExitCode() == 127) {
                throw new UnsupportedOperationException("主机不支持 " + sumCmd + " 命令");
            }
            if (sum.getExitCode() != 0) {
                throw new RuntimeException("摘要计算失败: " + sum.getError());
            }
            return sum.getOutput().trim().split("\\s+")[0];
        } finally {
            cleanupTemp(route.hostId, tempHostPath);
        }
    }

    // ==================== docker 命令（唯一出现处） ====================

    /**
     * 在容器内执行任意命令（供 SDK 抽象的 {@code executeDockerCommand} 复用）。
     *
     * <p>返回 SDK 的 {@code CommandResult} 而非 hostaccess 的：抽象方法签名要求如此。
     */
    public FileAccessService.CommandResult execInContainerCommand(FileRoute route, String innerCommand) {
        CommandResult src = execInContainer(route, innerCommand);
        FileAccessService.CommandResult result = new FileAccessService.CommandResult();
        result.setSuccess(src.isSuccess());
        result.setExitCode(src.getExitCode());
        result.setOutput(src.getOutput());
        result.setError(src.getError());
        return result;
    }

    /** 在容器内执行命令。 */
    private CommandResult execInContainer(FileRoute route, String innerCmd) {
        String escaped = innerCmd.replace("'", "'\\''");
        String cmd = "docker exec " + route.containerId + " sh -c '" + escaped + "'";
        CommandResult r = remoteHost.exec(route.hostId, cmd);
        if (r.getExitCode() != 0 && !innerCmd.startsWith("test -e")) {
            log.warn("docker exec 失败: cmd={}, exit={}, stderr={}",
                    innerCmd, r.getExitCode(), r.getError());
        }
        return r;
    }

    /** 宿主路径 → 容器路径。 */
    private void copyIntoContainer(FileRoute route, String hostPath) {
        CommandResult r = remoteHost.exec(route.hostId,
                "docker cp " + shellQuote(hostPath) + " "
                        + route.containerId + ":" + shellQuote(route.resolvedPath));
        if (r.getExitCode() != 0) {
            throw new RuntimeException("docker cp 进容器失败: " + r.getError());
        }
    }

    /** 容器路径 → 宿主路径。 */
    private void copyOutOfContainer(FileRoute route, String hostPath) {
        CommandResult r = remoteHost.exec(route.hostId,
                "docker cp " + route.containerId + ":" + shellQuote(route.resolvedPath)
                        + " " + shellQuote(hostPath));
        if (r.getExitCode() != 0) {
            throw new RuntimeException("docker cp 失败: " + r.getError());
        }
    }

    // ==================== 工具 ====================

    private void cleanupTemp(long hostId, String path) {
        try {
            remoteHost.exec(hostId, "rm -f " + shellQuote(path));
        } catch (Exception e) {
            log.debug("清理临时文件失败: {}. {}", path, e.getMessage());
        }
    }

    private static String parentOf(String path) {
        int idx = path.lastIndexOf('/');
        return idx > 0 ? path.substring(0, idx) : null;
    }

    private static String formatMode(int mode) {
        return String.format("%04o", mode);
    }

    static String digestCommand(String algorithm) {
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

    /** ls -la 输出 → FileInfo 列表（跳过 total 行与 . / ..）。 */
    private List<FileInfo> parseLsOutput(String lsOutput, String basePath) {
        List<FileInfo> result = new ArrayList<>();
        if (lsOutput == null) {
            return result;
        }
        for (String line : lsOutput.lines().toList()) {
            if (line.startsWith("total") || line.isEmpty()) {
                continue;
            }
            String[] parts = line.split("\\s+", 9);
            if (parts.length < 9) {
                continue;
            }
            String name = parts[8];
            if (".".equals(name) || "..".equals(name)) {
                continue;
            }
            FileInfo info = new FileInfo();
            info.setName(name);
            info.setPath((basePath == null ? "" : basePath) + "/" + name);
            info.setDirectory(parts[0].startsWith("d"));
            info.setPermissions(parts[0]);
            try {
                info.setSize(Long.parseLong(parts[4]));
            } catch (NumberFormatException e) {
                info.setSize(0L);
            }
            result.add(info);
        }
        return result;
    }

    private static String shellQuote(String v) {
        return "'" + v.replace("'", "'\\''") + "'";
    }
}
