package com.gameplatform.plugin.store.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gameplatform.plugin.store.PluginStoreException;
import com.gameplatform.plugin.store.config.PluginStoreProperties;
import com.gameplatform.plugin.store.model.PluginStoreModels.Asset;
import com.gameplatform.plugin.store.model.PluginStoreModels.Provider;
import com.gameplatform.plugin.store.model.PluginStoreModels.RemoteAsset;
import com.gameplatform.plugin.store.model.PluginStoreModels.RemoteCatalog;
import com.gameplatform.plugin.store.model.PluginStoreModels.RemoteRelease;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ProxySelector;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.function.LongConsumer;

/**
 * GitHub/Gitee Release 元数据与受控资产下载的唯一出站实现（ADR-0038）。
 *
 * <p>令牌只注入对应平台请求；错误文本不包含 URI/查询串。仅允许 HTTPS 平台 API 与平台资产主机，
 * 重定向手工跟随且不把 API 令牌带到跨主机下载地址。</p>
 */
@Slf4j
@Component
public class PluginStoreRemoteClient {

    private static final String USER_AGENT = "GamePlatformManager-PluginStore/1.0";
    private static final int MAX_REDIRECTS = 5;

    private final ObjectMapper objectMapper;
    private final PluginStoreProperties properties;
    private final HttpClient httpClient;

    public PluginStoreRemoteClient(ObjectMapper objectMapper, PluginStoreProperties properties) {
        this.objectMapper = objectMapper;
        this.properties = properties;
        HttpClient.Builder builder = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .followRedirects(HttpClient.Redirect.NEVER)
                .version(HttpClient.Version.HTTP_1_1);
        ProxySelector proxy = ProxySelector.getDefault();
        if (proxy != null) {
            builder.proxy(proxy);
        }
        this.httpClient = builder.build();
    }

    public RemoteCatalog fetchCatalog(Provider provider, String owner, String repo, String token) {
        URI uri = releasesUri(provider, owner, repo, token);
        HttpResponse<String> response = sendApiWithRetry(provider, uri, token);
        int status = response.statusCode();
        if (status != 200) {
            throw new PluginStoreException(mapHttpStatus(provider, status));
        }
        try {
            JsonNode root = objectMapper.readTree(response.body());
            if (root == null || !root.isArray()) {
                throw new PluginStoreException(providerName(provider) + " 返回了无法识别的 Release 列表");
            }
            return parseCatalog(provider, root, properties.getMaxReleasesPerSource());
        } catch (PluginStoreException e) {
            throw e;
        } catch (Exception e) {
            throw new PluginStoreException(providerName(provider) + " 返回了无法解析的 Release 数据");
        }
    }

    /**
     * 解析 Release 数组。包级可见供单测直接喂 fixture；不访问网络。
     */
    static RemoteCatalog parseCatalog(Provider provider, JsonNode root, int maxReleases) {
        List<RemoteRelease> releases = new ArrayList<>();
        int publishedSeen = 0;
        boolean truncated = false;
        for (JsonNode node : root) {
            if (node.path("draft").asBoolean(false)) {
                continue;
            }
            publishedSeen++;
            if (releases.size() >= maxReleases) {
                truncated = true;
                continue;
            }
            String releaseId = node.path("id").asText("");
            String tag = node.path("tag_name").asText("");
            String name = node.path("name").asText("");
            if (name.isBlank()) {
                name = tag;
            }
            boolean prerelease = node.path("prerelease").asBoolean(false);
            long publishedAt = parseTime(node.path("published_at").asText(""))
                    .orElseGet(() -> parseTime(node.path("created_at").asText("")).orElse(0L));
            List<RemoteAsset> assets = new ArrayList<>();
            JsonNode assetsNode = node.path("assets");
            if (assetsNode.isArray()) {
                for (JsonNode assetNode : assetsNode) {
                    String assetName = assetNode.path("name").asText("");
                    if (!isJarAsset(assetName)) {
                        continue;
                    }
                    String assetId = assetNode.path("id").asText("");
                    String url = selectDownloadUrl(provider, assetNode);
                    if (url.isBlank()) {
                        continue;
                    }
                    long size = assetNode.hasNonNull("size") ? assetNode.path("size").asLong(-1L) : -1L;
                    String contentType = assetNode.path("content_type").asText("");
                    if (contentType.isBlank()) {
                        contentType = "application/java-archive";
                    }
                    long updatedAt = parseTime(assetNode.path("updated_at").asText("")).orElse(0L);
                    assets.add(new RemoteAsset(assetId, assetName, size, contentType, url, updatedAt));
                }
            }
            if (!assets.isEmpty()) {
                releases.add(new RemoteRelease(releaseId, tag, name, prerelease, publishedAt, assets));
            }
        }
        if (root.size() >= Math.max(1, maxReleases) && publishedSeen >= Math.max(1, maxReleases)) {
            truncated = true;
        }
        releases.sort(Comparator.comparingLong(RemoteRelease::publishedAt).reversed()
                .thenComparing(RemoteRelease::tag, Comparator.nullsLast(String::compareTo)));
        return new RemoteCatalog(releases, truncated);
    }

    public static boolean isJarAsset(String name) {
        if (name == null) {
            return false;
        }
        String lower = name.toLowerCase(Locale.ROOT);
        if (!lower.endsWith(".jar")) {
            return false;
        }
        return !lower.endsWith("-sources.jar")
                && !lower.endsWith("-javadoc.jar")
                && !lower.endsWith("-tests.jar")
                && !lower.endsWith("-test-sources.jar");
    }

    private static String selectDownloadUrl(Provider provider, JsonNode assetNode) {
        if (provider == Provider.GITHUB) {
            String apiUrl = assetNode.path("url").asText("");
            if (!apiUrl.isBlank()) {
                return apiUrl;
            }
        }
        return assetNode.path("browser_download_url").asText("");
    }

    /**
     * 流式下载到指定文件，返回写入字节数。最多按配置重试临时网络错误/5xx/429/408。
     */
    public long download(Provider provider, Asset asset, String token, Path destination,
                         LongConsumer onBytes, BooleanSupplier cancelled) {
        return download(provider, asset.downloadUrl(), token, destination, onBytes, cancelled);
    }

    /**
     * 同一下载实现；目录校验只有远端资产 URL，不需要伪造完整 Asset。
     */
    public long download(Provider provider, String downloadUrl, String token, Path destination,
                         LongConsumer onBytes, BooleanSupplier cancelled) {
        ensureDirectory(destination.getParent());
        int maxAttempts = Math.max(1, properties.getRetryAttempts());
        RuntimeException last = null;
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            if (cancelled.getAsBoolean()) {
                throw new PluginStoreException("操作已取消");
            }
            try {
                Files.deleteIfExists(destination);
                return streamOnce(provider, URI.create(downloadUrl), token, destination, onBytes, cancelled);
            } catch (RetryableTransferException e) {
                last = e.asUserException();
                try {
                    Files.deleteIfExists(destination);
                } catch (IOException ignored) {
                    // 重试前清理失败不覆盖主错误
                }
                if (attempt < maxAttempts) {
                    sleepBackoff(attempt);
                    continue;
                }
            } catch (PluginStoreException e) {
                cleanup(destination);
                throw e;
            } catch (IOException e) {
                cleanup(destination);
                last = new PluginStoreException("下载资产时网络或磁盘异常，请检查服务端网络与磁盘空间");
                if (attempt < maxAttempts) {
                    sleepBackoff(attempt);
                    continue;
                }
            }
        }
        cleanup(destination);
        throw last != null ? last : new PluginStoreException("资产下载失败");
    }

    private long streamOnce(Provider provider, URI initial, String token, Path destination,
                            LongConsumer onBytes, BooleanSupplier cancelled) throws IOException {
        URI current = initial;
        for (int redirect = 0; redirect <= MAX_REDIRECTS; redirect++) {
            validateDownloadUri(provider, current);
            URI requestUri = current;
            if (provider == Provider.GITEE && token != null && !token.isBlank()
                    && "gitee.com".equalsIgnoreCase(current.getHost())) {
                requestUri = withAccessToken(current, token);
            }
            HttpRequest.Builder builder = HttpRequest.newBuilder(requestUri)
                    .timeout(Duration.ofSeconds(Math.max(1, properties.getDownloadTimeoutSeconds())))
                    .header("User-Agent", USER_AGENT)
                    .header("Accept", "application/octet-stream")
                    .GET();
            if (provider == Provider.GITHUB && token != null && !token.isBlank()
                    && "api.github.com".equalsIgnoreCase(current.getHost())) {
                builder.header("Authorization", "Bearer " + token);
            }
            HttpResponse<InputStream> response;
            try {
                response = httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofInputStream());
            } catch (HttpTimeoutException e) {
                throw new RetryableTransferException("下载资产超时，请稍后重试", e);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new PluginStoreException("下载被中断");
            }
            int status = response.statusCode();
            if (isRedirect(status)) {
                closeQuietly(response.body());
                String location = response.headers().firstValue("Location").orElse("");
                if (location.isBlank()) {
                    throw new PluginStoreException("资产下载重定向缺少目标地址");
                }
                current = current.resolve(location);
                continue;
            }
            if (status != 200) {
                closeQuietly(response.body());
                if (isTransientStatus(status)) {
                    throw new RetryableTransferException(mapHttpStatus(provider, status), null);
                }
                throw new PluginStoreException(mapHttpStatus(provider, status));
            }
            try (InputStream in = response.body()) {
                long contentLength = response.headers().firstValueAsLong("Content-Length").orElse(-1L);
                if (contentLength > properties.getMaxArtifactSize()) {
                    throw new PluginStoreException("JAR 资产大小 " + formatSize(contentLength)
                            + " 超过上限 " + formatSize(properties.getMaxArtifactSize()) + "，拒绝下载");
                }
                long total = 0;
                byte[] buffer = new byte[16 * 1024];
                try (OutputStream out = Files.newOutputStream(destination)) {
                    int read;
                    while ((read = in.read(buffer)) != -1) {
                        if (cancelled.getAsBoolean()) {
                            throw new PluginStoreException("操作已取消");
                        }
                        total += read;
                        if (total > properties.getMaxArtifactSize()) {
                            throw new PluginStoreException("JAR 资产超过大小上限 "
                                    + formatSize(properties.getMaxArtifactSize()) + "，已中止下载");
                        }
                        out.write(buffer, 0, read);
                        onBytes.accept(total);
                    }
                }
                return total;
            } catch (PluginStoreException e) {
                cleanup(destination);
                throw e;
            } catch (IOException e) {
                cleanup(destination);
                throw new RetryableTransferException("下载资产时连接中断，请稍后重试", e);
            }
        }
        throw new PluginStoreException("资产下载重定向次数过多");
    }

    private HttpResponse<String> sendApiWithRetry(Provider provider, URI uri, String token) {
        int maxAttempts = Math.max(1, properties.getRetryAttempts());
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            HttpRequest.Builder builder = HttpRequest.newBuilder(uri)
                    .timeout(Duration.ofSeconds(Math.max(1, properties.getApiTimeoutSeconds())))
                    .header("User-Agent", USER_AGENT)
                    .header("Accept", provider == Provider.GITHUB ? "application/vnd.github+json" : "application/json")
                    .GET();
            if (provider == Provider.GITHUB) {
                builder.header("X-GitHub-Api-Version", "2022-11-28");
                if (token != null && !token.isBlank()) {
                    builder.header("Authorization", "Bearer " + token);
                }
            }
            try {
                HttpResponse<String> response = httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString());
                int status = response.statusCode();
                if (isTransientStatus(status) && attempt < maxAttempts) {
                    sleepBackoff(attempt);
                    continue;
                }
                return response;
            } catch (HttpTimeoutException e) {
                if (attempt >= maxAttempts) {
                    throw new PluginStoreException("连接 " + providerName(provider)
                            + " 超时，请检查服务端网络或代理配置");
                }
                sleepBackoff(attempt);
            } catch (IOException e) {
                if (attempt >= maxAttempts) {
                    throw new PluginStoreException("连接 " + providerName(provider)
                            + " 失败，请检查服务端网络或代理配置");
                }
                sleepBackoff(attempt);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new PluginStoreException("请求被中断");
            }
        }
        throw new PluginStoreException("连接 " + providerName(provider) + " 失败");
    }

    private URI releasesUri(Provider provider, String owner, String repo, String token) {
        String o = encodePath(owner);
        String r = encodePath(repo);
        int perPage = Math.max(1, Math.min(100, properties.getMaxReleasesPerSource()));
        if (provider == Provider.GITHUB) {
            return URI.create("https://api.github.com/repos/" + o + "/" + r
                    + "/releases?per_page=" + perPage + "&page=1");
        }
        String base = "https://gitee.com/api/v5/repos/" + o + "/" + r
                + "/releases?page=1&per_page=" + perPage;
        if (token != null && !token.isBlank()) {
            base += "&access_token=" + encodeQuery(token);
        }
        return URI.create(base);
    }

    private static URI withAccessToken(URI uri, String token) {
        String text = uri.toString();
        String sep = uri.getRawQuery() == null ? "?" : "&";
        return URI.create(text + sep + "access_token=" + encodeQuery(token));
    }

    private static void validateDownloadUri(Provider provider, URI uri) {
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null || uri.getRawUserInfo() != null) {
            throw new PluginStoreException("资产下载地址不是受信任的 HTTPS 平台地址");
        }
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        boolean allowed;
        if (provider == Provider.GITHUB) {
            allowed = "api.github.com".equals(host) || "github.com".equals(host)
                    || host.endsWith(".githubusercontent.com");
        } else {
            allowed = "gitee.com".equals(host) || host.endsWith(".gitee.com");
        }
        if (!allowed) {
            throw new PluginStoreException("资产下载地址不属于所选 " + providerName(provider) + " 平台，已拒绝");
        }
    }

    private static boolean isRedirect(int status) {
        return status == 301 || status == 302 || status == 303 || status == 307 || status == 308;
    }

    private static boolean isTransientStatus(int status) {
        return status == 408 || status == 429 || status == 500 || status == 502 || status == 503 || status == 504;
    }

    private static String mapHttpStatus(Provider provider, int status) {
        return switch (status) {
            case 401, 403 -> "访问令牌无效、权限不足或 " + providerName(provider) + " API 频率受限";
            case 404 -> "仓库或资产不存在，或当前令牌无权访问";
            case 408 -> "请求 " + providerName(provider) + " 超时，请稍后重试";
            case 429 -> "请求 " + providerName(provider) + " 过于频繁，请稍后重试";
            default -> status >= 500
                    ? providerName(provider) + " 上游服务暂时不可用（HTTP " + status + "），请稍后重试"
                    : providerName(provider) + " 请求失败（HTTP " + status + "）";
        };
    }

    private static String providerName(Provider provider) {
        return provider == Provider.GITHUB ? "GitHub" : "Gitee";
    }

    private void sleepBackoff(int attempt) {
        try {
            Thread.sleep(500L * Math.max(1, attempt));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new PluginStoreException("请求被中断");
        }
    }

    private static void ensureDirectory(Path dir) {
        if (dir == null) {
            return;
        }
        try {
            Files.createDirectories(dir);
        } catch (IOException e) {
            throw new PluginStoreException("无法创建插件商店暂存目录");
        }
    }

    private static void cleanup(Path file) {
        try {
            Files.deleteIfExists(file);
        } catch (IOException ignored) {
            // 清理失败不覆盖业务错误
        }
    }

    private static void closeQuietly(InputStream in) {
        if (in == null) {
            return;
        }
        try {
            in.close();
        } catch (IOException ignored) {
            // ignore
        }
    }

    private static String encodePath(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static String encodeQuery(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static Optional<Long> parseTime(String text) {
        if (text == null || text.isBlank()) {
            return Optional.empty();
        }
        try {
            return Optional.of(Instant.parse(text).toEpochMilli());
        } catch (Exception ignored) {
            // try offset/local forms below
        }
        try {
            return Optional.of(OffsetDateTime.parse(text).toInstant().toEpochMilli());
        } catch (Exception ignored) {
            // try local
        }
        try {
            return Optional.of(LocalDateTime.parse(text).toInstant(ZoneOffset.ofHours(8)).toEpochMilli());
        } catch (Exception ignored) {
            return Optional.empty();
        }
    }

    private static String formatSize(long bytes) {
        if (bytes < 0) {
            return "未知";
        }
        return String.format(Locale.ROOT, "%.1f MiB", bytes / (1024.0 * 1024.0));
    }

    private static final class RetryableTransferException extends IOException {
        private final String userMessage;

        RetryableTransferException(String userMessage, Throwable cause) {
            super(userMessage, cause);
            this.userMessage = userMessage;
        }

        PluginStoreException asUserException() {
            return new PluginStoreException(userMessage);
        }
    }
}
