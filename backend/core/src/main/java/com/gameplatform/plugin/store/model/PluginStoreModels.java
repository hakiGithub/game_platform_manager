package com.gameplatform.plugin.store.model;

import java.nio.file.Path;
import java.util.List;

/**
 * 平台插件商店内部模型。对外 VO 按需组装，不直接泄露令牌、校验缓存或暂存路径。
 */
public final class PluginStoreModels {

    private PluginStoreModels() {
    }

    public enum Provider {
        GITHUB, GITEE
    }

    public enum ValidationStatus {
        IDLE, VALIDATING, READY, FAILED, CANCELLED
    }

    public record FilteredGroup(String reasonCode, String reasonMessage, int count, List<String> assetNames) {
    }

    public record Source(
            String id,
            String name,
            Provider provider,
            String repoUrl,
            String owner,
            String repoName,
            String tokenEncrypted,
            boolean enabled,
            Long lastSuccessAt,
            Long lastAttemptAt,
            String lastError,
            int cachedAssetCount,
            int filteredCount,
            boolean releasesTruncated,
            boolean validationTruncated,
            ValidationStatus validationStatus,
            int validationProgress,
            String validationMessage,
            int validationDone,
            int validationTotal,
            String validationRunId,
            String validationTaskId,
            long repoGeneration,
            List<FilteredGroup> filteredGroups,
            long createdAt,
            long updatedAt
    ) {
    }

    public record Asset(
            String id,
            String sourceId,
            String releaseId,
            String releaseTag,
            String releaseName,
            boolean prerelease,
            String assetId,
            String assetName,
            long sizeBytes,
            String contentType,
            String downloadUrl,
            long publishedAt,
            String pluginId,
            String pluginVersion,
            String pluginName,
            String pluginClass,
            String gameCode,
            String basePackage,
            String pluginProvider,
            boolean hasUi,
            String sha256,
            String requires
    ) {
    }

    public record InstalledPackage(
            String pluginId,
            String version,
            String pluginName,
            Provider provider,
            String sourceId,
            String sourceName,
            String repoUrl,
            String releaseTag,
            String assetId,
            String assetName,
            String sha256,
            String jarName,
            long installedAt,
            String installedBy
    ) {
    }

    public record DependencySpec(String pluginId, String versionSupport, boolean optional) {
    }

    public record CandidateJar(
            String pluginId,
            String version,
            String pluginClass,
            String pluginName,
            String provider,
            String gameCode,
            String basePackage,
            boolean hasUi,
            String requires,
            List<DependencySpec> dependencies,
            String sha256,
            long size,
            Path file
    ) {
    }

    public record RemoteAsset(
            String assetId,
            String name,
            long size,
            String contentType,
            String downloadUrl,
            long updatedAt
    ) {
    }

    public record RemoteRelease(
            String releaseId,
            String tag,
            String name,
            boolean prerelease,
            long publishedAt,
            List<RemoteAsset> assets
    ) {
    }

    public record RemoteCatalog(List<RemoteRelease> releases, boolean truncated) {
    }

    public record InspectionCache(
            String cacheKey,
            String sourceId,
            long repoGeneration,
            int validatorVersion,
            boolean eligible,
            String reasonCode,
            String reasonMessage,
            String sha256,
            String pluginId,
            String pluginVersion,
            String pluginName,
            String pluginClass,
            String gameCode,
            String basePackage,
            String pluginProvider,
            boolean hasUi,
            String requires,
            long inspectedAt
    ) {
    }

    public record ExistingSnapshot(
            String pluginId,
            String version,
            String pluginName,
            String sourceKind,
            String sourceName,
            String repoUrl,
            String releaseTag,
            String jarName
    ) {
    }

    public record InstallPlan(
            String action,
            Asset asset,
            ExistingSnapshot existing,
            String fingerprint
    ) {
    }

    public record InstalledView(
            InstalledPackage pkg,
            String runtimeState,
            boolean runtimeLoaded,
            boolean jarExists
    ) {
    }

    public record PluginRepositoryUrl(Provider provider, String owner, String repo, String canonicalUrl) {
        public String slug() {
            return owner + "/" + repo;
        }
    }

    /**
     * 安装/卸载文件事务日志；路径写绝对路径仅存服务端私有目录，不返回给前端。
     */
    public record FileJournal(
            String kind,
            String operationId,
            String pluginId,
            String target,
            String oldJarPath,
            String backup,
            String oldSha,
            String newSha,
            boolean oldExisted,
            String oldJarName,
            long createdAt
    ) {
    }
}
