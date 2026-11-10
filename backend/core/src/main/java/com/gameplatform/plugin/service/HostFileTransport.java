package com.gameplatform.plugin.service;

import com.gameplatform.plugin.service.AbstractInstanceFileService.FileRoute;
import com.gameplatform.plugin.service.FileAccessService.FileInfo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.nio.charset.Charset;
import java.util.List;
import java.util.function.Consumer;

/**
 * 宿主机文件系统传输：实例目录直接落在主机上（linuxgsm / native 等）。
 *
 * <p>本实现几乎全是委托——{@link FileAccessService} 早已封装了宿主侧的全部操作。
 * 它存在的意义是**让路由层不必再问「我是不是 native」**：
 * 调用方拿到的是接口，两种传输在 {@link InstanceFileServiceImpl} 里由路由选一次。
 */
@Slf4j
@RequiredArgsConstructor
public class HostFileTransport implements InstanceFileTransport {

    private final FileAccessService fileAccessService;
    private final com.gameplatform.hostaccess.RemoteHost remoteHost;

    @Override
    public String name() {
        return "native";
    }

    @Override
    public String readTextFile(FileRoute route, Charset charset) {
        return fileAccessService.readTextFile(route.hostId, route.resolvedPath, charset);
    }

    @Override
    public void writeTextFile(FileRoute route, String content, Charset charset) {
        fileAccessService.writeTextFile(route.hostId, route.resolvedPath, content, charset);
    }

    @Override
    public byte[] downloadFileToMemory(FileRoute route) {
        return fileAccessService.downloadFileToMemory(route.hostId, route.resolvedPath);
    }

    @Override
    public byte[] getFileBytes(FileRoute route, long offset, long length) {
        return fileAccessService.getFileBytes(route.hostId, route.resolvedPath, offset, length);
    }

    @Override
    public void uploadLocalFile(FileRoute route, String localPath, int mode,
                                FileTransferProgressCallback callback) {
        fileAccessService.uploadLocalFile(route.hostId, route.resolvedPath, localPath, callback);
    }

    @Override
    public void downloadFile(FileRoute route, String localPath,
                             FileTransferProgressCallback callback) {
        fileAccessService.downloadFile(route.hostId, route.resolvedPath, localPath, callback);
    }

    @Override
    public void deleteFile(FileRoute route) {
        fileAccessService.deleteFile(route.hostId, route.resolvedPath);
    }

    @Override
    public void moveFile(FileRoute from, FileRoute to) {
        fileAccessService.moveFile(from.hostId, from.resolvedPath, to.resolvedPath);
    }

    @Override
    public void copyFile(FileRoute from, FileRoute to) {
        fileAccessService.executeCommand(to.hostId,
                "cp -a " + shellQuote(from.resolvedPath) + " " + shellQuote(to.resolvedPath), 60000);
    }

    @Override
    public boolean exists(FileRoute route) {
        return fileAccessService.exists(route.hostId, route.resolvedPath);
    }

    @Override
    public FileInfo getFileInfo(FileRoute route) {
        return fileAccessService.getFileInfo(route.hostId, route.resolvedPath);
    }

    @Override
    public List<FileInfo> listFiles(FileRoute route) {
        return fileAccessService.listFiles(route.hostId, route.resolvedPath);
    }

    @Override
    public void createDirectory(FileRoute route) {
        fileAccessService.createDirectory(route.hostId, route.resolvedPath);
    }

    @Override
    public void deleteDirectory(FileRoute route, boolean recursive) {
        fileAccessService.deleteDirectory(route.hostId, route.resolvedPath, recursive);
    }

    @Override
    public void copyDirectory(FileRoute from, FileRoute to) {
        fileAccessService.executeCommand(to.hostId,
                "cp -a " + shellQuote(from.resolvedPath) + " " + shellQuote(to.resolvedPath), 120000);
    }

    @Override
    public long tailFile(FileRoute route, long offset, Charset charset, Consumer<String> consumer) {
        return fileAccessService.tailFile(route.hostId, route.resolvedPath, offset, charset, consumer);
    }

    @Override
    public String computeDigest(FileRoute route, String algorithm) {
        String sumCmd = ContainerFileTransport.digestCommand(algorithm);
        // 直接执行 *sum（不做 shell 管道）：输出形如 "<hash>  <path>"，取首列
        com.gameplatform.hostaccess.CommandResult r =
                remoteHost.exec(route.hostId, sumCmd + " " + route.resolvedPath);
        if (r.getExitCode() == 127) {
            throw new UnsupportedOperationException("主机不支持 " + sumCmd + " 命令");
        }
        if (r.getExitCode() != 0) {
            throw new RuntimeException("摘要计算失败: " + r.getError());
        }
        return r.getOutput().trim().split("\\s+")[0];
    }

    /** POSIX 单引号转义（本地副本，避免跨包依赖 adapter 的助手）。 */
    private static String shellQuote(String v) {
        return "'" + v.replace("'", "'\\''") + "'";
    }
}
