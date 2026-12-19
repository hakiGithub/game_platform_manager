package com.gameplatform.plugin.store.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gameplatform.plugin.config.PluginConfig;
import com.gameplatform.plugin.store.PluginStoreException;
import com.gameplatform.plugin.store.config.PluginStorePaths;
import com.gameplatform.plugin.store.config.PluginStoreProperties;
import com.gameplatform.plugin.store.model.PluginStoreModels.Asset;
import com.gameplatform.plugin.store.model.PluginStoreModels.InstalledPackage;
import com.gameplatform.plugin.store.model.PluginStoreModels.Provider;
import com.gameplatform.plugin.store.model.PluginStoreModels.Source;
import com.gameplatform.plugin.store.model.PluginStoreOperation;
import com.gameplatform.plugin.store.repository.PluginStoreRepository;
import com.gameplatform.plugin.service.PluginFrameworkService;
import com.gameplatform.plugin.task.TaskContext;
import com.gameplatform.plugin.task.TaskService;
import com.gameplatform.plugin.task.TaskSubmitRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.pf4j.PluginDescriptor;
import org.pf4j.PluginManager;
import org.pf4j.PluginState;
import org.pf4j.PluginWrapper;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PluginStorePackageServiceTest {

    @TempDir
    Path temp;
    @Mock
    PluginStoreRepository repository;
    @Mock
    PluginStoreRemoteClient remoteClient;
    @Mock
    PluginManager pluginManager;
    @Mock
    PluginFrameworkService pluginFrameworkService;
    @Mock
    TaskService taskService;
    @Mock
    TaskContext taskContext;

    PluginStorePaths paths;
    PluginStoreProperties properties;
    PluginStoreOperationRegistry registry;
    PluginStorePackageService service;
    Path plugins;
    Asset asset;
    Source source;

    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        PluginConfig config = new PluginConfig();
        plugins = temp.resolve("plugins");
        setPluginsDir(config, plugins);
        paths = new PluginStorePaths(config);
        paths.ensureDirectories();
        properties = new PluginStoreProperties();
        properties.setConfirmationTimeoutSeconds(2);
        registry = new PluginStoreOperationRegistry();
        service = new PluginStorePackageService(repository, remoteClient, new PluginJarInspector(), registry,
                paths, properties, pluginManager, pluginFrameworkService, taskService, new ObjectMapper());
        asset = new Asset("asset-row-1", "source-1", "rel-1", "v2.0.0", "Release 2", false,
                "remote-asset-1", "plugin-demo-2.0.0.jar", 100L, "application/java-archive",
                "https://api.github.com/repos/acme/demo/releases/assets/1", 2000L);
        source = new Source("source-1", "Demo Source", Provider.GITHUB, "https://github.com/acme/demo",
                "acme", "demo", null, true, 1L, 1L, null, 1, false, 1L, 1L);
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

    private Path makeJar(String fileName, String pluginId, String version, String dependencies) throws Exception {
        Path jar = temp.resolve(fileName);
        StringBuilder props = new StringBuilder()
                .append("plugin.id=").append(pluginId).append('\n')
                .append("plugin.class=com.acme.DemoPlugin\n")
                .append("plugin.version=").append(version).append('\n')
                .append("plugin.description=Demo Plugin\n")
                .append("plugin.provider=Acme\n");
        if (dependencies != null) {
            props.append("plugin.dependencies=").append(dependencies).append('\n');
        }
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(jar), StandardCharsets.UTF_8)) {
            out.putNextEntry(new ZipEntry("plugin.properties"));
            out.write(props.toString().getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
        }
        return jar;
    }

    private void stubDownload(Path sourceJar) {
        doAnswer(invocation -> {
            Path destination = invocation.getArgument(3);
            Files.copy(sourceJar, destination, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            return Files.size(destination);
        }).when(remoteClient).download(any(), any(), any(), any(Path.class), any(), any());
    }

    private PluginWrapper startedWrapper(String pluginId, String version, Path path) {
        PluginWrapper wrapper = mock(PluginWrapper.class);
        PluginDescriptor descriptor = mock(PluginDescriptor.class);
        when(descriptor.getVersion()).thenReturn(version);
        when(descriptor.getPluginDescription()).thenReturn("Demo Plugin");
        when(wrapper.getPluginId()).thenReturn(pluginId);
        when(wrapper.getPluginPath()).thenReturn(path);
        when(wrapper.getDescriptor()).thenReturn(descriptor);
        when(wrapper.getPluginState()).thenReturn(PluginState.STARTED);
        return wrapper;
    }

    @Test
    void submitInstallCreatesOperationAndTask() {
        when(repository.findAsset("asset-row-1")).thenReturn(Optional.of(asset));
        when(taskService.submit(any(TaskSubmitRequest.class))).thenReturn("task-1");

        PluginStoreOperation op = service.submitInstall("asset-row-1", "admin");

        assertEquals("task-1", op.getTaskId());
        assertEquals(PluginStoreOperation.Status.PREPARING, op.getStatus());
        ArgumentCaptor<TaskSubmitRequest> request = ArgumentCaptor.forClass(TaskSubmitRequest.class);
        verify(taskService).submit(request.capture());
        assertEquals("MAIN", request.getValue().getSource());
        assertEquals(PluginStorePackageService.TASK_INSTALL, request.getValue().getTaskType());
        assertEquals(op.getId(), request.getValue().getPayload().get("operationId"));
    }

    @Test
    void installsNewPluginAfterDownloadInspectionAndStartsIt() throws Exception {
        Path candidateJar = makeJar("candidate-new.jar", "plugin-demo", "1.2.3", null);
        stubDownload(candidateJar);
        AtomicBoolean loaded = new AtomicBoolean(false);
        PluginWrapper wrapper = startedWrapper("plugin-demo", "1.2.3", plugins.resolve("plugin-demo-1.2.3.jar"));
        when(pluginManager.getPlugin("plugin-demo")).thenAnswer(i -> loaded.get() ? wrapper : null);
        when(pluginManager.getPlugins()).thenReturn(List.of());
        when(pluginFrameworkService.loadPlugin(anyString())).thenAnswer(i -> {
            loaded.set(true);
            return "plugin-demo";
        });
        when(repository.findAsset("asset-row-1")).thenReturn(Optional.of(asset));
        when(repository.findSource("source-1")).thenReturn(Optional.of(source));
        when(repository.findInstalled("plugin-demo")).thenReturn(Optional.empty());
        PluginStoreOperation op = registry.createInstall("asset-row-1");
        op.markInstalledBy("admin");

        service.executeInstall(op.getId(), taskContext);

        Path target = plugins.resolve("plugin-demo-1.2.3.jar");
        assertTrue(Files.isRegularFile(target));
        ArgumentCaptor<InstalledPackage> pkg = ArgumentCaptor.forClass(InstalledPackage.class);
        verify(repository).upsertInstalled(pkg.capture());
        assertEquals("plugin-demo", pkg.getValue().pluginId());
        assertEquals("1.2.3", pkg.getValue().version());
        assertEquals("asset-row-1", pkg.getValue().assetId());
        assertEquals("plugin-demo-1.2.3.jar", pkg.getValue().jarName());
        assertEquals(64, pkg.getValue().sha256().length());
        assertEquals(PluginStoreOperation.Status.COMPLETED, op.getStatus());
        assertFalse(Files.exists(paths.stagingRoot().resolve(op.getId())));
        verify(pluginFrameworkService).loadPlugin(target.toString());
    }

    @Test
    void rejectsMissingRequiredDependencyBeforeTouchingRuntime() throws Exception {
        Path candidateJar = makeJar("candidate-dep.jar", "plugin-demo", "2.0.0", "plugin-base@>=2.0.0");
        stubDownload(candidateJar);
        when(repository.findAsset("asset-row-1")).thenReturn(Optional.of(asset));
        when(repository.findSource("source-1")).thenReturn(Optional.of(source));
        when(pluginManager.getPlugin("plugin-base")).thenReturn(null);
        when(pluginManager.getPlugins()).thenReturn(List.of());
        PluginStoreOperation op = registry.createInstall("asset-row-1");

        PluginStoreException error = assertThrows(PluginStoreException.class,
                () -> service.executeInstall(op.getId(), taskContext));

        assertTrue(error.getMessage().contains("缺少依赖 plugin-base@>=2.0.0"));
        assertEquals(PluginStoreOperation.Status.FAILED, op.getStatus());
        verify(repository, never()).upsertInstalled(any());
        verify(pluginFrameworkService, never()).unloadPlugin(anyString(), eq(false));
        assertFalse(Files.exists(plugins.resolve("plugin-demo-2.0.0.jar")));
    }

    @Test
    void replacementWaitsForExplicitConfirmationAndCancelLeavesEverythingUntouched() throws Exception {
        Path candidateJar = makeJar("candidate-replace.jar", "plugin-demo", "2.0.0", null);
        stubDownload(candidateJar);
        Path oldJar = plugins.resolve("plugin-demo-1.0.0.jar");
        Files.writeString(oldJar, "OLD");
        AtomicBoolean loaded = new AtomicBoolean(true);
        PluginWrapper oldWrapper = startedWrapper("plugin-demo", "1.0.0", oldJar);
        when(pluginManager.getPlugin("plugin-demo")).thenAnswer(i -> loaded.get() ? oldWrapper : null);
        when(pluginManager.getPlugins()).thenReturn(List.of());
        when(repository.findAsset("asset-row-1")).thenReturn(Optional.of(asset));
        when(repository.findSource("source-1")).thenReturn(Optional.of(source));
        when(repository.findInstalled("plugin-demo")).thenReturn(Optional.empty());
        PluginStoreOperation op = registry.createInstall("asset-row-1");
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<?> future = executor.submit(() -> service.executeInstall(op.getId(), taskContext));
            long deadline = System.currentTimeMillis() + 5000;
            while (op.getStatus() != PluginStoreOperation.Status.WAITING_CONFIRMATION
                    && System.currentTimeMillis() < deadline) {
                Thread.sleep(20);
            }
            assertEquals(PluginStoreOperation.Status.WAITING_CONFIRMATION, op.getStatus());
            assertNotNull(op.getExisting());
            assertEquals("LOCAL", op.getExisting().sourceKind());
            assertEquals("1.0.0", op.getExisting().version());
            assertEquals("OLD", Files.readString(oldJar));
            assertFalse(Files.exists(plugins.resolve("plugin-demo-2.0.0.jar")));
            verify(pluginFrameworkService, never()).unloadPlugin(anyString(), eq(false));
            verify(repository, never()).upsertInstalled(any());

            service.cancel(op.getId());
            ExecutionException thrown = assertThrows(ExecutionException.class, () -> future.get(5, TimeUnit.SECONDS));
            assertTrue(thrown.getCause().getMessage().contains("已取消替换，未做任何更改"));
        } finally {
            executor.shutdownNow();
        }
        assertEquals(PluginStoreOperation.Status.CANCELLED, op.getStatus());
        assertEquals("OLD", Files.readString(oldJar));
        verify(pluginFrameworkService, never()).loadPlugin(anyString());
    }

    @Test
    void upgradeLoadFailureRestoresBackupAndReloadsOldVersion() throws Exception {
        Path candidateJar = makeJar("candidate-upgrade.jar", "plugin-demo", "2.0.0", null);
        stubDownload(candidateJar);
        Path oldJar = plugins.resolve("plugin-demo-1.0.0.jar");
        Files.writeString(oldJar, "OLD-JAR-CONTENT");
        AtomicBoolean loaded = new AtomicBoolean(true);
        PluginWrapper wrapper = startedWrapper("plugin-demo", "1.0.0", oldJar);
        when(pluginManager.getPlugin("plugin-demo")).thenAnswer(i -> loaded.get() ? wrapper : null);
        when(pluginManager.getPlugins()).thenReturn(List.of());
        when(pluginFrameworkService.unloadPlugin("plugin-demo", false)).thenAnswer(i -> {
            loaded.set(false);
            return true;
        });
        when(pluginFrameworkService.loadPlugin(anyString())).thenAnswer(i -> {
            String path = i.getArgument(0);
            if (path.endsWith("plugin-demo-2.0.0.jar")) {
                loaded.set(false);
                return null;
            }
            loaded.set(true);
            return "plugin-demo";
        });
        InstalledPackage oldPkg = new InstalledPackage("plugin-demo", "1.0.0", "Demo Plugin", Provider.GITHUB,
                "source-1", "Demo Source", "https://github.com/acme/demo", "v1.0.0", "old-asset",
                "plugin-demo-1.0.0.jar", "old-sha", "plugin-demo-1.0.0.jar", 1L, "admin");
        when(repository.findAsset("asset-row-1")).thenReturn(Optional.of(asset));
        when(repository.findSource("source-1")).thenReturn(Optional.of(source));
        when(repository.findInstalled("plugin-demo")).thenReturn(Optional.of(oldPkg));
        PluginStoreOperation op = registry.createInstall("asset-row-1");

        ExecutorService executor = Executors.newSingleThreadExecutor();
        PluginStoreException error;
        try {
            Future<?> future = executor.submit(() -> service.executeInstall(op.getId(), taskContext));
            long deadline = System.currentTimeMillis() + 5000;
            while (op.getStatus() != PluginStoreOperation.Status.WAITING_CONFIRMATION
                    && System.currentTimeMillis() < deadline) {
                Thread.sleep(20);
            }
            assertEquals(PluginStoreOperation.Status.WAITING_CONFIRMATION, op.getStatus());
            service.confirm(op.getId());
            ExecutionException thrown = assertThrows(ExecutionException.class, () -> future.get(5, TimeUnit.SECONDS));
            error = (PluginStoreException) thrown.getCause();
        } finally {
            executor.shutdownNow();
        }

        assertTrue(error.getMessage().contains("已恢复旧版本"), error.getMessage());
        assertEquals(PluginStoreOperation.Status.FAILED, op.getStatus());
        assertEquals("OLD-JAR-CONTENT", Files.readString(oldJar));
        assertFalse(Files.exists(plugins.resolve("plugin-demo-2.0.0.jar")));
        assertTrue(loaded.get());
        verify(repository, never()).upsertInstalled(any());
        assertFalse(Files.exists(paths.journalRoot().resolve(op.getId() + ".json")));
    }

    @Test
    void uninstallDeletesJarAndLedgerButKeepsPluginData() throws Exception {
        Path oldJar = plugins.resolve("plugin-demo-1.0.0.jar");
        Files.writeString(oldJar, "OLD");
        AtomicBoolean loaded = new AtomicBoolean(true);
        PluginWrapper wrapper = startedWrapper("plugin-demo", "1.0.0", oldJar);
        when(pluginManager.getPlugin("plugin-demo")).thenAnswer(i -> loaded.get() ? wrapper : null);
        when(pluginManager.getPlugins()).thenReturn(List.of());
        when(pluginFrameworkService.unloadPlugin("plugin-demo", false)).thenAnswer(i -> {
            loaded.set(false);
            return true;
        });
        InstalledPackage pkg = new InstalledPackage("plugin-demo", "1.0.0", "Demo Plugin", Provider.GITHUB,
                "source-1", "Demo Source", "https://github.com/acme/demo", "v1.0.0", "asset",
                "plugin-demo-1.0.0.jar", "sha", "plugin-demo-1.0.0.jar", 1L, "admin");
        when(repository.findInstalled("plugin-demo")).thenReturn(Optional.of(pkg));
        PluginStoreOperation op = registry.createUninstall("plugin-demo");

        service.executeUninstall(op.getId(), taskContext);

        assertEquals(PluginStoreOperation.Status.COMPLETED, op.getStatus());
        assertFalse(Files.exists(oldJar));
        verify(repository).deleteInstalled("plugin-demo");
        verify(pluginFrameworkService).unloadPlugin("plugin-demo", false);
        assertFalse(Files.exists(paths.journalRoot().resolve(op.getId() + ".json")));
    }
}
