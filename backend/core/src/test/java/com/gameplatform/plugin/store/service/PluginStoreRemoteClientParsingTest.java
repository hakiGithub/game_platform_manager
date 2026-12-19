package com.gameplatform.plugin.store.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gameplatform.plugin.store.model.PluginStoreModels.Provider;
import com.gameplatform.plugin.store.model.PluginStoreModels.RemoteCatalog;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PluginStoreRemoteClientParsingTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void parsesGithubReleasesFiltersDraftAndNonRuntimeJarsAndReportsTruncation() throws Exception {
        JsonNode root = mapper.readTree("""
                [
                  {"id": 9, "tag_name": "v9", "draft": true, "assets": [{"id": 90, "name": "draft.jar"}]},
                  {"id": 2, "tag_name": "v2.0.0", "name": "Release 2", "prerelease": true,
                   "published_at": "2026-12-02T10:00:00Z",
                   "assets": [
                     {"id": 21, "name": "plugin-demo-2.0.0.jar", "size": 2048, "content_type": "application/java-archive",
                      "url": "https://api.github.com/repos/acme/demo/releases/assets/21",
                      "browser_download_url": "https://github.com/acme/demo/releases/download/v2.0.0/plugin-demo-2.0.0.jar"},
                     {"id": 22, "name": "plugin-demo-2.0.0-sources.jar", "url": "https://api.github.com/nope"},
                     {"id": 23, "name": "plugin-demo-2.0.0-javadoc.jar", "url": "https://api.github.com/nope"},
                     {"id": 24, "name": "plugin-demo-2.0.0-tests.jar", "url": "https://api.github.com/nope"},
                     {"id": 25, "name": "README.md", "url": "https://api.github.com/nope"}
                   ]},
                  {"id": 1, "tag_name": "v1.0.0", "name": "", "prerelease": false,
                   "published_at": "2026-12-01T10:00:00+08:00",
                   "assets": [
                     {"id": 11, "name": "plugin-demo-1.0.0.jar", "url": "https://api.github.com/repos/acme/demo/releases/assets/11"}
                   ]},
                  {"id": 0, "tag_name": "v0.9.0", "prerelease": false, "published_at": "2026-11-01T00:00:00Z",
                   "assets": [{"id": 1, "name": "older.jar", "url": "https://api.github.com/x"}]}
                ]
                """);
        RemoteCatalog catalog = PluginStoreRemoteClient.parseCatalog(Provider.GITHUB, root, 2);
        assertTrue(catalog.truncated());
        assertEquals(2, catalog.releases().size());
        assertEquals("v2.0.0", catalog.releases().get(0).tag());
        assertEquals(Instant.parse("2026-12-02T10:00:00Z").toEpochMilli(), catalog.releases().get(0).publishedAt());
        assertTrue(catalog.releases().get(0).prerelease());
        assertEquals(1, catalog.releases().get(0).assets().size());
        assertEquals("https://api.github.com/repos/acme/demo/releases/assets/21",
                catalog.releases().get(0).assets().get(0).downloadUrl());
        assertEquals("v1.0.0", catalog.releases().get(1).name());
        assertEquals(-1L, catalog.releases().get(1).assets().get(0).size());
    }

    @Test
    void parsesGiteeBrowserDownloadUrlAndMissingSize() throws Exception {
        JsonNode root = mapper.readTree("""
                [
                  {"id": "rel-1", "tag_name": "1.4.0", "name": "Gitee release", "prerelease": false,
                   "created_at": "2026-12-03T08:00:00+08:00",
                   "assets": [
                     {"name": "plugin-gitee-1.4.0.jar",
                      "browser_download_url": "https://gitee.com/acme/demo/releases/download/1.4.0/plugin-gitee-1.4.0.jar"}
                   ]}
                ]
                """);
        RemoteCatalog catalog = PluginStoreRemoteClient.parseCatalog(Provider.GITEE, root, 100);
        assertFalse(catalog.truncated());
        assertEquals(1, catalog.releases().size());
        assertTrue(catalog.releases().get(0).assets().get(0).downloadUrl().startsWith("https://gitee.com/"));
        assertEquals(-1L, catalog.releases().get(0).assets().get(0).size());
    }

    @Test
    void jarFilterIsCaseInsensitiveAndExcludesClassifiers() {
        assertTrue(PluginStoreRemoteClient.isJarAsset("Plugin.JAR"));
        assertFalse(PluginStoreRemoteClient.isJarAsset("plugin-sources.jar"));
        assertFalse(PluginStoreRemoteClient.isJarAsset("plugin-JAVADOC.jar"));
        assertFalse(PluginStoreRemoteClient.isJarAsset("plugin-tests.jar"));
        assertFalse(PluginStoreRemoteClient.isJarAsset("plugin.jar.sha256"));
    }
}
