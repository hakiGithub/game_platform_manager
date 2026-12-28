package com.gameplatform.plugin.store.service;

import com.gameplatform.plugin.store.PluginStoreException;
import com.gameplatform.plugin.store.model.PluginStoreModels.PluginRepositoryUrl;
import com.gameplatform.plugin.store.model.PluginStoreModels.Provider;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 只接受 GitHub/Gitee 的完整 HTTPS 仓库根地址；不接受简写、自建域名或额外路径。
 */
public final class PluginRepositoryUrlParser {

    private static final Pattern SEGMENT = Pattern.compile("^[A-Za-z0-9_.-]{1,100}$");

    private PluginRepositoryUrlParser() {
    }

    public static PluginRepositoryUrl parse(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new PluginStoreException("仓库地址不能为空");
        }
        String value = raw.trim();
        URI uri;
        try {
            uri = new URI(value);
        } catch (URISyntaxException e) {
            throw new PluginStoreException("仓库地址格式无效，请填写 GitHub 或 Gitee 仓库完整 HTTPS 地址");
        }
        if (!"https".equalsIgnoreCase(uri.getScheme())) {
            throw new PluginStoreException("仓库地址必须使用 HTTPS");
        }
        if (uri.getRawUserInfo() != null || uri.getPort() != -1 || uri.getRawQuery() != null || uri.getRawFragment() != null) {
            throw new PluginStoreException("仓库地址只能是 GitHub/Gitee 仓库根地址，不能带账号、端口、查询参数或片段");
        }
        String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
        Provider provider;
        if ("github.com".equals(host)) {
            provider = Provider.GITHUB;
        } else if ("gitee.com".equals(host)) {
            provider = Provider.GITEE;
        } else {
            throw new PluginStoreException("仅支持 github.com 或 gitee.com 的仓库地址");
        }
        String path = uri.getRawPath();
        if (path == null) {
            throw new PluginStoreException("仓库地址缺少 owner/repo");
        }
        while (path.endsWith("/")) {
            path = path.substring(0, path.length() - 1);
        }
        if (!path.startsWith("/")) {
            throw new PluginStoreException("仓库地址缺少 owner/repo");
        }
        String[] parts = path.substring(1).split("/", -1);
        if (parts.length != 2) {
            throw new PluginStoreException("仓库地址必须正好是 https://" + host + "/owner/repo，不能包含额外路径");
        }
        String owner = parts[0];
        String repo = parts[1];
        if (repo.toLowerCase(Locale.ROOT).endsWith(".git")) {
            repo = repo.substring(0, repo.length() - 4);
        }
        if (!validSegment(owner) || !validSegment(repo)) {
            throw new PluginStoreException("仓库 owner 或 repo 名称无效");
        }
        return new PluginRepositoryUrl(provider, owner, repo, "https://" + host + "/" + owner + "/" + repo);
    }

    private static boolean validSegment(String s) {
        return s != null && !".".equals(s) && !"..".equals(s) && SEGMENT.matcher(s).matches();
    }
}
