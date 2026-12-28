package com.gameplatform.plugin.store.runner;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gameplatform.plugin.store.config.PluginStorePaths;
import com.gameplatform.plugin.store.model.PluginStoreModels.FileJournal;
import com.gameplatform.plugin.store.model.PluginStoreModels.InstalledPackage;
import com.gameplatform.plugin.store.repository.PluginStoreRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * 在 PF4J 自动扫描（默认最低优先级）之前回放插件商店未完成文件事务（ADR-0038）。
 */
@Slf4j
@Component
@Order(10)
@RequiredArgsConstructor
public class PluginStoreRecoveryRunner implements ApplicationRunner {

    private final PluginStorePaths paths;
    private final PluginStoreRepository repository;
    private final ObjectMapper objectMapper;

    @Override
    public void run(ApplicationArguments args) {
        try {
            paths.ensureDirectories();
            replayJournals();
            cleanStaging();
            int interrupted = repository.resetInterruptedValidations(System.currentTimeMillis(),
                    "应用重启，目录校验被中断，请重新刷新");
            if (interrupted > 0) {
                log.warn("[PluginStoreRecovery] 已标记 {} 个被应用重启中断的插件源目录校验为失败，旧有效目录保留", interrupted);
            }
            reconcileMissingJars();
        } catch (Exception e) {
            log.error("[PluginStoreRecovery] 插件商店启动恢复异常", e);
        }
    }

    private void replayJournals() {
        Path journalRoot = paths.journalRoot();
        List<Path> journals;
        try (Stream<Path> stream = Files.list(journalRoot)) {
            journals = stream.filter(p -> p.getFileName().toString().endsWith(".json"))
                    .sorted().toList();
        } catch (IOException e) {
            log.warn("[PluginStoreRecovery] 无法读取事务日志目录: {}", journalRoot);
            return;
        }
        for (Path journalPath : journals) {
            FileJournal journal;
            try {
                journal = objectMapper.readValue(journalPath.toFile(), FileJournal.class);
            } catch (Exception e) {
                log.error("[PluginStoreRecovery] 事务日志无法解析，保留待人工检查: {}", journalPath.getFileName());
                continue;
            }
            try {
                if ("UNINSTALL".equals(journal.kind())) {
                    recoverUninstall(journal, journalPath);
                } else if ("INSTALL".equals(journal.kind())) {
                    recoverInstall(journal, journalPath);
                } else {
                    log.error("[PluginStoreRecovery] 未知事务类型 {}，保留 {}", journal.kind(), journalPath.getFileName());
                }
            } catch (Exception e) {
                log.error("[PluginStoreRecovery] 回放事务 {} 失败，保留日志与备份: {}",
                        journalPath.getFileName(), e.getMessage());
            }
        }
    }

    private void recoverInstall(FileJournal journal, Path journalPath) throws IOException {
        Optional<InstalledPackage> installed = repository.findInstalled(journal.pluginId());
        if (installed.isPresent() && journal.newSha() != null && journal.newSha().equals(installed.get().sha256())) {
            log.info("[PluginStoreRecovery] 插件 {} 的新版本台账已提交，仅清理遗留事务", journal.pluginId());
            deleteJournalAndBackup(journal, journalPath);
            return;
        }
        Path target = safePath(journal.target(), paths.pluginsDir());
        Path oldPath = journal.oldJarPath() == null ? null : safePath(journal.oldJarPath(), paths.pluginsDir());
        Path backup = journal.backup() == null ? null : safePath(journal.backup(), paths.backupRoot());
        if (backup != null && Files.isRegularFile(backup)) {
            if (oldPath == null) {
                throw new IOException("事务日志缺少旧包目标路径");
            }
            if (!target.equals(oldPath)) {
                Files.deleteIfExists(target);
            }
            Files.createDirectories(oldPath.getParent());
            Files.copy(backup, oldPath, StandardCopyOption.REPLACE_EXISTING);
            log.warn("[PluginStoreRecovery] 已回滚未提交安装 {} -> 旧包 {}", journal.pluginId(), oldPath.getFileName());
        } else if (!journal.oldExisted()) {
            if (Files.exists(target)) {
                Files.delete(target);
                log.warn("[PluginStoreRecovery] 已清理未提交的新插件文件 {}", target.getFileName());
            }
        } else if (Files.isRegularFile(target) && journal.newSha() != null
                && journal.newSha().equals(sha256(target))) {
            // 备份缺失但新文件已就位：不能删除唯一证据，保留日志并明确报告。
            throw new IOException("旧包备份缺失且发现未提交的新文件，无法自动恢复旧版本");
        }
        deleteJournalAndBackup(journal, journalPath);
    }

    private void recoverUninstall(FileJournal journal, Path journalPath) throws IOException {
        Path oldPath = safePath(journal.oldJarPath(), paths.pluginsDir());
        Path backup = journal.backup() == null ? null : safePath(journal.backup(), paths.backupRoot());
        if (!repository.installedExists(journal.pluginId())) {
            deleteJournalAndBackup(journal, journalPath);
            return;
        }
        if (journal.oldExisted()) {
            if (backup == null || !Files.isRegularFile(backup)) {
                if (!Files.isRegularFile(oldPath)) {
                    throw new IOException("卸载未提交但旧包与备份均不存在");
                }
            } else {
                Files.createDirectories(oldPath.getParent());
                Files.copy(backup, oldPath, StandardCopyOption.REPLACE_EXISTING);
                log.warn("[PluginStoreRecovery] 已回滚未提交卸载，恢复插件 {}", journal.pluginId());
            }
        }
        deleteJournalAndBackup(journal, journalPath);
    }

    private void deleteJournalAndBackup(FileJournal journal, Path journalPath) {
        try {
            Files.deleteIfExists(journalPath);
        } catch (IOException e) {
            log.warn("[PluginStoreRecovery] 无法删除事务日志 {}", journalPath.getFileName());
        }
        if (journal.backup() != null) {
            try {
                Path backup = safePath(journal.backup(), paths.backupRoot());
                Files.deleteIfExists(backup);
            } catch (Exception ignored) {
                // 备份清理不阻断启动
            }
        }
    }

    private void cleanStaging() {
        Path staging = paths.stagingRoot();
        if (!Files.exists(staging)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(staging)) {
            walk.sorted(Comparator.reverseOrder())
                    .filter(p -> !p.equals(staging))
                    .forEach(p -> {
                        try {
                            Files.deleteIfExists(p);
                        } catch (IOException e) {
                            log.warn("[PluginStoreRecovery] 无法清理暂存 {}", p.getFileName());
                        }
                    });
        } catch (IOException e) {
            log.warn("[PluginStoreRecovery] 清理暂存目录失败: {}", e.getMessage());
        }
    }

    private void reconcileMissingJars() {
        try (Stream<Path> journals = Files.list(paths.journalRoot())) {
            if (journals.anyMatch(p -> p.getFileName().toString().endsWith(".json"))) {
                log.warn("[PluginStoreRecovery] 仍有未解决的插件文件事务，跳过缺失 JAR 台账清理以避免扩大问题");
                return;
            }
        } catch (IOException e) {
            log.warn("[PluginStoreRecovery] 无法确认是否仍有未解决事务，跳过缺失 JAR 台账清理: {}", e.getMessage());
            return;
        }
        for (InstalledPackage pkg : repository.listInstalled()) {
            Path jar = paths.pluginsDir().resolve(pkg.jarName()).normalize();
            if (!jar.startsWith(paths.pluginsDir()) || !Files.isRegularFile(jar)) {
                repository.deleteInstalled(pkg.pluginId());
                log.warn("[PluginStoreRecovery] 清理缺失 JAR 的商店台账: {} ({})", pkg.pluginId(), pkg.jarName());
            }
        }
    }

    private static Path safePath(String raw, Path expectedRoot) throws IOException {
        if (raw == null || raw.isBlank()) {
            throw new IOException("事务日志路径为空");
        }
        Path root = expectedRoot.toAbsolutePath().normalize();
        Path path = Path.of(raw).toAbsolutePath().normalize();
        if (!path.startsWith(root)) {
            throw new IOException("事务日志路径越界");
        }
        return path;
    }

    private static String sha256(Path file) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (InputStream in = Files.newInputStream(file)) {
                byte[] buffer = new byte[16 * 1024];
                int read;
                while ((read = in.read(buffer)) != -1) {
                    digest.update(buffer, 0, read);
                }
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
    }
}
