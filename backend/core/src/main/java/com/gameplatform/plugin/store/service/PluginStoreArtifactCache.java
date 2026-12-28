package com.gameplatform.plugin.store.service;

import com.gameplatform.plugin.store.config.PluginStorePaths;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * 已通过目录校验的 JAR 制品本地缓存。
 *
 * <p>缓存只是传输加速，不是信任来源：每次安装命中都要重新计算 SHA-256，
 * 必须与已校验目录中的摘要一致；摘要不匹配的缓存文件会被删除并回退远端下载。
 * 缓存目录位于 {@code plugins/.store/artifacts}，文件名即 SHA-256。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PluginStoreArtifactCache {

    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");

    private final PluginStorePaths paths;

    /**
     * 查找摘要匹配的本地制品；不可用或摘要不匹配时返回空。
     */
    public Optional<Path> findVerified(String expectedSha256) {
        String sha = normalizeSha(expectedSha256);
        if (sha == null) {
            return Optional.empty();
        }
        Path root = paths.artifactCacheRoot().toAbsolutePath().normalize();
        Path cached = root.resolve(sha + ".jar").normalize();
        if (!cached.startsWith(root) || !Files.isRegularFile(cached)) {
            return Optional.empty();
        }
        try {
            String actual = PluginJarInspector.sha256(cached);
            if (sha.equals(actual)) {
                log.info("[PluginStore] 本地制品缓存命中: {} ({} bytes)", cached.getFileName(), Files.size(cached));
                return Optional.of(cached);
            }
            log.warn("[PluginStore] 本地制品缓存摘要不匹配，删除并回退远端下载: {}", cached.getFileName());
            Files.deleteIfExists(cached);
        } catch (IOException e) {
            log.warn("[PluginStore] 读取本地制品缓存失败，回退远端下载: {}", e.getMessage());
        }
        return Optional.empty();
    }

    /**
     * 把已通过校验的 JAR 写入缓存；失败只记录日志，不影响校验或安装主流程。
     */
    public void store(Path downloaded, String expectedSha256) {
        String sha = normalizeSha(expectedSha256);
        if (downloaded == null || sha == null || !Files.isRegularFile(downloaded)) {
            return;
        }
        Path temp = null;
        try {
            paths.ensureDirectories();
            Path root = paths.artifactCacheRoot().toAbsolutePath().normalize();
            Path target = root.resolve(sha + ".jar").normalize();
            if (!target.startsWith(root)) {
                throw new IOException("非法缓存路径");
            }
            if (Files.isRegularFile(target)) {
                return;
            }
            temp = root.resolve(sha + "." + UUID.randomUUID() + ".tmp");
            Files.copy(downloaded, temp);
            try {
                Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
            temp = null;
            log.info("[PluginStore] 已写入本地制品缓存: {} ({} bytes)", target.getFileName(), Files.size(target));
        } catch (IOException e) {
            log.warn("[PluginStore] 写入本地制品缓存失败，不影响主流程: {}", e.getMessage());
        } finally {
            if (temp != null) {
                try {
                    Files.deleteIfExists(temp);
                } catch (IOException ignored) {
                    // 清理临时文件失败不影响主流程
                }
            }
        }
    }

    private static String normalizeSha(String value) {
        if (value == null) {
            return null;
        }
        String sha = value.trim().toLowerCase(Locale.ROOT);
        return SHA256.matcher(sha).matches() ? sha : null;
    }
}
