package com.gameplatform.plugin.service;

import com.gameplatform.plugin.service.AbstractInstanceFileService.FileRoute;
import com.gameplatform.plugin.service.FileAccessService.FileInfo;

import java.nio.charset.Charset;
import java.util.List;

/**
 * 实例文件的**传输接缝**：一个路径归谁（路由）与怎么读写（执行）分开。
 *
 * <p>改造前 {@code InstanceFileServiceImpl}（783 行）用 {@code route.isNative()} 布尔分支
 * 在 22 个地方回答「我在哪种传输上」，每个文件操作都要先问一次再分叉：
 *
 * <pre>{@code
 * if (route.isNative()) {
 *     return fileAccessService.readTextFile(route.hostId, route.resolvedPath, charset);
 * }
 * return dockerReadTextFile(route, charset);
 * }</pre>
 *
 * <p>于是新增一种运行时（比如未来的非 Docker 容器）要再乘一遍分支，而
 * {@code docker exec} / {@code docker cp} 的字面量散落在 24 处。
 *
 * <p>本接口把「怎么读写」收成两种实现：宿主机文件系统与容器内。
 * {@code InstanceFileServiceImpl} 只保留**路由判定**（{@link FileRoute} 由它算好）
 * 与权限校验，执行全部下放。
 *
 * <p>实现约定：所有路径都是**已解析的绝对路径**（宿主机路径或容器内路径），
 * 实现不再做路径拼装或边界校验——那是路由层的职责。
 */
public interface InstanceFileTransport {

    /** 传输名称，仅用于日志与排障（如 "native" / "docker"）。 */
    String name();

    String readTextFile(FileRoute route, Charset charset);

    void writeTextFile(FileRoute route, String content, Charset charset);

    byte[] downloadFileToMemory(FileRoute route);

    byte[] getFileBytes(FileRoute route, long offset, long length);

    void uploadLocalFile(FileRoute route, String localPath, int mode,
                         FileTransferProgressCallback callback);

    void downloadFile(FileRoute route, String localPath,
                      FileTransferProgressCallback callback);

    void deleteFile(FileRoute route);

    void moveFile(FileRoute from, FileRoute to);

    void copyFile(FileRoute from, FileRoute to);

    boolean exists(FileRoute route);

    FileInfo getFileInfo(FileRoute route);

    List<FileInfo> listFiles(FileRoute route);

    void createDirectory(FileRoute route);

    void deleteDirectory(FileRoute route, boolean recursive);

    void copyDirectory(FileRoute from, FileRoute to);

    /**
     * 增量读取（日志跟随）。
     *
     * @param offset   起始字节偏移（负值表示从末尾算）
     * @param consumer 每读到一段就回调
     * @return 新的偏移
     */
    long tailFile(FileRoute route, long offset, Charset charset,
                  java.util.function.Consumer<String> consumer);

    String computeDigest(FileRoute route, String algorithm);
}
