package com.gameplatform.plugin.store.runner;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gameplatform.plugin.config.PluginConfig;
import com.gameplatform.plugin.store.config.PluginStorePaths;
import com.gameplatform.plugin.store.model.PluginStoreModels.FileJournal;
import com.gameplatform.plugin.store.model.PluginStoreModels.InstalledPackage;
import com.gameplatform.plugin.store.model.PluginStoreModels.Provider;
import com.gameplatform.plugin.store.repository.PluginStoreRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.boot.DefaultApplicationArguments;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PluginStoreRecoveryRunnerTest {

    @TempDir
    Path temp;
    @Mock
    PluginStoreRepository repository;

    ObjectMapper mapper = new ObjectMapper();
    PluginStorePaths paths;
    PluginStoreRecoveryRunner runner;
    Path plugins;

    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        PluginConfig config = new PluginConfig();
        plugins = temp.resolve("plugins");
        setPluginsDir(config, plugins);
        paths = new PluginStorePaths(config);
        paths.ensureDirectories();
        runner = new PluginStoreRecoveryRunner(paths, repository, mapper);
        when(repository.listInstalled()).thenReturn(List.of());
    }

    private static void setPluginsDir(PluginConfig config, Path plugins) {
        try {
            var field = PluginConfig.class.getDeclaredField("pluginsDir");
            field.setAccessible(true);
            field.set(config, plugins.toString());
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    @Test
    void replaysUncommittedInstallByRestoringBackupAndDeletingNewTarget() throws Exception {
        Path oldJar = plugins.resolve("plugin-demo-1.0.0.jar");
        Path target = plugins.resolve("plugin-demo-2.0.0.jar");
        Path backup = paths.backupRoot().resolve("op-1-plugin-demo-1.0.0.jar");
        Files.writeString(oldJar, "OLD");
        Files.writeString(target, "NEW");
        Files.writeString(backup, "OLD");
        writeJournal(new FileJournal("INSTALL", "op-1", "plugin-demo", target.toString(), oldJar.toString(),
                backup.toString(), "old-sha", "new-sha", true, oldJar.getFileName().toString(), 1L));
        Files.createDirectories(paths.stagingRoot().resolve("op-2"));
        Files.writeString(paths.stagingRoot().resolve("op-2/download.part"), "partial");
        when(repository.findInstalled("plugin-demo")).thenReturn(Optional.empty());

        runner.run(new DefaultApplicationArguments());

        assertEquals("OLD", Files.readString(oldJar));
        assertFalse(Files.exists(target));
        assertFalse(Files.exists(backup));
        assertFalse(Files.exists(paths.journalRoot().resolve("op-1.json")));
        assertFalse(Files.exists(paths.stagingRoot().resolve("op-2/download.part")));
    }

    @Test
    void committedInstallJournalIsOnlyCleanedNotRolledBack() throws Exception {
        Path target = plugins.resolve("plugin-demo-2.0.0.jar");
        Path oldJar = plugins.resolve("plugin-demo-1.0.0.jar");
        Path backup = paths.backupRoot().resolve("op-2-old.jar");
        Files.writeString(target, "NEW");
        Files.writeString(backup, "OLD");
        writeJournal(new FileJournal("INSTALL", "op-2", "plugin-demo", target.toString(), oldJar.toString(),
                backup.toString(), "old-sha", "new-sha", true, "plugin-demo-1.0.0.jar", 1L));
        InstalledPackage pkg = new InstalledPackage("plugin-demo", "2.0.0", "Demo", Provider.GITHUB,
                "s1", "source", "https://github.com/acme/demo", "v2", "asset", "plugin-demo-2.0.0.jar",
                "new-sha", target.getFileName().toString(), 1L, "admin");
        when(repository.findInstalled("plugin-demo")).thenReturn(Optional.of(pkg));

        runner.run(new DefaultApplicationArguments());

        assertEquals("NEW", Files.readString(target));
        assertFalse(Files.exists(oldJar));
        assertFalse(Files.exists(backup));
        assertFalse(Files.exists(paths.journalRoot().resolve("op-2.json")));
    }

    @Test
    void replaysUncommittedUninstallWhenLedgerStillExists() throws Exception {
        Path oldJar = plugins.resolve("plugin-demo-1.0.0.jar");
        Path backup = paths.backupRoot().resolve("op-3-plugin-demo-1.0.0.jar");
        Files.writeString(backup, "OLD");
        writeJournal(new FileJournal("UNINSTALL", "op-3", "plugin-demo", oldJar.toString(), oldJar.toString(),
                backup.toString(), "old-sha", null, true, oldJar.getFileName().toString(), 1L));
        when(repository.installedExists("plugin-demo")).thenReturn(true);

        runner.run(new DefaultApplicationArguments());

        assertEquals("OLD", Files.readString(oldJar));
        verify(repository, never()).deleteInstalled(anyString());
        assertFalse(Files.exists(paths.journalRoot().resolve("op-3.json")));
    }

    @Test
    void removesLedgerWhoseActiveJarIsMissing() throws Exception {
        InstalledPackage missing = new InstalledPackage("plugin-missing", "1.0.0", "Missing", Provider.GITEE,
                "s1", "source", "https://gitee.com/acme/demo", "v1", "a1", "plugin.jar", "sha",
                "plugin-missing-1.0.0.jar", 1L, "admin");
        when(repository.listInstalled()).thenReturn(List.of(missing));

        runner.run(new DefaultApplicationArguments());

        verify(repository, atLeastOnce()).deleteInstalled("plugin-missing");
    }

    @Test
    void unresolvedJournalPreventsMissingJarLedgerCleanup() throws Exception {
        Files.writeString(paths.journalRoot().resolve("unresolved.json"), "{not-valid-json");
        InstalledPackage missing = new InstalledPackage("plugin-keep", "1.0.0", "Keep", Provider.GITEE,
                "s1", "source", "https://gitee.com/acme/demo", "v1", "a1", "plugin.jar", "sha",
                "plugin-keep-1.0.0.jar", 1L, "admin");
        when(repository.listInstalled()).thenReturn(List.of(missing));

        runner.run(new DefaultApplicationArguments());

        verify(repository, never()).deleteInstalled("plugin-keep");
        assertTrue(Files.exists(paths.journalRoot().resolve("unresolved.json")));
    }

    private void writeJournal(FileJournal journal) throws Exception {
        Files.writeString(paths.journalRoot().resolve(journal.operationId() + ".json"),
                mapper.writeValueAsString(journal));
    }
}
