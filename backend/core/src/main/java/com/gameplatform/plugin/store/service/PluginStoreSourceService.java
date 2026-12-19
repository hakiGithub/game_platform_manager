package com.gameplatform.plugin.store.service;

import com.gameplatform.plugin.store.PluginStoreException;
import com.gameplatform.plugin.store.model.PluginStoreModels.Asset;
import com.gameplatform.plugin.store.model.PluginStoreModels.PluginRepositoryUrl;
import com.gameplatform.plugin.store.model.PluginStoreModels.Source;
import com.gameplatform.plugin.store.model.PluginStoreModels.ValidationStatus;
import com.gameplatform.plugin.store.repository.PluginStoreRepository;
import com.gameplatform.plugin.store.task.PluginStoreRefreshTaskHandler;
import com.gameplatform.plugin.task.TaskService;
import com.gameplatform.plugin.task.TaskSubmitRequest;
import com.gameplatform.service.TaskAdminService;
import com.gameplatform.util.AesUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 商店源生命周期：元数据连通性先在保存前同步验证；完整平台插件包校验一律异步任务化（ADR-0039）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PluginStoreSourceService {

    private final PluginStoreRepository repository;
    private final PluginStoreRemoteClient remoteClient;
    private final TaskService taskService;
    private final TaskAdminService taskAdminService;

    public List<Source> listSources() {
        return repository.listSources();
    }

    public Source requireSource(String id) {
        return repository.findSource(id).orElseThrow(() -> new PluginStoreException("插件源不存在"));
    }

    public List<Asset> listAssets(String sourceId) {
        requireSource(sourceId);
        return repository.listAssets(sourceId);
    }

    public Source createSource(String name, String repoUrl, String token) {
        PluginRepositoryUrl parsed = PluginRepositoryUrlParser.parse(repoUrl);
        String normalizedName = normalizeName(name, parsed.slug());
        String plainToken = normalizeToken(token);
        // Q6：保存前只同步验证元数据连通性/鉴权；完整目录校验由后台任务执行
        remoteClient.fetchCatalog(parsed.provider(), parsed.owner(), parsed.repo(), plainToken);
        long now = System.currentTimeMillis();
        String id = UUID.randomUUID().toString();
        Source created = new Source(id, normalizedName, parsed.provider(), parsed.canonicalUrl(), parsed.owner(),
                parsed.repo(), encryptToken(plainToken), true, null, null, null, 0, 0, false, false,
                ValidationStatus.IDLE, 0, "等待校验", 0, 0, null, null, 0L, List.of(), now, now);
        repository.insertSource(created);
        return launchValidation(id);
    }

    public Source updateSource(String id, String name, String repoUrl, String token, boolean clearToken) {
        Source old = requireSource(id);
        PluginRepositoryUrl parsed = PluginRepositoryUrlParser.parse(repoUrl);
        String normalizedName = normalizeName(name, parsed.slug());
        String encryptedToken;
        String plainToken;
        if (clearToken) {
            encryptedToken = null;
            plainToken = null;
        } else if (token != null && !token.isBlank()) {
            plainToken = normalizeToken(token);
            encryptedToken = encryptToken(plainToken);
        } else {
            encryptedToken = old.tokenEncrypted();
            plainToken = decryptToken(encryptedToken);
        }
        // 元数据连通性/鉴权失败时不保存、不动旧配置与旧目录
        remoteClient.fetchCatalog(parsed.provider(), parsed.owner(), parsed.repo(), plainToken);
        cancelActiveValidation(old, "编辑插件源，旧校验已取消");
        boolean repoChanged = old.provider() != parsed.provider()
                || !parsed.canonicalUrl().equals(old.repoUrl());
        long generation = old.repoGeneration() + (repoChanged ? 1L : 0L);
        long now = System.currentTimeMillis();
        Source updated = new Source(old.id(), normalizedName, parsed.provider(), parsed.canonicalUrl(), parsed.owner(),
                parsed.repo(), encryptedToken, old.enabled(), null, null, null, 0, 0, false, false,
                ValidationStatus.IDLE, 0, "等待校验", 0, 0, null, null, generation, List.of(), old.createdAt(), now);
        // 编辑后旧目录不再对应当前配置，立即清空；只有仓库范围改变才清校验缓存
        repository.updateSourceConfigAndClearCatalog(updated, repoChanged);
        if (!updated.enabled()) {
            return requireSource(id);
        }
        return launchValidation(id);
    }

    public Source refreshSource(String id) {
        Source source = requireSource(id);
        if (!source.enabled()) {
            throw new PluginStoreException("插件源已禁用，启用后再刷新");
        }
        if (source.validationStatus() == ValidationStatus.VALIDATING) {
            throw new PluginStoreException("该插件源正在校验中，请等待当前校验结束");
        }
        return launchValidation(id);
    }

    public void setEnabled(String id, boolean enabled) {
        Source source = requireSource(id);
        long now = System.currentTimeMillis();
        if (!enabled) {
            cancelActiveValidation(source, "已禁用插件源，校验已取消");
            repository.setSourceEnabled(id, false, now);
        } else {
            if (source.enabled()) {
                return;
            }
            repository.enableSource(id, source.lastSuccessAt() != null, now);
        }
    }

    public void deleteSource(String id) {
        Source source = requireSource(id);
        cancelTaskOnly(source);
        repository.deleteSource(id);
    }

    /**
     * 条件化登记 VALIDATING 并提交任务。保存已成功但任务提交失败时，源保留并明确标记失败。
     */
    private Source launchValidation(String id) {
        Source source = requireSource(id);
        if (!source.enabled()) {
            return source;
        }
        long now = System.currentTimeMillis();
        String runId = UUID.randomUUID().toString();
        if (!repository.beginValidation(id, source.repoGeneration(), runId, now)) {
            Source latest = requireSource(id);
            if (latest.validationStatus() == ValidationStatus.VALIDATING) {
                throw new PluginStoreException("该插件源正在校验中，请等待当前校验结束");
            }
            return latest;
        }
        try {
            String taskId = taskService.submit(TaskSubmitRequest.builder()
                    .taskType(PluginStoreRefreshTaskHandler.TASK_TYPE)
                    .source("MAIN")
                    .scopeType("GLOBAL")
                    .scopeKey(id)
                    .scopeName(source.name())
                    .payload(Map.of("sourceId", id, "repoGeneration", source.repoGeneration(), "runId", runId))
                    .build());
            repository.attachValidationTask(id, runId, taskId);
            return requireSource(id);
        } catch (RuntimeException e) {
            log.error("[PluginStore] 提交目录校验任务失败: sourceId={}", id, e);
            String message = "提交目录校验任务失败，请稍后刷新重试";
            repository.finishValidationUnsuccessful(id, source.repoGeneration(), runId, ValidationStatus.FAILED,
                    message, message, System.currentTimeMillis());
            return requireSource(id);
        }
    }

    private void cancelActiveValidation(Source source, String message) {
        if (source.validationStatus() != ValidationStatus.VALIDATING) {
            return;
        }
        cancelTaskOnly(source);
        repository.cancelValidationForSource(source.id(), ValidationStatus.CANCELLED, message, null,
                System.currentTimeMillis());
    }

    private void cancelTaskOnly(Source source) {
        if (source.validationStatus() == ValidationStatus.VALIDATING
                && source.validationTaskId() != null && !source.validationTaskId().isBlank()) {
            try {
                taskAdminService.cancel(source.validationTaskId());
            } catch (RuntimeException e) {
                log.info("[PluginStore] 取消旧校验任务未生效（可能已结束）: taskId={}, reason={}",
                        source.validationTaskId(), e.getMessage());
            }
        }
    }

    public static boolean hasToken(Source source) {
        return source.tokenEncrypted() != null && !source.tokenEncrypted().isBlank();
    }

    private static String normalizeName(String name, String fallback) {
        String value = name == null || name.isBlank() ? fallback : name.trim();
        if (value.length() > 100) {
            throw new PluginStoreException("源名称不能超过 100 个字符");
        }
        return value;
    }

    private static String normalizeToken(String token) {
        if (token == null || token.isBlank()) {
            return null;
        }
        String value = token.trim();
        if (value.length() > 4096) {
            throw new PluginStoreException("访问令牌长度异常");
        }
        return value;
    }

    private static String encryptToken(String plain) {
        return plain == null ? null : AesUtil.encrypt(plain);
    }

    private static String decryptToken(String encrypted) {
        return encrypted == null || encrypted.isBlank() ? null : AesUtil.decrypt(encrypted);
    }
}
