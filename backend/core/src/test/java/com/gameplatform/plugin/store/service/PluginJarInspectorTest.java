package com.gameplatform.plugin.store.service;

import com.gameplatform.plugin.store.PluginStoreException;
import com.gameplatform.plugin.store.model.PluginStoreModels.CandidateJar;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PluginJarInspectorTest {

    @TempDir
    Path temp;

    private final PluginJarInspector inspector = new PluginJarInspector();

    @Test
    void readsPluginPropertiesDependenciesAndComputesDigest() throws Exception {
        Path jar = createJar("demo.jar", Map.of("plugin.properties", """
                plugin.id=plugin-demo
                plugin.class=com.acme.DemoPlugin
                plugin.version=2.1.0
                plugin.description=Demo plugin
                plugin.provider=Acme
                plugin.dependencies=plugin-base@>=1.0.0,plugin-extra?
                """));
        CandidateJar candidate = inspector.inspect(jar);
        assertEquals("plugin-demo", candidate.pluginId());
        assertEquals("2.1.0", candidate.version());
        assertEquals("Demo plugin", candidate.pluginName());
        assertEquals(2, candidate.dependencies().size());
        assertEquals("plugin-base", candidate.dependencies().get(0).pluginId());
        assertEquals(">=1.0.0", candidate.dependencies().get(0).versionSupport());
        assertFalse(candidate.dependencies().get(0).optional());
        assertTrue(candidate.dependencies().get(1).optional());
        assertEquals(64, candidate.sha256().length());
        assertEquals(Files.size(jar), candidate.size());
    }

    @Test
    void fallsBackToManifestAndRejectsMissingIdentityOrIncompatibleRequires() throws Exception {
        Path manifestJar = createJar("manifest.jar", Map.of("META-INF/MANIFEST.MF", """
                Manifest-Version: 1.0
                Plugin-Id: plugin-manifest
                Plugin-Version: 1.0.0
                Plugin-Class: com.acme.ManifestPlugin
                Plugin-Description: Manifest demo
                """));
        assertEquals("plugin-manifest", inspector.inspect(manifestJar).pluginId());

        Path broken = createJar("broken.jar", Map.of("plugin.properties", "plugin.id=only-id\n"));
        PluginStoreException missing = assertThrows(PluginStoreException.class, () -> inspector.inspect(broken));
        assertTrue(missing.getMessage().contains("plugin.id、plugin.version 或 plugin.class"));

        Path incompatible = createJar("future.jar", Map.of("plugin.properties", """
                plugin.id=plugin-future
                plugin.class=com.acme.FuturePlugin
                plugin.version=1.0.0
                plugin.requires=>=99.0.0
                """));
        PluginStoreException requires = assertThrows(PluginStoreException.class, () -> inspector.inspect(incompatible));
        assertTrue(requires.getMessage().contains("不兼容"));
    }

    @Test
    void rejectsNonZipFile() throws Exception {
        Path notJar = temp.resolve("not.jar");
        Files.writeString(notJar, "not a zip");
        assertThrows(PluginStoreException.class, () -> inspector.inspect(notJar));
    }

    private Path createJar(String name, Map<String, String> entries) throws IOException {
        Map<String, String> copy = new LinkedHashMap<>(entries);
        Path jar = temp.resolve(name);
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(jar), StandardCharsets.UTF_8)) {
            for (Map.Entry<String, String> entry : copy.entrySet()) {
                out.putNextEntry(new ZipEntry(entry.getKey()));
                out.write(entry.getValue().getBytes(StandardCharsets.UTF_8));
                out.closeEntry();
            }
        }
        return jar;
    }
}
