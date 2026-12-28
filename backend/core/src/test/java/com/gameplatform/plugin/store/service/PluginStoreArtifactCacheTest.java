package com.gameplatform.plugin.store.service;

import com.gameplatform.plugin.config.PluginConfig;
import com.gameplatform.plugin.store.config.PluginStorePaths;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PluginStoreArtifactCacheTest {

    @TempDir
    Path temp;
    PluginStorePaths paths;
    PluginStoreArtifactCache cache;

    @BeforeEach
    void setUp() throws Exception {
        PluginConfig config = new PluginConfig();
        var field = PluginConfig.class.getDeclaredField("pluginsDir");
        field.setAccessible(true);
        field.set(config, temp.resolve("plugins").toString());
        paths = new PluginStorePaths(config);
        paths.ensureDirectories();
        cache = new PluginStoreArtifactCache(paths);
    }

    @Test
    void storesAndFindsArtifactOnlyWhenDigestMatches() throws Exception {
        Path source = temp.resolve("downloaded.jar");
        Files.writeString(source, "verified-bytes");
        String sha = PluginJarInspector.sha256(source);

        cache.store(source, sha);

        Optional<Path> found = cache.findVerified(sha);
        assertTrue(found.isPresent());
        assertEquals(sha + ".jar", found.get().getFileName().toString());
        assertEquals("verified-bytes", Files.readString(found.get()));
    }

    @Test
    void corruptCacheEntryIsRemovedAndFallsBackToRemoteDownload() throws Exception {
        Path source = temp.resolve("downloaded.jar");
        Files.writeString(source, "verified-bytes");
        String sha = PluginJarInspector.sha256(source);
        cache.store(source, sha);
        Path cached = paths.artifactCacheRoot().resolve(sha + ".jar");
        Files.writeString(cached, "tampered-bytes");

        Optional<Path> found = cache.findVerified(sha);

        assertTrue(found.isEmpty());
        assertFalse(Files.exists(cached));
    }

    @Test
    void invalidDigestIsIgnored() throws Exception {
        Path source = temp.resolve("downloaded.jar");
        Files.writeString(source, "verified-bytes");

        cache.store(source, "../../outside");
        cache.store(source, "a".repeat(64));

        assertTrue(cache.findVerified("../../outside").isEmpty());
        assertTrue(cache.findVerified("not-a-sha").isEmpty());
    }
}
