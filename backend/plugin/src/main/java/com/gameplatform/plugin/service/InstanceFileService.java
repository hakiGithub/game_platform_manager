package com.gameplatform.plugin.service;

import com.gameplatform.plugin.service.FileAccessService.FileInfo;
import java.nio.charset.Charset;
import java.util.List;
import java.util.function.Consumer;

/**
 * 实例感知的文件访问 SPI。
 *
 * 调用方传 (instanceId, relativePath)，实现层根据实例 deployType
 * 自动路由到 SFTP（Native）或 docker exec/cp（Docker 类）。
 *
 * relativePath 语义：相对于实例"游戏数据根目录"的路径，使用正斜杠。
 * - Native/LinuxGSM：根目录 = instance.installPath
 * - Docker/Compose/LinuxGsmDocker：根目录 = 容器内工作目录
 *   （由部署适配器写入 runtimeMetadata.containerWorkDir）
 *
 * 路径安全：禁止使用 .. 跳出根目录（实现层校验，越界抛 IllegalArgumentException）。
 */
public interface InstanceFileService {

    // ===== 文本读写 =====
    String readTextFile(long instanceId, String relativePath);
    String readTextFile(long instanceId, String relativePath, Charset charset);
    void   writeTextFile(long instanceId, String relativePath, String content);
    void   writeTextFile(long instanceId, String relativePath, String content, Charset charset);

    // ===== 二进制读写 =====
    byte[] downloadFileToMemory(long instanceId, String relativePath);
    byte[] getFileBytes(long instanceId, String relativePath, long offset, long length);

    // ===== 上传/下载 =====

    /**
     * 上传本地文件到实例（无进度回调）。
     * 等价于 {@code uploadLocalFile(instanceId, relativePath, localPath, null)}。
     */
    default void uploadLocalFile(long instanceId, String relativePath, String localPath) {
        uploadLocalFile(instanceId, relativePath, localPath, null);
    }

    /**
     * 下载实例文件到本地（无进度回调）。
     * 等价于 {@code downloadFile(instanceId, relativePath, localPath, null)}。
     */
    default void downloadFile(long instanceId, String relativePath, String localPath) {
        downloadFile(instanceId, relativePath, localPath, null);
    }

    /**
     * 上传本地文件到实例，带传输进度回调。
     *
     * <p>全链路流式传输（本地文件按流读取，不整体载入内存）。
     * 进度回调语义见 {@link FileTransferProgressCallback}；
     * {@code callback} 允许为 {@code null}（等价于无进度回调）。
     *
     * @param instanceId  实例 ID
     * @param relativePath 目标相对路径（相对实例游戏数据根目录，正斜杠）
     * @param localPath   本地源文件路径
     * @param callback    进度回调，可为 null
     */
    void uploadLocalFile(long instanceId, String relativePath, String localPath,
                         FileTransferProgressCallback callback);

    /**
     * 上传文件并设置 POSIX 权限。
     *
     * <p>默认实现保持历史行为，由调用方另行设置权限；宿主实现应在写文件时
     * 原子地完成权限设置，使容器停止期间也能安全替换可执行文件。
     */
    default void uploadLocalFile(long instanceId, String relativePath, String localPath,
                                 int mode, FileTransferProgressCallback callback) {
        uploadLocalFile(instanceId, relativePath, localPath, callback);
    }

    /**
     * 下载实例文件到本地路径，带传输进度回调。
     *
     * <p>全链路流式传输（远端文件按流写出，不整体载入内存）。
     * 进度回调语义见 {@link FileTransferProgressCallback}；
     * {@code callback} 允许为 {@code null}（等价于无进度回调）。
     *
     * @param instanceId  实例 ID
     * @param relativePath 源文件相对路径（相对实例游戏数据根目录，正斜杠）
     * @param localPath   本地目标文件路径
     * @param callback    进度回调，可为 null
     */
    void downloadFile(long instanceId, String relativePath, String localPath,
                      FileTransferProgressCallback callback);

    // ===== 文件管理 =====
    void deleteFile(long instanceId, String relativePath);
    void moveFile(long instanceId, String oldRelativePath, String newRelativePath);
    void copyFile(long instanceId, String srcRelativePath, String dstRelativePath);
    boolean exists(long instanceId, String relativePath);
    FileInfo getFileInfo(long instanceId, String relativePath);

    // ===== 目录管理 =====
    List<FileInfo> listFiles(long instanceId, String relativePath);
    void createDirectory(long instanceId, String relativePath);
    void deleteDirectory(long instanceId, String relativePath, boolean recursive);

    /**
     * 递归复制远程目录。
     *
     * <p>Native 实现通过 SSH 执行 {@code cp -r}；Docker 实现通过 {@code docker exec cp -r}
     * 在容器内复制。目标目录会先被清空，确保与源目录一致。
     */
    void copyDirectory(long instanceId, String srcRelativePath, String dstRelativePath);

    // ===== 流式增量（SourceMod 日志用）=====
    long tailFile(long instanceId, String relativePath, long offset,
                  Charset charset, Consumer<String> lineConsumer);

    /**
     * 读取文件末尾若干行，可选固定字符串过滤。
     *
     * <p>实现层负责执行远端 {@code tail -n} 与 {@code grep -F} 语义，调用方不得拼接
     * shell 命令。{@code keyword} 为空或仅空白时返回末尾行；非空时只返回包含该固定
     * 字符串的行。返回内容按原文件顺序排列。
     */
    String tailText(long instanceId, String relativePath, int lines, String keyword, Charset charset);

    // ===== 文件摘要 =====
    /**
     * 计算远程文件摘要。
     *
     * @param algorithm 算法名，如 "MD5"、"SHA-1"、"SHA-256"（MessageDigest 支持的标准名）
     * @return 摘要的十六进制小写字符串
     */
    String computeDigest(long instanceId, String relativePath, String algorithm);

    /** MD5 快捷方法，等价于 computeDigest(instanceId, relativePath, "MD5") */
    default String md5(long instanceId, String relativePath) {
        return computeDigest(instanceId, relativePath, "MD5");
    }
}
