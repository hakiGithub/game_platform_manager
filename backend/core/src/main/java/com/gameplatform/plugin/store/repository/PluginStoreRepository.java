package com.gameplatform.plugin.store.repository;

import com.gameplatform.plugin.store.model.PluginStoreModels.Asset;
import com.gameplatform.plugin.store.model.PluginStoreModels.InstalledPackage;
import com.gameplatform.plugin.store.model.PluginStoreModels.Provider;
import com.gameplatform.plugin.store.model.PluginStoreModels.Source;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;

/**
 * 平台插件商店三张核心表的唯一 JDBC 访问点（ADR-0038）。
 */
@Repository
@RequiredArgsConstructor
public class PluginStoreRepository {

    private final JdbcTemplate jdbc;

    private static final RowMapper<Source> SOURCE_MAPPER = (rs, i) -> new Source(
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
            rs.getInt("truncated") == 1,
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
            rs.getLong("published_at")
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

    public List<Source> listSources() {
        return jdbc.query("SELECT * FROM plugin_store_source ORDER BY create_time ASC, id ASC", SOURCE_MAPPER);
    }

    public Optional<Source> findSource(String id) {
        return jdbc.query("SELECT * FROM plugin_store_source WHERE id = ?", SOURCE_MAPPER, id).stream().findFirst();
    }

    @Transactional
    public void createSourceWithCatalog(Source source, List<Asset> assets) {
        jdbc.update("""
                        INSERT INTO plugin_store_source
                        (id, name, provider, repo_url, repo_owner, repo_name, token_encrypted, enabled,
                         last_success_at, last_attempt_at, last_error, cached_asset_count, truncated,
                         create_time, update_time)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """,
                source.id(), source.name(), source.provider().name(), source.repoUrl(), source.owner(), source.repoName(),
                source.tokenEncrypted(), source.enabled() ? 1 : 0, source.lastSuccessAt(), source.lastAttemptAt(),
                source.lastError(), source.cachedAssetCount(), source.truncated() ? 1 : 0, source.createdAt(), source.updatedAt());
        insertAssets(assets);
    }

    /**
     * 编辑成功后原子替换配置和目录快照；任何失败由事务回滚，旧快照不变。
     */
    @Transactional
    public void updateSourceWithCatalog(Source source, List<Asset> assets) {
        jdbc.update("""
                        UPDATE plugin_store_source
                        SET name = ?, provider = ?, repo_url = ?, repo_owner = ?, repo_name = ?,
                            token_encrypted = ?, enabled = ?, last_success_at = ?, last_attempt_at = ?,
                            last_error = ?, cached_asset_count = ?, truncated = ?, update_time = ?
                        WHERE id = ?
                        """,
                source.name(), source.provider().name(), source.repoUrl(), source.owner(), source.repoName(),
                source.tokenEncrypted(), source.enabled() ? 1 : 0, source.lastSuccessAt(), source.lastAttemptAt(),
                source.lastError(), source.cachedAssetCount(), source.truncated() ? 1 : 0, source.updatedAt(), source.id());
        jdbc.update("DELETE FROM plugin_store_asset WHERE source_id = ?", source.id());
        insertAssets(assets);
    }

    /**
     * 刷新成功：只替换目录快照和刷新元数据，不动源名称/令牌/启用状态。
     */
    @Transactional
    public void replaceCatalog(String sourceId, Long successAt, Long attemptAt, int assetCount,
                               boolean truncated, List<Asset> assets) {
        jdbc.update("""
                        UPDATE plugin_store_source
                        SET last_success_at = ?, last_attempt_at = ?, last_error = NULL,
                            cached_asset_count = ?, truncated = ?, update_time = ?
                        WHERE id = ?
                        """, successAt, attemptAt, assetCount, truncated ? 1 : 0, attemptAt, sourceId);
        jdbc.update("DELETE FROM plugin_store_asset WHERE source_id = ?", sourceId);
        insertAssets(assets);
    }

    public void recordRefreshFailure(String sourceId, long attemptAt, String error) {
        jdbc.update("UPDATE plugin_store_source SET last_attempt_at = ?, last_error = ?, update_time = ? WHERE id = ?",
                attemptAt, error, attemptAt, sourceId);
    }

    public void setSourceEnabled(String id, boolean enabled, long updatedAt) {
        jdbc.update("UPDATE plugin_store_source SET enabled = ?, update_time = ? WHERE id = ?",
                enabled ? 1 : 0, updatedAt, id);
    }

    public void deleteSource(String id) {
        jdbc.update("DELETE FROM plugin_store_asset WHERE source_id = ?", id);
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
                         size_bytes, content_type, download_url, published_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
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
                });
    }

    private static Long nullableLong(ResultSet rs, String column) throws SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : value;
    }

    private static Provider nullableProvider(String value) {
        return value == null || value.isBlank() ? null : Provider.valueOf(value);
    }
}
