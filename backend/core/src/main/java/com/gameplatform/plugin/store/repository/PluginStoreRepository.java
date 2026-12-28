package com.gameplatform.plugin.store.repository;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gameplatform.plugin.store.model.PluginStoreModels.Asset;
import com.gameplatform.plugin.store.model.PluginStoreModels.FilteredGroup;
import com.gameplatform.plugin.store.model.PluginStoreModels.InspectionCache;
import com.gameplatform.plugin.store.model.PluginStoreModels.InstalledPackage;
import com.gameplatform.plugin.store.model.PluginStoreModels.Provider;
import com.gameplatform.plugin.store.model.PluginStoreModels.Source;
import com.gameplatform.plugin.store.model.PluginStoreModels.ValidationStatus;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * 平台插件商店持久化的唯一 JDBC 访问点。有效目录替换、校验缓存和安装台账均在事务内完成。
 */
@Repository
@RequiredArgsConstructor
public class PluginStoreRepository {

    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;

    private final RowMapper<Source> sourceMapper = (rs, i) -> new Source(
            rs.getString("id"),
            rs.getString("name"),
            Provider.valueOf(rs.getString("provider")),
            rs.getString("repo_url"),
            rs.getString("repo_owner"),
            rs.getString("repo_name"),
            rs.getString("token_encrypted"),
            rs.getInt("enabled") == 1,
            nullableLong(rs, "last_success_at"),
            nullableLong(rs, "last_attempt_at"),
            rs.getString("last_error"),
            rs.getInt("cached_asset_count"),
            rs.getInt("filtered_count"),
            rs.getInt("truncated") == 1,
            rs.getInt("validation_truncated") == 1,
            ValidationStatus.valueOf(rs.getString("validation_status") == null ? "IDLE" : rs.getString("validation_status")),
            rs.getInt("validation_progress"),
            rs.getString("validation_message"),
            rs.getInt("validation_done"),
            rs.getInt("validation_total"),
            rs.getString("validation_run_id"),
            rs.getString("validation_task_id"),
            rs.getLong("repo_generation"),
            parseFilteredGroups(rs.getString("filtered_summary")),
            rs.getLong("create_time"),
            rs.getLong("update_time")
    );

    private static final RowMapper<Asset> ASSET_MAPPER = (rs, i) -> new Asset(
            rs.getString("id"),
            rs.getString("source_id"),
            rs.getString("release_id"),
            rs.getString("release_tag"),
            rs.getString("release_name"),
            rs.getInt("prerelease") == 1,
            rs.getString("asset_id"),
            rs.getString("asset_name"),
            rs.getLong("size_bytes"),
            rs.getString("content_type"),
            rs.getString("download_url"),
            rs.getLong("published_at"),
            rs.getString("plugin_id"),
            rs.getString("plugin_version"),
            rs.getString("plugin_name"),
            rs.getString("plugin_class"),
            rs.getString("game_code"),
            rs.getString("base_package"),
            rs.getString("plugin_provider"),
            rs.getInt("has_ui") == 1,
            rs.getString("sha256"),
            rs.getString("requires_text")
    );

    private static final RowMapper<InstalledPackage> INSTALLED_MAPPER = (rs, i) -> new InstalledPackage(
            rs.getString("plugin_id"),
            rs.getString("version"),
            rs.getString("plugin_name"),
            nullableProvider(rs.getString("provider")),
            rs.getString("source_id"),
            rs.getString("source_name"),
            rs.getString("repo_url"),
            rs.getString("release_tag"),
            rs.getString("asset_id"),
            rs.getString("asset_name"),
            rs.getString("sha256"),
            rs.getString("jar_name"),
            rs.getLong("installed_at"),
            rs.getString("installed_by")
    );

    private static final RowMapper<InspectionCache> INSPECTION_MAPPER = (rs, i) -> new InspectionCache(
            rs.getString("cache_key"),
            rs.getString("source_id"),
            rs.getLong("repo_generation"),
            rs.getInt("validator_version"),
            rs.getInt("eligible") == 1,
            rs.getString("reason_code"),
            rs.getString("reason_message"),
            rs.getString("sha256"),
            rs.getString("plugin_id"),
            rs.getString("plugin_version"),
            rs.getString("plugin_name"),
            rs.getString("plugin_class"),
            rs.getString("game_code"),
            rs.getString("base_package"),
            rs.getString("plugin_provider"),
            rs.getInt("has_ui") == 1,
            rs.getString("requires_text"),
            rs.getLong("inspected_at")
    );

    public List<Source> listSources() {
        return jdbc.query("SELECT * FROM plugin_store_source ORDER BY create_time ASC, id ASC", sourceMapper);
    }

    public Optional<Source> findSource(String id) {
        return jdbc.query("SELECT * FROM plugin_store_source WHERE id = ?", sourceMapper, id).stream().findFirst();
    }

    public void insertSource(Source s) {
        jdbc.update("""
                        INSERT INTO plugin_store_source
                        (id, name, provider, repo_url, repo_owner, repo_name, token_encrypted, enabled,
                         last_success_at, last_attempt_at, last_error, cached_asset_count, filtered_count, truncated,
                         validation_truncated, validation_status, validation_progress, validation_message,
                         validation_done, validation_total, validation_run_id, validation_task_id, repo_generation,
                         filtered_summary, create_time, update_time)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """,
                s.id(), s.name(), s.provider().name(), s.repoUrl(), s.owner(), s.repoName(), s.tokenEncrypted(),
                s.enabled() ? 1 : 0, s.lastSuccessAt(), s.lastAttemptAt(), s.lastError(), s.cachedAssetCount(),
                s.filteredCount(), s.releasesTruncated() ? 1 : 0, s.validationTruncated() ? 1 : 0,
                s.validationStatus().name(), s.validationProgress(), s.validationMessage(), s.validationDone(),
                s.validationTotal(), s.validationRunId(), s.validationTaskId(), s.repoGeneration(),
                filteredJson(s.filteredGroups()), s.createdAt(), s.updatedAt());
    }

    /**
     * 编辑成功后替换源配置并立即清空不再对应当前配置的有效目录。
     */
    @Transactional
    public void updateSourceConfigAndClearCatalog(Source s, boolean clearInspectionCache) {
        jdbc.update("""
                        UPDATE plugin_store_source
                        SET name = ?, provider = ?, repo_url = ?, repo_owner = ?, repo_name = ?, token_encrypted = ?,
                            enabled = ?, last_success_at = ?, last_attempt_at = ?, last_error = ?,
                            cached_asset_count = ?, filtered_count = ?, truncated = ?, validation_truncated = ?,
                            validation_status = ?, validation_progress = ?, validation_message = ?,
                            validation_done = ?, validation_total = ?, validation_run_id = ?, validation_task_id = ?,
                            repo_generation = ?, filtered_summary = ?, update_time = ?
                        WHERE id = ?
                        """,
                s.name(), s.provider().name(), s.repoUrl(), s.owner(), s.repoName(), s.tokenEncrypted(),
                s.enabled() ? 1 : 0, s.lastSuccessAt(), s.lastAttemptAt(), s.lastError(), s.cachedAssetCount(),
                s.filteredCount(), s.releasesTruncated() ? 1 : 0, s.validationTruncated() ? 1 : 0,
                s.validationStatus().name(), s.validationProgress(), s.validationMessage(), s.validationDone(),
                s.validationTotal(), s.validationRunId(), s.validationTaskId(), s.repoGeneration(),
                filteredJson(s.filteredGroups()), s.updatedAt(), s.id());
        jdbc.update("DELETE FROM plugin_store_asset WHERE source_id = ?", s.id());
        if (clearInspectionCache) {
            jdbc.update("DELETE FROM plugin_store_inspection WHERE source_id = ?", s.id());
        }
    }

    public boolean beginValidation(String sourceId, long repoGeneration, String runId, long attemptAt) {
        return jdbc.update("""
                        UPDATE plugin_store_source
                        SET validation_status = 'VALIDATING', validation_run_id = ?, validation_task_id = NULL,
                            validation_progress = 0, validation_message = '准备校验目录', validation_done = 0,
                            validation_total = 0, last_error = NULL, last_attempt_at = ?, update_time = ?
                        WHERE id = ? AND enabled = 1 AND repo_generation = ? AND validation_status <> 'VALIDATING'
                        """, runId, attemptAt, attemptAt, sourceId, repoGeneration) > 0;
    }

    public void attachValidationTask(String sourceId, String runId, String taskId) {
        jdbc.update("UPDATE plugin_store_source SET validation_task_id = ? WHERE id = ? AND validation_run_id = ?",
                taskId, sourceId, runId);
    }

    public boolean updateValidationProgress(String sourceId, long repoGeneration, String runId, int done, int total,
                                            int progress, String message, long updatedAt) {
        return jdbc.update("""
                        UPDATE plugin_store_source
                        SET validation_done = ?, validation_total = ?, validation_progress = ?, validation_message = ?,
                            update_time = ?
                        WHERE id = ? AND repo_generation = ? AND validation_run_id = ? AND validation_status = 'VALIDATING'
                        """, done, total, progress, message, updatedAt, sourceId, repoGeneration, runId) > 0;
    }

    public Optional<InspectionCache> findInspection(String sourceId, long repoGeneration, String cacheKey) {
        return jdbc.query("""
                        SELECT * FROM plugin_store_inspection
                        WHERE cache_key = ? AND source_id = ? AND repo_generation = ?
                        """, INSPECTION_MAPPER, cacheKey, sourceId, repoGeneration).stream().findFirst();
    }

    @Transactional
    public boolean saveInspectionIfCurrent(InspectionCache c, String runId) {
        Integer count = jdbc.queryForObject("""
                        SELECT COUNT(*) FROM plugin_store_source
                        WHERE id = ? AND repo_generation = ? AND validation_run_id = ? AND validation_status = 'VALIDATING'
                        """, Integer.class, c.sourceId(), c.repoGeneration(), runId);
        if (count == null || count == 0) {
            return false;
        }
        jdbc.update("DELETE FROM plugin_store_inspection WHERE cache_key = ?", c.cacheKey());
        jdbc.update("""
                        INSERT INTO plugin_store_inspection
                        (cache_key, source_id, repo_generation, validator_version, eligible, reason_code, reason_message,
                         sha256, plugin_id, plugin_version, plugin_name, plugin_class, game_code, base_package,
                         plugin_provider, has_ui, requires_text, inspected_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """,
                c.cacheKey(), c.sourceId(), c.repoGeneration(), c.validatorVersion(), c.eligible() ? 1 : 0,
                c.reasonCode(), c.reasonMessage(), c.sha256(), c.pluginId(), c.pluginVersion(), c.pluginName(),
                c.pluginClass(), c.gameCode(), c.basePackage(), c.pluginProvider(), c.hasUi() ? 1 : 0,
                c.requires(), c.inspectedAt());
        return true;
    }

    /**
     * 完整校验成功后，在一个事务内条件化提交目录与统计，并裁剪当前范围外的旧缓存。
     */
    @Transactional
    public boolean completeValidation(String sourceId, long repoGeneration, String runId, List<Asset> validAssets,
                                      int filteredCount, List<FilteredGroup> filteredGroups,
                                      boolean validationTruncated, boolean releasesTruncated, int totalCandidates,
                                      Set<String> currentCandidateKeys, long successAt, int validatorVersion) {
        int updated = jdbc.update("""
                        UPDATE plugin_store_source
                        SET last_success_at = ?, last_attempt_at = ?, last_error = NULL, cached_asset_count = ?,
                            filtered_count = ?, truncated = ?, validation_truncated = ?, validation_status = 'READY',
                            validation_progress = 100, validation_message = ?, validation_done = ?, validation_total = ?,
                            validation_run_id = NULL, validation_task_id = NULL, filtered_summary = ?, update_time = ?
                        WHERE id = ? AND repo_generation = ? AND validation_run_id = ?
                          AND validation_status = 'VALIDATING' AND enabled = 1
                        """,
                successAt, successAt, validAssets.size(), filteredCount, releasesTruncated ? 1 : 0,
                validationTruncated ? 1 : 0, "目录校验完成", totalCandidates, totalCandidates,
                filteredJson(filteredGroups), successAt, sourceId, repoGeneration, runId);
        if (updated == 0) {
            return false;
        }
        jdbc.update("DELETE FROM plugin_store_asset WHERE source_id = ?", sourceId);
        insertAssets(validAssets);
        List<String> existingKeys = jdbc.queryForList("""
                        SELECT cache_key FROM plugin_store_inspection WHERE source_id = ? AND repo_generation = ?
                        """, String.class, sourceId, repoGeneration);
        for (String key : existingKeys) {
            if (!currentCandidateKeys.contains(key)) {
                jdbc.update("DELETE FROM plugin_store_inspection WHERE cache_key = ? AND source_id = ? AND repo_generation = ?",
                        key, sourceId, repoGeneration);
            }
        }
        // validatorVersion 目前由 cacheKey 归属；显式过滤未来升级遗留的旧规则结论
        jdbc.update("DELETE FROM plugin_store_inspection WHERE source_id = ? AND repo_generation = ? AND validator_version <> ?",
                sourceId, repoGeneration, validatorVersion);
        return true;
    }

    public boolean finishValidationUnsuccessful(String sourceId, long repoGeneration, String runId,
                                                ValidationStatus status, String error, String message, long at) {
        return jdbc.update("""
                        UPDATE plugin_store_source
                        SET validation_status = ?, last_error = ?, last_attempt_at = ?, validation_message = ?,
                            validation_run_id = NULL, validation_task_id = NULL, update_time = ?
                        WHERE id = ? AND repo_generation = ? AND validation_run_id = ?
                          AND validation_status = 'VALIDATING'
                        """, status.name(), error, at, message, at, sourceId, repoGeneration, runId) > 0;
    }

    public boolean cancelValidationForSource(String sourceId, ValidationStatus status, String message,
                                             String error, long at) {
        return jdbc.update("""
                        UPDATE plugin_store_source
                        SET validation_status = ?, last_error = ?, validation_message = ?, validation_run_id = NULL,
                            validation_task_id = NULL, update_time = ?
                        WHERE id = ? AND validation_status = 'VALIDATING'
                        """, status.name(), error, message, at, sourceId) > 0;
    }

    public int resetInterruptedValidations(long at, String message) {
        return jdbc.update("""
                        UPDATE plugin_store_source
                        SET validation_status = 'FAILED', last_error = ?, validation_message = ?,
                            validation_run_id = NULL, validation_task_id = NULL, update_time = ?
                        WHERE validation_status = 'VALIDATING'
                        """, message, message, at);
    }

    public void setSourceEnabled(String id, boolean enabled, long updatedAt) {
        jdbc.update("UPDATE plugin_store_source SET enabled = ?, update_time = ? WHERE id = ?",
                enabled ? 1 : 0, updatedAt, id);
    }

    /**
     * 重新启用源不自动校验；若上次仅因禁用而取消校验，则恢复为上次有效目录状态。
     */
    public void enableSource(String id, boolean hasPreviousValidCatalog, long updatedAt) {
        String resumedStatus = hasPreviousValidCatalog ? "READY" : "IDLE";
        String resumedMessage = hasPreviousValidCatalog ? "已重新启用，当前显示上次有效目录" : "已启用，等待手动刷新";
        jdbc.update("""
                        UPDATE plugin_store_source
                        SET enabled = 1,
                            validation_status = CASE WHEN validation_status = 'CANCELLED' THEN ? ELSE validation_status END,
                            validation_message = CASE WHEN validation_status = 'CANCELLED' THEN ? ELSE validation_message END,
                            last_error = CASE WHEN validation_status = 'CANCELLED' THEN NULL ELSE last_error END,
                            update_time = ?
                        WHERE id = ?
                        """, resumedStatus, resumedMessage, updatedAt, id);
    }

    @Transactional
    public void deleteSource(String id) {
        jdbc.update("DELETE FROM plugin_store_asset WHERE source_id = ?", id);
        jdbc.update("DELETE FROM plugin_store_inspection WHERE source_id = ?", id);
        jdbc.update("DELETE FROM plugin_store_source WHERE id = ?", id);
    }

    public List<Asset> listAssets(String sourceId) {
        return jdbc.query("""
                SELECT * FROM plugin_store_asset WHERE source_id = ?
                ORDER BY published_at DESC, asset_name ASC, id ASC
                """, ASSET_MAPPER, sourceId);
    }

    public Optional<Asset> findAsset(String id) {
        return jdbc.query("SELECT * FROM plugin_store_asset WHERE id = ?", ASSET_MAPPER, id).stream().findFirst();
    }

    public List<InstalledPackage> listInstalled() {
        return jdbc.query("SELECT * FROM plugin_store_installed ORDER BY installed_at DESC, plugin_id ASC", INSTALLED_MAPPER);
    }

    public Optional<InstalledPackage> findInstalled(String pluginId) {
        return jdbc.query("SELECT * FROM plugin_store_installed WHERE plugin_id = ?", INSTALLED_MAPPER, pluginId)
                .stream().findFirst();
    }

    public boolean installedExists(String pluginId) {
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM plugin_store_installed WHERE plugin_id = ?",
                Integer.class, pluginId);
        return count != null && count > 0;
    }

    public void upsertInstalled(InstalledPackage pkg) {
        int updated = jdbc.update("""
                        UPDATE plugin_store_installed
                        SET version = ?, plugin_name = ?, provider = ?, source_id = ?, source_name = ?, repo_url = ?,
                            release_tag = ?, asset_id = ?, asset_name = ?, sha256 = ?, jar_name = ?,
                            installed_at = ?, installed_by = ?
                        WHERE plugin_id = ?
                        """,
                pkg.version(), pkg.pluginName(), pkg.provider() == null ? null : pkg.provider().name(),
                pkg.sourceId(), pkg.sourceName(), pkg.repoUrl(), pkg.releaseTag(), pkg.assetId(), pkg.assetName(),
                pkg.sha256(), pkg.jarName(), pkg.installedAt(), pkg.installedBy(), pkg.pluginId());
        if (updated == 0) {
            jdbc.update("""
                            INSERT INTO plugin_store_installed
                            (plugin_id, version, plugin_name, provider, source_id, source_name, repo_url,
                             release_tag, asset_id, asset_name, sha256, jar_name, installed_at, installed_by)
                            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                            """,
                    pkg.pluginId(), pkg.version(), pkg.pluginName(),
                    pkg.provider() == null ? null : pkg.provider().name(), pkg.sourceId(), pkg.sourceName(),
                    pkg.repoUrl(), pkg.releaseTag(), pkg.assetId(), pkg.assetName(), pkg.sha256(), pkg.jarName(),
                    pkg.installedAt(), pkg.installedBy());
        }
    }

    public void deleteInstalled(String pluginId) {
        jdbc.update("DELETE FROM plugin_store_installed WHERE plugin_id = ?", pluginId);
    }

    private void insertAssets(List<Asset> assets) {
        if (assets.isEmpty()) {
            return;
        }
        jdbc.batchUpdate("""
                        INSERT INTO plugin_store_asset
                        (id, source_id, release_id, release_tag, release_name, prerelease, asset_id, asset_name,
                         size_bytes, content_type, download_url, published_at, plugin_id, plugin_version, plugin_name,
                         plugin_class, game_code, base_package, plugin_provider, has_ui, sha256, requires_text)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """,
                assets, assets.size(), (ps, a) -> {
                    ps.setString(1, a.id());
                    ps.setString(2, a.sourceId());
                    ps.setString(3, a.releaseId());
                    ps.setString(4, a.releaseTag());
                    ps.setString(5, a.releaseName());
                    ps.setInt(6, a.prerelease() ? 1 : 0);
                    ps.setString(7, a.assetId());
                    ps.setString(8, a.assetName());
                    ps.setLong(9, a.sizeBytes());
                    ps.setString(10, a.contentType());
                    ps.setString(11, a.downloadUrl());
                    ps.setLong(12, a.publishedAt());
                    ps.setString(13, a.pluginId());
                    ps.setString(14, a.pluginVersion());
                    ps.setString(15, a.pluginName());
                    ps.setString(16, a.pluginClass());
                    ps.setString(17, a.gameCode());
                    ps.setString(18, a.basePackage());
                    ps.setString(19, a.pluginProvider());
                    ps.setInt(20, a.hasUi() ? 1 : 0);
                    ps.setString(21, a.sha256());
                    ps.setString(22, a.requires());
                });
    }

    private String filteredJson(List<FilteredGroup> groups) {
        try {
            return objectMapper.writeValueAsString(groups == null ? List.of() : groups);
        } catch (Exception e) {
            throw new IllegalStateException("无法序列化过滤统计", e);
        }
    }

    private List<FilteredGroup> parseFilteredGroups(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<List<FilteredGroup>>() { });
        } catch (Exception e) {
            return List.of();
        }
    }

    private static Long nullableLong(ResultSet rs, String column) throws SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : value;
    }

    private static Provider nullableProvider(String value) {
        return value == null || value.isBlank() ? null : Provider.valueOf(value);
    }
}
