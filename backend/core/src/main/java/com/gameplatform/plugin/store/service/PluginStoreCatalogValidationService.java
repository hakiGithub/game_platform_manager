package com.gameplatform.plugin.store.service;

import com.gameplatform.plugin.store.PluginPackageRejectedException;
import com.gameplatform.plugin.store.PluginStoreException;
import com.gameplatform.plugin.store.config.PluginStorePaths;
import com.gameplatform.plugin.store.config.PluginStoreProperties;
import com.gameplatform.plugin.store.model.PluginStoreModels.Asset;
import com.gameplatform.plugin.store.model.PluginStoreModels.CandidateJar;
import com.gameplatform.plugin.store.model.PluginStoreModels.FilteredGroup;
import com.gameplatform.plugin.store.model.PluginStoreModels.InspectionCache;
import com.gameplatform.plugin.store.model.PluginStoreModels.RemoteAsset;
import com.gameplatform.plugin.store.model.PluginStoreModels.RemoteCatalog;
import com.gameplatform.plugin.store.model.PluginStoreModels.RemoteRelease;
import com.gameplatform.plugin.store.model.PluginStoreModels.Source;
import com.gameplatform.plugin.store.model.PluginStoreModels.ValidationStatus;
import com.gameplatform.plugin.store.repository.PluginStoreRepository;
import com.gameplatform.plugin.task.TaskContext;
import com.gameplatform.util.AesUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletionService;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

/**
 * 平台插件商店的异步目录校验（ADR-0039）：元数据刷新 → 平台插件包静态校验 → 原子替换有效目录。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PluginStoreCatalogValidationService {

    private final PluginStoreRepository repository;
    private final PluginStoreRemoteClient remoteClient;
    private final PluginJarInspector jarInspector;
    private final PluginStorePaths paths;
    private final PluginStoreProperties properties;
    private final PluginStoreArtifactCache artifactCache;

    public void validateSource(String sourceId, long repoGeneration, String runId, TaskContext context) {
        Path runDir = paths.stagingRoot().resolve("validation-" + runId).normalize();
        try {
            Source source = repository.findSource(sourceId).orElse(null);
            if (!runCurrent(source, repoGeneration, runId, context)) {
                return;
            }
            paths.ensureDirectories();
            if (!runDir.startsWith(paths.stagingRoot().normalize())) {
                throw new PluginStoreException("非法校验暂存路径");
            }
            Files.createDirectories(runDir);
            String token = decryptToken(source.tokenEncrypted());

            RemoteCatalog catalog;
            try {
                catalog = remoteClient.fetchCatalog(source.provider(), source.owner(), source.repoName(), token);
            } catch (PluginStoreException e) {
                if (context.isCancelled() || context.isTimeout()) {
                    handleValidationFailure(source, repoGeneration, runId, context, e);
                    return;
                }
                throw e;
            }
            if (context.isCancelled()) {
                finishCancelled(sourceId, repoGeneration, runId);
                return;
            }
            if (context.isTimeout()) {
                throw new PluginStoreException("目录校验超时，请稍后重试");
            }

            List<Candidate> allCandidates = flattenCandidates(source.id(), repoGeneration, catalog);
            int limit = Math.max(1, properties.getMaxInspectionCandidates());
            boolean validationTruncated = allCandidates.size() > limit;
            List<Candidate> candidates = allCandidates.subList(0, Math.min(limit, allCandidates.size()));
            int total = candidates.size();
            if (!repository.updateValidationProgress(sourceId, repoGeneration, runId, 0, total, 2,
                    total == 0 ? "仓库没有候选 JAR，正在提交空目录" : "准备校验 " + total + " 个候选 JAR", System.currentTimeMillis())) {
                throw new SupersededException();
            }
            context.reportProgress(2, "待校验候选 JAR " + total + " 个");

            if (total == 0) {
                commit(sourceId, repoGeneration, runId, catalog, List.of(), List.of(), validationTruncated,
                        Set.of(), List.of());
                context.reportProgress(100, "目录校验完成，没有可发布的平台插件包");
                return;
            }
            if (context.isCancelled()) {
                finishCancelled(sourceId, repoGeneration, runId);
                return;
            }

            List<Outcome> outcomes = inspectConcurrently(source, repoGeneration, runId, token, candidates, context);
            if (context.isCancelled()) {
                finishCancelled(sourceId, repoGeneration, runId);
                return;
            }
            if (context.isTimeout()) {
                throw new PluginStoreException("目录校验超时，请稍后重试");
            }
            outcomes.sort(Comparator.comparingInt(Outcome::index));
            List<Asset> validAssets = new ArrayList<>();
            List<FilteredGroup> groups = new ArrayList<>();
            Map<String, List<String>> namesByReason = new LinkedHashMap<>();
            Map<String, String> messageByReason = new LinkedHashMap<>();
            for (Outcome outcome : outcomes) {
                InspectionCache inspection = outcome.inspection();
                Candidate candidate = candidates.get(outcome.index());
                if (inspection.eligible()) {
                    validAssets.add(toAsset(sourceId, candidate, inspection));
                } else {
                    String code = inspection.reasonCode() == null ? "PLUGIN_PACKAGE_REJECTED" : inspection.reasonCode();
                    namesByReason.computeIfAbsent(code, k -> new ArrayList<>()).add(candidate.asset().name());
                    messageByReason.putIfAbsent(code, inspection.reasonMessage() == null ? "不符合平台插件包规范" : inspection.reasonMessage());
                }
            }
            for (Map.Entry<String, List<String>> entry : namesByReason.entrySet()) {
                groups.add(new FilteredGroup(entry.getKey(), messageByReason.get(entry.getKey()),
                        entry.getValue().size(), List.copyOf(entry.getValue())));
            }
            Set<String> currentKeys = new LinkedHashSet<>();
            for (Candidate candidate : candidates) {
                currentKeys.add(candidate.cacheKey());
            }
            commit(sourceId, repoGeneration, runId, catalog, validAssets, groups, validationTruncated,
                    currentKeys, groups);
            context.log("目录校验完成: 有效 " + validAssets.size() + " 个，已过滤 "
                    + filteredCount(groups) + " 个" + (validationTruncated ? "，候选达到上限已截断" : ""));
            context.reportProgress(100, "目录校验完成：有效 " + validAssets.size() + "，已过滤 " + filteredCount(groups));
        } catch (SupersededException e) {
            log.info("[PluginStore] 目录校验 {} 已被新配置/禁用/删除取代，放弃提交", runId);
        } catch (PluginStoreException e) {
            if (context.isCancelled()) {
                finishCancelled(sourceId, repoGeneration, runId);
                return;
            }
            String message = context.isTimeout() ? "目录校验超时，请稍后重试" : e.getMessage();
            repository.finishValidationUnsuccessful(sourceId, repoGeneration, runId, ValidationStatus.FAILED,
                    message, "目录校验失败：" + message, System.currentTimeMillis());
            throw context.isTimeout() ? new PluginStoreException(message) : e;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            repository.finishValidationUnsuccessful(sourceId, repoGeneration, runId, ValidationStatus.FAILED,
                    "目录校验被中断，请重新刷新", "目录校验被中断", System.currentTimeMillis());
            throw new PluginStoreException("目录校验被中断");
        } catch (Exception e) {
            log.error("[PluginStore] 目录校验 {} 异常", runId, e);
            String message = "目录校验发生内部异常，请稍后重试";
            repository.finishValidationUnsuccessful(sourceId, repoGeneration, runId, ValidationStatus.FAILED,
                    message, message, System.currentTimeMillis());
            throw new PluginStoreException(message, e);
        } finally {
            deleteRecursively(runDir);
        }
    }

    private List<Outcome> inspectConcurrently(Source source, long repoGeneration, String runId, String token,
                                              List<Candidate> candidates, TaskContext context) throws Exception {
        int concurrency = Math.max(1, Math.min(properties.getInspectionConcurrency(), candidates.size()));
        ExecutorService pool = Executors.newFixedThreadPool(concurrency, r -> {
            Thread t = new Thread(r, "plugin-store-inspect");
            t.setDaemon(true);
            return t;
        });
        CompletionService<Outcome> completion = new ExecutorCompletionService<>(pool);
        List<Future<Outcome>> futures = new ArrayList<>();
        AtomicBoolean abort = new AtomicBoolean(false);
        AtomicInteger completed = new AtomicInteger();
        try {
            for (int i = 0; i < candidates.size(); i++) {
                final int index = i;
                final Candidate candidate = candidates.get(i);
                futures.add(completion.submit(() -> inspectOne(source, repoGeneration, runId, token,
                        candidate, index, context, abort)));
            }
            List<Outcome> outcomes = new ArrayList<>();
            for (int i = 0; i < candidates.size(); i++) {
                Future<Outcome> future = completion.take();
                Outcome outcome;
                try {
                    outcome = future.get();
                } catch (ExecutionException e) {
                    abort.set(true);
                    Throwable cause = e.getCause();
                    if (cause instanceof SupersededException se) {
                        throw se;
                    }
                    if (cause instanceof PluginStoreException pe) {
                        throw pe;
                    }
                    throw new PluginStoreException("目录校验发生内部异常，请稍后重试", cause);
                }
                outcomes.add(outcome);
                int done = completed.incrementAndGet();
                int total = candidates.size();
                int progress = Math.min(97, 4 + done * 93 / total);
                String message = "已检查 " + done + "/" + total + " 个候选 JAR";
                if (!repository.updateValidationProgress(source.id(), repoGeneration, runId, done, total,
                        progress, message, System.currentTimeMillis())) {
                    abort.set(true);
                    throw new SupersededException();
                }
                context.reportProgress(progress, message);
                if (context.isCancelled() || context.isTimeout()) {
                    abort.set(true);
                    throw new PluginStoreException(context.isCancelled() ? "操作已取消" : "目录校验超时");
                }
            }
            return outcomes;
        } finally {
            abort.set(true);
            futures.forEach(f -> f.cancel(true));
            pool.shutdownNow();
        }
    }

    private Outcome inspectOne(Source source, long repoGeneration, String runId, String token, Candidate candidate,
                               int index, TaskContext context, AtomicBoolean abort) {
        if (context.isCancelled() || context.isTimeout() || abort.get()) {
            throw new PluginStoreException(context.isCancelled() ? "操作已取消" : "目录校验超时或已中止");
        }
        InspectionCache cached = repository.findInspection(source.id(), repoGeneration, candidate.cacheKey())
                .filter(c -> c.validatorVersion() == PluginJarInspector.VALIDATOR_VERSION)
                .orElse(null);
        if (cached != null) {
            return new Outcome(index, cached);
        }
        Path part = paths.stagingRoot().resolve("validation-" + runId)
                .resolve(candidate.cacheKey() + ".part").normalize();
        try {
            remoteClient.download(source.provider(), candidate.asset().downloadUrl(), token, part,
                    ignored -> { }, () -> abort.get() || context.isCancelled() || context.isTimeout());
            String sha = PluginJarInspector.sha256(part);
            InspectionCache inspection;
            try {
                CandidateJar jar = jarInspector.inspect(part);
                inspection = new InspectionCache(candidate.cacheKey(), source.id(), repoGeneration,
                        PluginJarInspector.VALIDATOR_VERSION, true, null, null, jar.sha256(),
                        jar.pluginId(), jar.version(), jar.pluginName(), jar.pluginClass(), jar.gameCode(),
                        jar.basePackage(), jar.provider(), jar.hasUi(), jar.requires(), System.currentTimeMillis());
            } catch (PluginPackageRejectedException rejected) {
                inspection = new InspectionCache(candidate.cacheKey(), source.id(), repoGeneration,
                        PluginJarInspector.VALIDATOR_VERSION, false, rejected.getReasonCode(), rejected.getMessage(),
                        sha, null, null, null, null, null, null, null, false, null, System.currentTimeMillis());
            }
            if (!repository.saveInspectionIfCurrent(inspection, runId)) {
                throw new SupersededException();
            }
            if (inspection.eligible()) {
                artifactCache.store(part, inspection.sha256());
            }
            return new Outcome(index, inspection);
        } catch (IOException e) {
            throw new PluginStoreException("计算候选 JAR 摘要失败，请检查服务端磁盘状态", e);
        } finally {
            try {
                Files.deleteIfExists(part);
            } catch (IOException ignored) {
                // 暂存由任务 finally 与启动恢复兜底清理
            }
        }
    }

    private void handleValidationFailure(Source source, long repoGeneration, String runId, TaskContext context,
                                         PluginStoreException e) {
        if (context.isCancelled()) {
            finishCancelled(source.id(), repoGeneration, runId);
            return;
        }
        String message = context.isTimeout() ? "目录校验超时，请稍后重试" : e.getMessage();
        repository.finishValidationUnsuccessful(source.id(), repoGeneration, runId, ValidationStatus.FAILED,
                message, "目录校验失败：" + message, System.currentTimeMillis());
    }

    private void finishCancelled(String sourceId, long repoGeneration, String runId) {
        repository.finishValidationUnsuccessful(sourceId, repoGeneration, runId, ValidationStatus.CANCELLED,
                "已取消校验，保留上次有效目录", "已取消校验，保留上次有效目录", System.currentTimeMillis());
    }

    private void commit(String sourceId, long repoGeneration, String runId, RemoteCatalog catalog,
                        List<Asset> validAssets, List<FilteredGroup> groups, boolean validationTruncated,
                        Set<String> currentKeys, List<FilteredGroup> filteredGroups) {
        boolean committed = repository.completeValidation(sourceId, repoGeneration, runId, validAssets,
                filteredCount(groups), filteredGroups, validationTruncated, catalog.truncated(),
                currentKeys.size(), currentKeys, System.currentTimeMillis(), PluginJarInspector.VALIDATOR_VERSION);
        if (!committed) {
            throw new SupersededException();
        }
    }

    private static int filteredCount(List<FilteredGroup> groups) {
        return groups.stream().mapToInt(FilteredGroup::count).sum();
    }

    private List<Candidate> flattenCandidates(String sourceId, long repoGeneration, RemoteCatalog catalog) {
        List<Candidate> result = new ArrayList<>();
        for (RemoteRelease release : catalog.releases()) {
            for (RemoteAsset asset : release.assets()) {
                String identity = asset.assetId() == null || asset.assetId().isBlank()
                        ? asset.name() + "|" + asset.downloadUrl() : asset.assetId();
                String signature = identity + "|" + asset.name() + "|" + asset.size() + "|" + asset.updatedAt();
                result.add(new Candidate(release, asset, identity,
                        buildCacheKey(sourceId, repoGeneration, signature)));
            }
        }
        return result;
    }

    private Asset toAsset(String sourceId, Candidate candidate, InspectionCache inspection) {
        RemoteRelease release = candidate.release();
        RemoteAsset remote = candidate.asset();
        String rowId = UUID.nameUUIDFromBytes((sourceId + "|" + release.releaseId() + "|" + candidate.identity())
                .getBytes(StandardCharsets.UTF_8)).toString();
        return new Asset(rowId, sourceId, release.releaseId(), release.tag(), release.name(), release.prerelease(),
                remote.assetId(), remote.name(), remote.size(), remote.contentType(), remote.downloadUrl(),
                release.publishedAt(), inspection.pluginId(), inspection.pluginVersion(), inspection.pluginName(),
                inspection.pluginClass(), inspection.gameCode(), inspection.basePackage(), inspection.pluginProvider(),
                inspection.hasUi(), inspection.sha256(), inspection.requires());
    }

    private static String buildCacheKey(String sourceId, long repoGeneration, String signature) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            String raw = sourceId + "|" + repoGeneration + "|" + PluginJarInspector.VALIDATOR_VERSION + "|"
                    + signature;
            return java.util.HexFormat.of().formatHex(digest.digest(raw.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private boolean runCurrent(Source source, long generation, String runId, TaskContext context) {
        if (source == null || !source.enabled()) {
            return false;
        }
        return source.repoGeneration() == generation
                && runId.equals(source.validationRunId())
                && source.validationStatus() == ValidationStatus.VALIDATING;
    }

    private static String decryptToken(String encrypted) {
        return encrypted == null || encrypted.isBlank() ? null : AesUtil.decrypt(encrypted);
    }

    private static void deleteRecursively(Path dir) {
        if (dir == null || !Files.exists(dir)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(dir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                    // 启动恢复兜底清理
                }
            });
        } catch (IOException ignored) {
            // 启动恢复兜底清理
        }
    }

    private record Candidate(RemoteRelease release, RemoteAsset asset, String identity, String cacheKey) {
    }

    private record Outcome(int index, InspectionCache inspection) {
    }

    private static final class SupersededException extends RuntimeException {
        private SupersededException() {
            super(null, null, false, false);
        }
    }
}
