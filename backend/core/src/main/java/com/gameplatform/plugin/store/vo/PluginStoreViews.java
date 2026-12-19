package com.gameplatform.plugin.store.vo;

import com.gameplatform.plugin.store.model.PluginStoreModels.Asset;
import com.gameplatform.plugin.store.model.PluginStoreModels.CandidateJar;
import com.gameplatform.plugin.store.model.PluginStoreModels.ExistingSnapshot;
import com.gameplatform.plugin.store.model.PluginStoreModels.InstalledPackage;
import com.gameplatform.plugin.store.model.PluginStoreModels.InstalledView;
import com.gameplatform.plugin.store.model.PluginStoreModels.Source;
import com.gameplatform.plugin.store.model.PluginStoreOperation;
import com.gameplatform.plugin.store.service.PluginStoreSourceService;

import java.util.List;

/**
 * 对外只暴露浏览器需要的字段：令牌永不返回，目录不暴露下载 URL，操作不暴露暂存绝对路径。
 */
public final class PluginStoreViews {

    private PluginStoreViews() {
    }

    public record SourceView(
            String id,
            String name,
            String provider,
            String repoUrl,
            String owner,
            String repo,
            boolean enabled,
            boolean hasToken,
            Long lastSuccessAt,
            Long lastAttemptAt,
            String lastError,
            int cachedAssetCount,
            boolean truncated,
            long createdAt,
            long updatedAt
    ) {
        public static SourceView of(Source s) {
            return new SourceView(s.id(), s.name(), s.provider().name(), s.repoUrl(), s.owner(), s.repoName(),
                    s.enabled(), PluginStoreSourceService.hasToken(s), s.lastSuccessAt(), s.lastAttemptAt(),
                    s.lastError(), s.cachedAssetCount(), s.truncated(), s.createdAt(), s.updatedAt());
        }
    }

    public record AssetView(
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
            long publishedAt,
            boolean exactInstalled
    ) {
        public static AssetView of(Asset a, boolean exactInstalled) {
            return new AssetView(a.id(), a.sourceId(), a.releaseId(), a.releaseTag(), a.releaseName(),
                    a.prerelease(), a.assetId(), a.assetName(), a.sizeBytes(), a.contentType(),
                    a.publishedAt(), exactInstalled);
        }
    }

    public record AssetListResponse(SourceView source, List<AssetView> assets) {
    }

    public record InstalledPackageView(
            String pluginId,
            String version,
            String pluginName,
            String provider,
            String sourceId,
            String sourceName,
            String repoUrl,
            String releaseTag,
            String assetId,
            String assetName,
            String sha256,
            String jarName,
            long installedAt,
            String installedBy,
            String runtimeState,
            boolean runtimeLoaded,
            boolean jarExists
    ) {
        public static InstalledPackageView of(InstalledView v) {
            InstalledPackage p = v.pkg();
            return new InstalledPackageView(p.pluginId(), p.version(), p.pluginName(),
                    p.provider() == null ? null : p.provider().name(), p.sourceId(), p.sourceName(),
                    p.repoUrl(), p.releaseTag(), p.assetId(), p.assetName(), p.sha256(), p.jarName(),
                    p.installedAt(), p.installedBy(), v.runtimeState(), v.runtimeLoaded(), v.jarExists());
        }
    }

    public record CandidateView(
            String pluginId,
            String version,
            String pluginName,
            String provider,
            String sha256,
            long size
    ) {
        public static CandidateView of(CandidateJar c) {
            return c == null ? null : new CandidateView(c.pluginId(), c.version(), c.pluginName(),
                    c.provider(), c.sha256(), c.size());
        }
    }

    public record OperationView(
            String id,
            String taskId,
            String action,
            String status,
            String assetId,
            String targetPluginId,
            int progress,
            String message,
            String error,
            CandidateView candidate,
            ExistingSnapshot existing,
            long createdAt,
            long updatedAt
    ) {
        public static OperationView of(PluginStoreOperation op) {
            return new OperationView(op.getId(), op.getTaskId(), op.getAction().name(), op.getStatus().name(),
                    op.getAssetId(), op.getTargetPluginId(), op.getProgress(), op.getMessage(), op.getError(),
                    CandidateView.of(op.getCandidate()), op.getExisting(), op.getCreatedAt(), op.getUpdatedAt());
        }
    }
}
