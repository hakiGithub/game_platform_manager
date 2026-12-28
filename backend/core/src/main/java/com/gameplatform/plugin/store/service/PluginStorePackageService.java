package com.gameplatform.plugin.store.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gameplatform.plugin.store.PluginStoreException;
import com.gameplatform.plugin.store.config.PluginStorePaths;
import com.gameplatform.plugin.store.config.PluginStoreProperties;
import com.gameplatform.plugin.store.model.PluginStoreModels.Asset;
import com.gameplatform.plugin.store.model.PluginStoreModels.CandidateJar;
import com.gameplatform.plugin.store.model.PluginStoreModels.DependencySpec;
import com.gameplatform.plugin.store.model.PluginStoreModels.ExistingSnapshot;
import com.gameplatform.plugin.store.model.PluginStoreModels.FileJournal;
import com.gameplatform.plugin.store.model.PluginStoreModels.InstalledPackage;
import com.gameplatform.plugin.store.model.PluginStoreModels.InstalledView;
import com.gameplatform.plugin.store.model.PluginStoreModels.InstallPlan;
import com.gameplatform.plugin.store.model.PluginStoreModels.Source;
import com.gameplatform.plugin.store.model.PluginStoreOperation;
import com.gameplatform.plugin.store.repository.PluginStoreRepository;
import com.gameplatform.plugin.service.PluginFrameworkService;
import com.gameplatform.plugin.task.TaskContext;
import com.gameplatform.plugin.task.TaskService;
import com.gameplatform.plugin.task.TaskSubmitRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.pf4j.DefaultVersionManager;
import org.pf4j.PluginDependency;
import org.pf4j.PluginManager;
import org.pf4j.PluginState;
import org.pf4j.PluginWrapper;
import org.pf4j.VersionManager;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Stream;

/**
 * 平台插件受管安装/替换/包级卸载与文件事务（ADR-0038）。
 *
 * <p>下载可以并发；只有触碰 PF4J 运行时或插件目录的短临界区由全局 {@link #mutationLock} 串行化。
 * 任何替换在动运行时前等待管理员真实确认，确认后若状态变化则中止。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PluginStorePackageService {

    public static final String TASK_INSTALL = "plugin-store-install";
    public static final String TASK_UNINSTALL = "plugin-store-uninstall";

    private final PluginStoreRepository repository;
    private final PluginStoreRemoteClient remoteClient;
    private final PluginJarInspector jarInspector;
    private final PluginStoreOperationRegistry operationRegistry;
    private final PluginStoreArtifactCache artifactCache;
    private final PluginStorePaths paths;
    private final PluginStoreProperties properties;
    private final PluginManager pluginManager;
    private final PluginFrameworkService pluginFrameworkService;
    private final TaskService taskService;
    private final ObjectMapper objectMapper;

    private final ReentrantLock mutationLock = new ReentrantLock(true);
    private final VersionManager versionManager = new DefaultVersionManager();

    public List<InstalledView> listInstalled() {
        List<InstalledView> result = new ArrayList<>();
        for (InstalledPackage pkg : repository.listInstalled()) {
            PluginWrapper wrapper = pluginManager.getPlugin(pkg.pluginId());
            boolean jarExists = Files.isRegularFile(paths.pluginsDir().resolve(pkg.jarName()).normalize());
            result.add(new InstalledView(pkg, wrapper == null ? "NOT_LOADED" : wrapper.getPluginState().name(),
                    wrapper != null, jarExists));
        }
        return result;
    }

    /**
     * 只读安装计划：依据有效目录中已解析的插件身份与当前运行时/台账计算 NEW 或 REPLACES。
     */
    public InstallPlan getInstallPlan(String assetId) {
        Asset asset = repository.findAsset(assetId)
                .orElseThrow(() -> new PluginStoreException("资产不存在或目录已刷新，请重新选择"));
        ExistingState current = inspectExistingLocked(asset.pluginId(), asset.pluginVersion());
        ExistingSnapshot existing = current == null ? null : current.snapshot();
        String fingerprint = snapshotFingerprint(existing);
        return new InstallPlan(existing == null ? "NEW" : "REPLACES", asset, existing, fingerprint);
    }

    public synchronized PluginStoreOperation submitInstall(String assetId, boolean confirmReplace,
                                                           String confirmationFingerprint, String username) {
        Asset asset = repository.findAsset(assetId)
                .orElseThrow(() -> new PluginStoreException("资产不存在或目录已刷新，请重新选择"));
        ExistingState current = inspectExistingLocked(asset.pluginId(), asset.pluginVersion());
        String currentFingerprint = snapshotFingerprint(current == null ? null : current.snapshot());
        if (current != null) {
            if (!confirmReplace || confirmationFingerprint == null
                    || !currentFingerprint.equals(confirmationFingerprint)) {
                throw new PluginStoreException("检测到同 ID 已安装插件，现有状态已变化或尚未确认替换，请重新获取安装计划");
            }
        } else if (confirmationFingerprint != null && !"NONE".equals(confirmationFingerprint)) {
            throw new PluginStoreException("现有插件状态已变化，请重新获取安装计划");
        }
        PluginStoreOperation existing = operationRegistry.findActiveInstall(assetId);
        if (existing != null) {
            return existing;
        }
        PluginStoreOperation operation = operationRegistry.createInstall(assetId, currentFingerprint);
        operation.markInstalledBy(username);
        try {
            String taskId = taskService.submit(TaskSubmitRequest.builder()
                    .taskType(TASK_INSTALL)
                    .source("MAIN")
                    .scopeType("GLOBAL")
                    .scopeKey(operation.getId())
                    .scopeName(asset.assetName())
                    .payload(Map.of("operationId", operation.getId()))
                    .build());
            operationRegistry.attachTask(operation.getId(), taskId);
            return operation;
        } catch (RuntimeException e) {
            operation.fail("提交安装任务失败：" + safeMessage(e));
            throw new PluginStoreException(operation.getError());
        }
    }

    public synchronized PluginStoreOperation submitUninstall(String pluginId, String username) {
        if (repository.findInstalled(pluginId).isEmpty()) {
            throw new PluginStoreException("该插件不是商店管理的插件包");
        }
        PluginStoreOperation existing = operationRegistry.findActiveUninstall(pluginId);
        if (existing != null) {
            return existing;
        }
        PluginStoreOperation operation = operationRegistry.createUninstall(pluginId);
        operation.markInstalledBy(username);
        try {
            String taskId = taskService.submit(TaskSubmitRequest.builder()
                    .taskType(TASK_UNINSTALL)
                    .source("MAIN")
                    .scopeType("GLOBAL")
                    .scopeKey(operation.getId())
                    .scopeName(pluginId)
                    .payload(Map.of("operationId", operation.getId()))
                    .build());
            operationRegistry.attachTask(operation.getId(), taskId);
            return operation;
        } catch (RuntimeException e) {
            operation.fail("提交卸载任务失败：" + safeMessage(e));
            throw new PluginStoreException(operation.getError());
        }
    }

    public void executeInstall(String operationId, TaskContext context) {
        PluginStoreOperation op = operationRegistry.require(operationId);
        Path stagingDir = paths.stagingRoot().resolve(operationId).normalize();
        try {
            if (!stagingDir.startsWith(paths.stagingRoot().normalize())) {
                throw new PluginStoreException("非法暂存路径");
            }
            paths.ensureDirectories();
            Files.createDirectories(stagingDir);
            Asset asset = repository.findAsset(op.getAssetId())
                    .orElseThrow(() -> new PluginStoreException("资产不存在或目录已刷新，请重新选择"));
            Source source = repository.findSource(asset.sourceId())
                    .orElseThrow(() -> new PluginStoreException("资产所属插件源已删除，请刷新页面"));
            if (!source.enabled()) {
                throw new PluginStoreException("插件源已禁用，不能安装其资产");
            }
            String token = decryptToken(source.tokenEncrypted());
            Path candidateFile = stagingDir.resolve("candidate.jar");
            Path partFile = stagingDir.resolve("download.part");

            Optional<Path> cachedArtifact = artifactCache.findVerified(asset.sha256());
            if (cachedArtifact.isPresent()) {
                // 目录校验已下载并验证过该制品；安装阶段重新核对摘要后直接复用。
                op.update(PluginStoreOperation.Status.PREPARING, 5, "复用本地已验证制品 " + asset.assetName());
                context.reportProgress(5, "复用本地已验证制品");
                context.log("命中本地已验证制品，跳过远端下载: sha256=" + asset.sha256());
                Files.copy(cachedArtifact.get(), candidateFile, StandardCopyOption.REPLACE_EXISTING);
            } else {
                op.update(PluginStoreOperation.Status.PREPARING, 1, "开始下载 JAR 资产");
                context.reportProgress(1, "开始下载 JAR 资产");
                long totalHint = asset.sizeBytes();
                remoteClient.download(source.provider(), asset, token, partFile, received -> {
                    int percent;
                    if (totalHint > 0) {
                        percent = (int) Math.min(45, received * 45 / totalHint);
                    } else {
                        percent = 20;
                    }
                    op.progress(Math.max(1, percent), "正在下载 " + asset.assetName());
                    context.reportProgress(Math.max(1, percent), "下载资产 " + formatSize(received));
                }, () -> context.isCancelled() || context.isTimeout());
                moveReplace(partFile, candidateFile);
            }
            if (context.isCancelled()) {
                throw new OperationCancelledException("操作已取消");
            }

            op.progress(46, "正在复核平台插件包规范与目录摘要");
            context.reportProgress(46, "复核平台插件包静态规范");
            CandidateJar candidate = jarInspector.inspect(candidateFile);
            if (candidate.size() > properties.getMaxArtifactSize()) {
                throw new PluginStoreException("JAR 资产超过大小上限");
            }
            if (!candidate.pluginId().equals(asset.pluginId())
                    || !candidate.version().equals(asset.pluginVersion())
                    || !candidate.sha256().equals(asset.sha256())) {
                throw new PluginStoreException("JAR 内容与目录校验结果不一致，请刷新插件源并重新确认安装");
            }
            // 安装时也回填缓存，后续替换无需为同一摘要再次下载。
            artifactCache.store(candidateFile, candidate.sha256());
            op.candidate(candidate);
            op.progress(49, "正在校验依赖约束");
            validateCandidateDependencies(candidate);
            context.log("JAR 校验通过: pluginId=" + candidate.pluginId() + ", version=" + candidate.version()
                    + ", sha256=" + candidate.sha256());

            InstalledPackage installed = installWithExpectedFingerprint(op, context, asset, source, candidate);
            context.log("插件 " + installed.pluginId() + " " + installed.version() + " 安装完成");
            op.complete("已安装 " + installed.pluginId() + " " + installed.version());
            context.reportProgress(100, "安装完成");
        } catch (OperationCancelledException e) {
            op.markCancelled(e.getMessage());
            context.log("WARN", e.getMessage());
            throw e;
        } catch (PluginStoreException e) {
            if (context.isCancelled()) {
                String cancelled = "操作已取消，未完成插件变更";
                op.markCancelled(cancelled);
                context.log("WARN", cancelled);
                throw new OperationCancelledException(cancelled);
            }
            op.fail(e.getMessage());
            context.log("ERROR", e.getMessage());
            throw e;
        } catch (IOException e) {
            String message = "写入插件暂存目录失败，请检查服务端磁盘空间与目录权限";
            op.fail(message);
            context.log("ERROR", message);
            throw new PluginStoreException(message, e);
        } catch (RuntimeException e) {
            String message = "安装插件失败，请查看任务日志";
            op.fail(message);
            log.error("插件商店安装操作 {} 异常", operationId, e);
            throw new PluginStoreException(message, e);
        } finally {
            cleanupStaging(operationId);
        }
    }

    public void executeUninstall(String operationId, TaskContext context) {
        PluginStoreOperation op = operationRegistry.require(operationId);
        try {
            uninstallWithLock(op, context);
            op.complete("已卸载插件 " + op.getTargetPluginId());
            context.reportProgress(100, "卸载完成");
        } catch (OperationCancelledException e) {
            op.markCancelled(e.getMessage());
            context.log("WARN", e.getMessage());
            throw e;
        } catch (PluginStoreException e) {
            op.fail(e.getMessage());
            context.log("ERROR", e.getMessage());
            throw e;
        } catch (RuntimeException e) {
            String message = "卸载插件失败，请查看任务日志";
            op.fail(message);
            log.error("插件商店卸载操作 {} 异常", operationId, e);
            throw new PluginStoreException(message, e);
        }
    }

    private InstalledPackage installWithExpectedFingerprint(PluginStoreOperation op, TaskContext context,
                                                            Asset asset, Source source, CandidateJar candidate) {
        mutationLock.lock();
        try {
            ExistingState current = inspectExistingLocked(candidate.pluginId(), candidate.version());
            String fingerprint = snapshotFingerprint(current == null ? null : current.snapshot());
            if (!fingerprint.equals(op.getExpectedFingerprint())) {
                throw new PluginStoreException("现有插件状态已变化，请刷新插件商店并重新确认安装");
            }
            return applyInstallLocked(op, context, asset, source, candidate, current);
        } finally {
            mutationLock.unlock();
        }
    }

    private InstalledPackage applyInstallLocked(PluginStoreOperation op, TaskContext context, Asset asset,
                                                Source source, CandidateJar candidate, ExistingState existing) {
        op.update(PluginStoreOperation.Status.APPLYING, 55, "正在准备替换插件");
        context.reportProgress(55, "准备安装 " + candidate.pluginId());
        Path pluginsDir = paths.pluginsDir();
        Path target = pluginsDir.resolve(jarFileName(candidate)).normalize();
        if (!target.startsWith(pluginsDir)) {
            throw new PluginStoreException("目标插件文件名越界");
        }
        if (existing != null && existing.oldJarPath() != null
                && !existing.oldJarPath().equals(target) && Files.exists(target)) {
            throw new PluginStoreException("目标位置已有未加载的同名插件文件，无法安全替换");
        }

        Path oldPath = existing == null ? null : existing.oldJarPath();
        boolean oldExisted = existing != null && existing.fileExists();
        String oldJarName = oldPath == null ? null : oldPath.getFileName().toString();
        Path backup = oldExisted ? paths.backupRoot().resolve(op.getId() + "-" + oldJarName) : null;
        String oldSha = oldExisted ? sha256(oldPath) : null;
        FileJournal journal = new FileJournal("INSTALL", op.getId(), candidate.pluginId(), target.toString(),
                oldPath == null ? null : oldPath.toString(), backup == null ? null : backup.toString(),
                oldSha, candidate.sha256(), oldExisted, oldJarName, System.currentTimeMillis());

        boolean oldUnloaded = false;
        boolean newWritten = false;
        boolean newLoaded = false;
        boolean committed = false;
        try {
            writeJournal(journal);
            PluginWrapper oldWrapper = pluginManager.getPlugin(candidate.pluginId());
            if (oldWrapper != null) {
                if (!pluginFrameworkService.unloadPlugin(candidate.pluginId(), false)) {
                    throw new PluginStoreException("现有插件卸载失败，未做任何更改");
                }
                oldUnloaded = true;
            }
            if (oldExisted) {
                deleteQuietly(backup);
                copyAtomic(oldPath, backup, op.getId() + "-backup");
            }
            context.reportProgress(68, "写入新插件包");
            copyIntoPluginsDir(candidate.file(), target, op.getId());
            newWritten = true;
            context.reportProgress(82, "加载新版本 " + candidate.pluginId() + " " + candidate.version());
            String loadedId = pluginFrameworkService.loadPlugin(target.toString());
            if (!candidate.pluginId().equals(loadedId)) {
                throw new PluginStoreException("新插件加载失败：PF4J 返回的插件 ID 与描述符不一致");
            }
            PluginWrapper newWrapper = pluginManager.getPlugin(candidate.pluginId());
            if (newWrapper == null || newWrapper.getPluginState() != PluginState.STARTED) {
                throw new PluginStoreException("新插件加载后未进入 STARTED 状态");
            }
            newLoaded = true;
            if (oldPath != null && !oldPath.equals(target) && Files.exists(oldPath)) {
                Files.delete(oldPath);
            }
            InstalledPackage pkg = new InstalledPackage(candidate.pluginId(), candidate.version(),
                    candidate.pluginName(), source.provider(), source.id(), source.name(), source.repoUrl(),
                    asset.releaseTag(), asset.id(), asset.assetName(), candidate.sha256(),
                    target.getFileName().toString(), System.currentTimeMillis(),
                    op.getInstalledBy() == null ? "SYSTEM" : op.getInstalledBy());
            repository.upsertInstalled(pkg);
            committed = true;
            context.reportProgress(95, "已加载并记录插件台账");
            deleteQuietly(paths.journalRoot().resolve(op.getId() + ".json"));
            if (backup != null) {
                deleteQuietly(backup);
            }
            return pkg;
        } catch (Exception e) {
            if (committed) {
                throw e instanceof RuntimeException re ? re : new PluginStoreException("安装插件失败");
            }
            RollbackOutcome rollback = rollbackInstall(candidate.pluginId(), target, oldPath, backup,
                    oldExisted, oldUnloaded, newWritten, newLoaded);
            String base = safeMessage(e);
            String suffix;
            if (rollback.success()) {
                suffix = existing == null ? "；未完成的新包已清理" : "；已恢复旧版本";
            } else {
                suffix = "；旧版本恢复失败：" + rollback.message()
                        + (backup != null && Files.exists(backup) ? "，旧包备份位置 " + backup : "");
            }
            if (rollback.success()) {
                deleteQuietly(paths.journalRoot().resolve(op.getId() + ".json"));
                if (backup != null) {
                    deleteQuietly(backup);
                }
            }
            throw new PluginStoreException(base + suffix, e);
        }
    }

    private RollbackOutcome rollbackInstall(String pluginId, Path target, Path oldPath, Path backup,
                                            boolean oldExisted, boolean oldUnloaded,
                                            boolean newWritten, boolean newLoaded) {
        List<String> errors = new ArrayList<>();
        try {
            if (newLoaded || (newWritten && pluginManager.getPlugin(pluginId) != null)) {
                if (!pluginFrameworkService.unloadPlugin(pluginId, false)) {
                    errors.add("无法卸载新加载的插件");
                }
            }
            if (newWritten) {
                deleteQuietly(target);
            }
            if (oldUnloaded && oldExisted) {
                if (backup != null && Files.isRegularFile(backup)) {
                    try {
                        copyIntoPluginsDir(backup, oldPath, "rollback-" + pluginId);
                    } catch (Exception e) {
                        errors.add("无法从备份恢复旧包");
                    }
                } else if (oldPath == null || !Files.isRegularFile(oldPath)) {
                    errors.add("旧包备份不存在");
                }
                if (errors.isEmpty() && oldPath != null) {
                    String reloaded = pluginFrameworkService.loadPlugin(oldPath.toString());
                    PluginWrapper wrapper = pluginManager.getPlugin(pluginId);
                    if (!pluginId.equals(reloaded) || wrapper == null || wrapper.getPluginState() != PluginState.STARTED) {
                        errors.add("旧包已恢复文件但重新加载失败");
                    }
                }
            }
        } catch (RuntimeException e) {
            errors.add("回滚过程异常");
        }
        return new RollbackOutcome(errors.isEmpty(), String.join("；", errors));
    }

    private void uninstallWithLock(PluginStoreOperation op, TaskContext context) {
        String pluginId = op.getTargetPluginId();
        try {
            mutationLock.lockInterruptibly();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new OperationCancelledException("卸载被中断");
        }
        try {
            InstalledPackage pkg = repository.findInstalled(pluginId)
                    .orElseThrow(() -> new PluginStoreException("该插件不是商店管理的插件包"));
            validateRemovalDependents(pluginId);
            Path pluginsDir = paths.pluginsDir();
            PluginWrapper wrapper = pluginManager.getPlugin(pluginId);
            Path jarPath = wrapper != null ? wrapper.getPluginPath().toAbsolutePath().normalize()
                    : pluginsDir.resolve(pkg.jarName()).normalize();
            if (!jarPath.startsWith(pluginsDir)) {
                throw new PluginStoreException("插件文件不在受管插件目录内，拒绝删除");
            }
            boolean oldExisted = Files.isRegularFile(jarPath);
            Path backup = paths.backupRoot().resolve(op.getId() + "-" + jarPath.getFileName());
            String oldSha = oldExisted ? sha256(jarPath) : null;
            FileJournal journal = new FileJournal("UNINSTALL", op.getId(), pluginId, jarPath.toString(),
                    jarPath.toString(), oldExisted ? backup.toString() : null, oldSha, null,
                    oldExisted, jarPath.getFileName().toString(), System.currentTimeMillis());
            op.update(PluginStoreOperation.Status.APPLYING, 30, "正在卸载运行时并删除插件包");
            context.reportProgress(30, "卸载 " + pluginId);
            boolean unloaded = false;
            boolean deleted = false;
            try {
                writeJournal(journal);
                if (oldExisted) {
                    deleteQuietly(backup);
                    copyAtomic(jarPath, backup, op.getId() + "-backup");
                }
                if (wrapper != null) {
                    if (!pluginFrameworkService.unloadPlugin(pluginId, false)) {
                        throw new PluginStoreException("插件运行时卸载失败，未删除文件");
                    }
                    unloaded = true;
                }
                if (oldExisted) {
                    Files.delete(jarPath);
                    deleted = true;
                }
                context.reportProgress(75, "删除商店安装记录");
                repository.deleteInstalled(pluginId);
                context.log("已删除插件 " + pluginId + " 的 JAR 与商店台账；业务数据与历史记录保留");
                deleteQuietly(paths.journalRoot().resolve(op.getId() + ".json"));
                if (oldExisted) {
                    deleteQuietly(backup);
                }
            } catch (Exception e) {
                List<String> errors = new ArrayList<>();
                if (deleted && oldExisted) {
                    try {
                        copyIntoPluginsDir(backup, jarPath, "uninstall-rollback-" + pluginId);
                        deleted = false;
                    } catch (Exception restoreError) {
                        errors.add("旧 JAR 已删除但无法从备份恢复");
                    }
                }
                if (unloaded && !deleted && oldExisted) {
                    String reloaded = pluginFrameworkService.loadPlugin(jarPath.toString());
                    PluginWrapper restored = pluginManager.getPlugin(pluginId);
                    if (!pluginId.equals(reloaded) || restored == null || restored.getPluginState() != PluginState.STARTED) {
                        errors.add("旧包重新加载失败");
                    }
                }
                if (errors.isEmpty()) {
                    deleteQuietly(paths.journalRoot().resolve(op.getId() + ".json"));
                    if (oldExisted) {
                        deleteQuietly(backup);
                    }
                    String base = safeMessage(e);
                    if (e instanceof PluginStoreException && !deleted) {
                        throw new PluginStoreException(base, e);
                    }
                    throw new PluginStoreException(base + (unloaded ? "；已恢复旧版本" : ""), e);
                }
                throw new PluginStoreException(safeMessage(e) + "；恢复失败："
                        + String.join("；", errors) + (backup != null && Files.exists(backup)
                        ? "，旧包备份位置 " + backup : ""), e);
            }
        } finally {
            mutationLock.unlock();
        }
    }

    private ExistingState inspectExistingLocked(String pluginId, String candidateVersion) {
        PluginWrapper runtime = pluginManager.getPlugin(pluginId);
        Optional<InstalledPackage> recordOpt = repository.findInstalled(pluginId);
        Path pluginsDir = paths.pluginsDir();
        if (recordOpt.isPresent()) {
            InstalledPackage record = recordOpt.get();
            Path oldPath = runtime != null
                    ? runtime.getPluginPath().toAbsolutePath().normalize()
                    : pluginsDir.resolve(record.jarName()).normalize();
            String version = runtime != null ? runtime.getDescriptor().getVersion() : record.version();
            String name = runtime != null ? runtime.getDescriptor().getPluginDescription() : record.pluginName();
            ExistingSnapshot snapshot = new ExistingSnapshot(pluginId, version, name, "STORE",
                    record.sourceName(), record.repoUrl(), record.releaseTag(), record.jarName());
            return new ExistingState(snapshot, oldPath, Files.isRegularFile(oldPath), runtime != null);
        }
        if (runtime != null) {
            Path oldPath = runtime.getPluginPath().toAbsolutePath().normalize();
            String jarName = oldPath.startsWith(pluginsDir) ? pluginsDir.relativize(oldPath).toString()
                    : oldPath.getFileName().toString();
            ExistingSnapshot snapshot = new ExistingSnapshot(pluginId, runtime.getDescriptor().getVersion(),
                    runtime.getDescriptor().getPluginDescription(), "LOCAL", null, null, null, jarName);
            return new ExistingState(snapshot, oldPath, Files.isRegularFile(oldPath), true);
        }
        Path target = pluginsDir.resolve(jarFileName(pluginId, candidateVersion)).normalize();
        if (Files.isRegularFile(target)) {
            ExistingSnapshot snapshot = new ExistingSnapshot(pluginId, "未知（文件未加载）", target.getFileName().toString(),
                    "LOCAL", null, null, null, target.getFileName().toString());
            return new ExistingState(snapshot, target, true, false);
        }
        return null;
    }

    private void validateCandidateDependencies(CandidateJar candidate) {
        List<String> problems = new ArrayList<>();
        for (DependencySpec dep : candidate.dependencies()) {
            if (dep.optional() || dep.pluginId().equals(candidate.pluginId())) {
                continue;
            }
            PluginWrapper wrapper = pluginManager.getPlugin(dep.pluginId());
            if (wrapper == null) {
                problems.add("缺少依赖 " + dependencyLabel(dep));
                continue;
            }
            if (wrapper.getPluginState() != PluginState.STARTED) {
                problems.add("依赖未启动 " + dependencyLabel(dep));
                continue;
            }
            String actual = wrapper.getDescriptor().getVersion();
            if (!satisfies(actual, dep.versionSupport())) {
                problems.add("依赖版本不满足 " + dep.pluginId() + " 需要 " + displayConstraint(dep.versionSupport())
                        + "，当前为 " + actual);
            }
        }
        for (PluginWrapper other : pluginManager.getPlugins()) {
            if (other.getPluginId().equals(candidate.pluginId())) {
                continue;
            }
            for (PluginDependency dep : other.getDescriptor().getDependencies()) {
                if (dep.isOptional() || !candidate.pluginId().equals(dep.getPluginId())) {
                    continue;
                }
                if (!satisfies(candidate.version(), dep.getPluginVersionSupport())) {
                    problems.add("已安装插件 " + other.getPluginId() + " 依赖 " + candidate.pluginId()
                            + displayConstraint(dep.getPluginVersionSupport()) + "，候选版本 " + candidate.version() + " 不满足");
                }
            }
        }
        if (!problems.isEmpty()) {
            throw new PluginStoreException("依赖校验失败：" + String.join("；", problems));
        }
    }

    private void validateRemovalDependents(String pluginId) {
        List<String> dependents = new ArrayList<>();
        for (PluginWrapper other : pluginManager.getPlugins()) {
            if (other.getPluginId().equals(pluginId)) {
                continue;
            }
            for (PluginDependency dep : other.getDescriptor().getDependencies()) {
                if (!dep.isOptional() && pluginId.equals(dep.getPluginId())) {
                    dependents.add(other.getPluginId() + "（需要 " + pluginId
                            + displayConstraint(dep.getPluginVersionSupport()) + "）");
                }
            }
        }
        if (!dependents.isEmpty()) {
            throw new PluginStoreException("无法卸载：以下已安装插件依赖它：" + String.join("、", dependents));
        }
    }

    private boolean satisfies(String actualVersion, String constraint) {
        if (constraint == null || constraint.isBlank() || "*".equals(constraint.trim())) {
            return true;
        }
        try {
            return versionManager.checkVersionConstraint(actualVersion, constraint.trim());
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static String dependencyLabel(DependencySpec dep) {
        return dep.pluginId() + displayConstraint(dep.versionSupport());
    }

    private static String displayConstraint(String constraint) {
        return constraint == null || constraint.isBlank() || "*".equals(constraint.trim()) ? "" : "@" + constraint.trim();
    }

    private static String jarFileName(CandidateJar candidate) {
        return jarFileName(candidate.pluginId(), candidate.version());
    }

    private static String jarFileName(String pluginId, String version) {
        return sanitize(pluginId, 80) + "-" + sanitize(version, 40) + ".jar";
    }

    private static String snapshotFingerprint(ExistingSnapshot snapshot) {
        if (snapshot == null) {
            return "NONE";
        }
        String raw = String.join("\u001f",
                nullToEmpty(snapshot.pluginId()), nullToEmpty(snapshot.version()),
                nullToEmpty(snapshot.pluginName()), nullToEmpty(snapshot.sourceKind()),
                nullToEmpty(snapshot.sourceName()), nullToEmpty(snapshot.repoUrl()),
                nullToEmpty(snapshot.releaseTag()), nullToEmpty(snapshot.jarName()));
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(raw.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    private static String sanitize(String value, int maxLength) {
        String safe = value.replaceAll("[^A-Za-z0-9._-]", "_");
        if (safe.length() > maxLength) {
            safe = safe.substring(0, maxLength);
        }
        return safe.isBlank() ? "plugin" : safe;
    }

    private void writeJournal(FileJournal journal) throws IOException {
        paths.ensureDirectories();
        Path file = paths.journalRoot().resolve(journal.operationId() + ".json");
        Path temp = paths.journalRoot().resolve(journal.operationId() + ".json.tmp");
        objectMapper.writeValue(temp.toFile(), journal);
        try {
            Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private void copyIntoPluginsDir(Path source, Path target, String tag) throws IOException {
        Path pluginsDir = paths.pluginsDir();
        Files.createDirectories(pluginsDir);
        Path temp = pluginsDir.resolve(".plugin-store-" + sanitize(tag, 80) + ".tmp");
        try {
            Files.copy(source, temp, StandardCopyOption.REPLACE_EXISTING);
            try {
                Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            deleteQuietly(temp);
        }
    }

    private static void copyAtomic(Path source, Path target, String tag) throws IOException {
        Path parent = target.getParent();
        Files.createDirectories(parent);
        Path temp = parent.resolve("." + sanitize(tag, 80) + ".tmp");
        try {
            Files.copy(source, temp, StandardCopyOption.REPLACE_EXISTING);
            try {
                Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            deleteQuietly(temp);
        }
    }

    private static void moveReplace(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private void cleanupStaging(String operationId) {
        Path dir = paths.stagingRoot().resolve(operationId).normalize();
        if (!dir.startsWith(paths.stagingRoot().normalize())) {
            return;
        }
        deleteRecursively(dir);
    }

    private static void deleteRecursively(Path dir) {
        if (!Files.exists(dir)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(dir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(PluginStorePackageService::deleteQuietly);
        } catch (IOException ignored) {
            // 清理失败不影响已结束的操作；启动恢复还会清理暂存
        }
    }

    private static void deleteQuietly(Path path) {
        if (path == null) {
            return;
        }
        try {
            Files.deleteIfExists(path);
        } catch (IOException ignored) {
            // 只读/占用文件留待启动恢复处理
        }
    }

    private static String sha256(Path file) {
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
        } catch (Exception e) {
            throw new PluginStoreException("无法计算插件文件摘要");
        }
    }

    private static String decryptToken(String encrypted) {
        return encrypted == null || encrypted.isBlank() ? null : com.gameplatform.util.AesUtil.decrypt(encrypted);
    }

    private static String safeMessage(Throwable e) {
        if (e instanceof PluginStoreException && e.getMessage() != null && !e.getMessage().isBlank()) {
            return e.getMessage();
        }
        return "安装插件失败，请查看任务日志";
    }

    private static String formatSize(long bytes) {
        if (bytes < 1024) {
            return bytes + " B";
        }
        if (bytes < 1024 * 1024) {
            return String.format(java.util.Locale.ROOT, "%.1f KiB", bytes / 1024.0);
        }
        return String.format(java.util.Locale.ROOT, "%.1f MiB", bytes / (1024.0 * 1024.0));
    }

    private record ExistingState(ExistingSnapshot snapshot, Path oldJarPath, boolean fileExists, boolean runtimeLoaded) {
    }

    private record RollbackOutcome(boolean success, String message) {
    }

    private static final class OperationCancelledException extends PluginStoreException {
        private OperationCancelledException(String message) {
            super(message);
        }
    }
}
