package com.gameplatform.plugin.store.service;

import com.gameplatform.plugin.store.PluginStoreException;
import com.gameplatform.plugin.store.model.PluginStoreModels.Asset;
import com.gameplatform.plugin.store.model.PluginStoreModels.PluginRepositoryUrl;
import com.gameplatform.plugin.store.model.PluginStoreModels.RemoteAsset;
import com.gameplatform.plugin.store.model.PluginStoreModels.RemoteCatalog;
import com.gameplatform.plugin.store.model.PluginStoreModels.RemoteRelease;
import com.gameplatform.plugin.store.model.PluginStoreModels.Source;
import com.gameplatform.plugin.store.repository.PluginStoreRepository;
import com.gameplatform.util.AesUtil;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 商店源生命周期与目录快照。所有上游请求都在写库前完成，失败不破坏旧配置/旧快照。
 */
@Service
@RequiredArgsConstructor
public class PluginStoreSourceService {

    private final PluginStoreRepository repository;
    private final PluginStoreRemoteClient remoteClient;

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

    public synchronized Source createSource(String name, String repoUrl, String token) {
        PluginRepositoryUrl parsed = PluginRepositoryUrlParser.parse(repoUrl);
        String normalizedName = normalizeName(name, parsed.slug());
        String plainToken = normalizeToken(token);
        RemoteCatalog catalog = remoteClient.fetchCatalog(parsed.provider(), parsed.owner(), parsed.repo(), plainToken);
        long now = System.currentTimeMillis();
        String id = UUID.randomUUID().toString();
        List<Asset> assets = toAssets(id, catalog);
        Source source = new Source(id, normalizedName, parsed.provider(), parsed.canonicalUrl(), parsed.owner(),
                parsed.repo(), encryptToken(plainToken), true, now, now, null, assets.size(),
                catalog.truncated(), now, now);
        repository.createSourceWithCatalog(source, assets);
        return source;
    }

    public synchronized Source updateSource(String id, String name, String repoUrl, String token, boolean clearToken) {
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
        RemoteCatalog catalog = remoteClient.fetchCatalog(parsed.provider(), parsed.owner(), parsed.repo(), plainToken);
        long now = System.currentTimeMillis();
        List<Asset> assets = toAssets(id, catalog);
        Source updated = new Source(old.id(), normalizedName, parsed.provider(), parsed.canonicalUrl(), parsed.owner(),
                parsed.repo(), encryptedToken, old.enabled(), now, now, null, assets.size(),
                catalog.truncated(), old.createdAt(), now);
        repository.updateSourceWithCatalog(updated, assets);
        return updated;
    }

    public synchronized Source refreshSource(String id) {
        Source old = requireSource(id);
        if (!old.enabled()) {
            throw new PluginStoreException("插件源已禁用，启用后再刷新");
        }
        long attemptAt = System.currentTimeMillis();
        try {
            RemoteCatalog catalog = remoteClient.fetchCatalog(old.provider(), old.owner(), old.repoName(),
                    decryptToken(old.tokenEncrypted()));
            List<Asset> assets = toAssets(id, catalog);
            long successAt = System.currentTimeMillis();
            repository.replaceCatalog(id, successAt, successAt, assets.size(), catalog.truncated(), assets);
            return requireSource(id);
        } catch (PluginStoreException e) {
            repository.recordRefreshFailure(id, attemptAt, e.getMessage());
            throw e;
        } catch (RuntimeException e) {
            String message = "刷新插件源失败，请稍后重试";
            repository.recordRefreshFailure(id, attemptAt, message);
            throw new PluginStoreException(message);
        }
    }

    public void setEnabled(String id, boolean enabled) {
        requireSource(id);
        repository.setSourceEnabled(id, enabled, System.currentTimeMillis());
    }

    public synchronized void deleteSource(String id) {
        requireSource(id);
        repository.deleteSource(id);
    }

    private static List<Asset> toAssets(String sourceId, RemoteCatalog catalog) {
        List<Asset> result = new ArrayList<>();
        for (RemoteRelease release : catalog.releases()) {
            for (RemoteAsset asset : release.assets()) {
                String identity = release.releaseId() + "|"
                        + (asset.assetId() == null || asset.assetId().isBlank()
                        ? asset.name() + "|" + asset.downloadUrl() : asset.assetId());
                String assetRowId = UUID.nameUUIDFromBytes((sourceId + "|" + identity).getBytes(StandardCharsets.UTF_8))
                        .toString();
                result.add(new Asset(assetRowId, sourceId, release.releaseId(), release.tag(), release.name(),
                        release.prerelease(), asset.assetId(), asset.name(), asset.size(), asset.contentType(),
                        asset.downloadUrl(), release.publishedAt()));
            }
        }
        return result;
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
