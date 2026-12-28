package com.gameplatform.plugin.store.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gameplatform.plugin.config.PluginConfig;
import com.gameplatform.plugin.store.PluginStoreException;
import com.gameplatform.plugin.store.config.PluginStorePaths;
import com.gameplatform.plugin.store.config.PluginStoreProperties;
import com.gameplatform.plugin.store.model.PluginStoreModels.Asset;
import com.gameplatform.plugin.store.model.PluginStoreModels.CandidateJar;
import com.gameplatform.plugin.store.model.PluginStoreModels.DependencySpec;
import com.gameplatform.plugin.store.model.PluginStoreModels.InstallPlan;
import com.gameplatform.plugin.store.model.PluginStoreModels.InstalledPackage;
import com.gameplatform.plugin.store.model.PluginStoreModels.Provider;
import com.gameplatform.plugin.store.model.PluginStoreModels.Source;
import com.gameplatform.plugin.store.model.PluginStoreModels.ValidationStatus;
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

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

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
    PluginJarInspector jarInspector;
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
    PluginStoreArtifactCache artifactCache;
    PluginStoreOperationRegistry registry;
    PluginStorePackageService service;
    Asset asset;
    Source source;
    Path dummyDownload;

    @BeforeEach
    void setUp() throws Exception {
        MockitoAnnotations.openMocks(this);
        PluginConfig config = new PluginConfig();
        Path plugins = temp.resolve("plugins");
        setPluginsDir(config, plugins);
        paths = new PluginStorePaths(config);
        paths.ensureDirectories();
        properties = new PluginStoreProperties();
        artifactCache = new PluginStoreArtifactCache(paths);
        registry = new PluginStoreOperationRegistry();
        service = new PluginStorePackageService(repository, remoteClient, jarInspector, registry,
                artifactCache, paths, properties, pluginManager, pluginFrameworkService, taskService,
                new ObjectMapper());
        asset = asset("plugin-demo", "2.0.0", "asset-row-1", "plugin-demo-2.0.0.jar");
        source = new Source("source-1", "Demo Source", Provider.GITHUB, "https://github.com/acme/demo",
                "acme", "demo", null, true, 1L, 1L, null, 1, 0, false, false,
                ValidationStatus.READY, 100, "目录校验完成", 1, 1, null, null, 0L, List.of(), 1L, 1L);
        dummyDownload = temp.resolve("downloaded.jar");
        Files.writeString(dummyDownload, "downloaded-bytes");
        doAnswer(invocation -> {
            Path destination = invocation.getArgument(3);
            Files.copy(dummyDownload, destination, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            return Files.size(destination);
        }).when(remoteClient).download(any(), any(Asset.class), any(), any(Path.class), any(), any());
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

    private Asset asset(String pluginId, String version, String rowId, String assetName) {
        return new Asset(rowId, "source-1", "rel-1", "v" + version, "Release " + version, false,
                "remote-" + version, assetName, 100L, "application/java-archive",
                "https://api.github.com/repos/acme/demo/releases/assets/1", 2000L,
                pluginId, version, "Demo Plugin", "com.acme.DemoPlugin",
                "demo_game", "com.acme", "Acme", true, "a".repeat(64), ">=0.1.0");
    }

    private void stubValidCandidate(List<DependencySpec> deps) {
        when(jarInspector.inspect(any(Path.class))).thenAnswer(i -> new CandidateJar(
                asset.pluginId(), asset.pluginVersion(), asset.pluginClass(), asset.pluginName(),
                asset.pluginProvider(), asset.gameCode(), asset.basePackage(), asset.hasUi(), asset.requires(),
                deps, asset.sha256(), asset.sizeBytes(), i.getArgument(0)));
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

    private void stubNewAsset() {
        when(repository.findAsset("asset-row-1")).thenReturn(Optional.of(asset));
        when(repository.findSource("source-1")).thenReturn(Optional.of(source));
        when(repository.findInstalled("plugin-demo")).thenReturn(Optional.empty());
    }

    @Test
    void planReturnsNewAndSubmitCreatesTaskWithNoneFingerprint() {
        stubNewAsset();
        when(pluginManager.getPlugin("plugin-demo")).thenReturn(null);
        when(taskService.submit(any(TaskSubmitRequest.class))).thenReturn("task-1");

        InstallPlan plan = service.getInstallPlan("asset-row-1");
        assertEquals("NEW", plan.action());
        assertEquals("NONE", plan.fingerprint());
        assertNotNull(plan.asset().sha256());

        PluginStoreOperation op = service.submitInstall("asset-row-1", false, plan.fingerprint(), "admin");
        assertEquals("task-1", op.getTaskId());
        assertEquals("NONE", op.getExpectedFingerprint());
        ArgumentCaptor<TaskSubmitRequest> request = ArgumentCaptor.forClass(TaskSubmitRequest.class);
        verify(taskService).submit(request.capture());
        assertEquals("MAIN", request.getValue().getSource());
        assertEquals(PluginStorePackageService.TASK_INSTALL, request.getValue().getTaskType());
    }

    @Test
    void installsNewPlatformPluginAfterReinspectionAndStartsIt() {
        stubNewAsset();
        stubValidCandidate(List.of());
        AtomicBoolean loaded = new AtomicBoolean(false);
        Path target = paths.pluginsDir().resolve("plugin-demo-2.0.0.jar");
        PluginWrapper wrapper = startedWrapper("plugin-demo", "2.0.0", target);
        when(pluginManager.getPlugin("plugin-demo")).thenAnswer(i -> loaded.get() ? wrapper : null);
        when(pluginManager.getPlugins()).thenReturn(List.of());
        when(pluginFrameworkService.loadPlugin(anyString())).thenAnswer(i -> {
            loaded.set(true);
            return "plugin-demo";
        });
        when(taskService.submit(any(TaskSubmitRequest.class))).thenReturn("task-1");
        InstallPlan plan = service.getInstallPlan("asset-row-1");
        PluginStoreOperation op = service.submitInstall("asset-row-1", false, plan.fingerprint(), "admin");

        service.executeInstall(op.getId(), taskContext);

        assertTrue(Files.isRegularFile(target));
        ArgumentCaptor<InstalledPackage> pkg = ArgumentCaptor.forClass(InstalledPackage.class);
        verify(repository).upsertInstalled(pkg.capture());
        assertEquals("plugin-demo", pkg.getValue().pluginId());
        assertEquals("2.0.0", pkg.getValue().version());
        assertEquals(asset.sha256(), pkg.getValue().sha256());
        assertEquals(PluginStoreOperation.Status.COMPLETED, op.getStatus());
        verify(jarInspector).inspect(any(Path.class));
    }

    @Test
    void reusesDigestVerifiedCachedArtifactWithoutDownloadingAgain() throws Exception {
        Path cachedBytes = temp.resolve("cached-bytes.jar");
        Files.writeString(cachedBytes, "cached-bytes");
        String sha = PluginJarInspector.sha256(cachedBytes);
        Asset cachedAsset = new Asset("asset-row-1", "source-1", "rel-1", "v2.0.0", "Release 2.0.0", false,
                "remote-2.0.0", "plugin-demo-2.0.0.jar", 100L, "application/java-archive",
                "https://api.github.com/repos/acme/demo/releases/assets/1", 2000L,
                "plugin-demo", "2.0.0", "Demo Plugin", "com.acme.DemoPlugin",
                "demo_game", "com.acme", "Acme", true, sha, ">=0.1.0");
        asset = cachedAsset;
        Path cacheFile = paths.artifactCacheRoot().resolve(sha + ".jar");
        Files.copy(cachedBytes, cacheFile);
        stubNewAsset();
        stubValidCandidate(List.of());
        AtomicBoolean loaded = new AtomicBoolean(false);
        Path target = paths.pluginsDir().resolve("plugin-demo-2.0.0.jar");
        PluginWrapper wrapper = startedWrapper("plugin-demo", "2.0.0", target);
        when(pluginManager.getPlugin("plugin-demo")).thenAnswer(i -> loaded.get() ? wrapper : null);
        when(pluginManager.getPlugins()).thenReturn(List.of());
        when(pluginFrameworkService.loadPlugin(anyString())).thenAnswer(i -> {
            loaded.set(true);
            return "plugin-demo";
        });
        when(taskService.submit(any(TaskSubmitRequest.class))).thenReturn("task-1");
        InstallPlan plan = service.getInstallPlan("asset-row-1");
        PluginStoreOperation op = service.submitInstall("asset-row-1", false, plan.fingerprint(), "admin");

        service.executeInstall(op.getId(), taskContext);

        assertEquals(PluginStoreOperation.Status.COMPLETED, op.getStatus());
        verify(remoteClient, never()).download(any(), any(Asset.class), any(), any(Path.class), any(), any());
        verify(jarInspector).inspect(any(Path.class));
    }

    @Test
    void rejectsDigestMismatchBetweenCatalogAndDownloadedBytesBeforeRuntimeChanges() {
        stubNewAsset();
        when(jarInspector.inspect(any(Path.class))).thenAnswer(i -> new CandidateJar(
                asset.pluginId(), asset.pluginVersion(), asset.pluginClass(), asset.pluginName(),
                asset.pluginProvider(), asset.gameCode(), asset.basePackage(), asset.hasUi(), asset.requires(),
                List.of(), "b".repeat(64), asset.sizeBytes(), i.getArgument(0)));
        when(taskService.submit(any(TaskSubmitRequest.class))).thenReturn("task-1");
        InstallPlan plan = service.getInstallPlan("asset-row-1");
        PluginStoreOperation op = service.submitInstall("asset-row-1", false, plan.fingerprint(), "admin");

        PluginStoreException error = assertThrows(PluginStoreException.class,
                () -> service.executeInstall(op.getId(), taskContext));
        assertTrue(error.getMessage().contains("JAR 内容与目录校验结果不一致"));
        verify(pluginFrameworkService, never()).unloadPlugin(anyString(), eq(false));
        verify(pluginFrameworkService, never()).loadPlugin(anyString());
        verify(repository, never()).upsertInstalled(any());
    }

    @Test
    void rejectsMissingRequiredDependencyBeforeTouchingRuntime() {
        stubNewAsset();
        stubValidCandidate(List.of(new DependencySpec("plugin-base", ">=2.0.0", false)));
        when(pluginManager.getPlugin("plugin-base")).thenReturn(null);
        when(pluginManager.getPlugins()).thenReturn(List.of());
        when(taskService.submit(any(TaskSubmitRequest.class))).thenReturn("task-1");
        PluginStoreOperation op = service.submitInstall("asset-row-1", false, "NONE", "admin");

        PluginStoreException error = assertThrows(PluginStoreException.class,
                () -> service.executeInstall(op.getId(), taskContext));
        assertTrue(error.getMessage().contains("缺少依赖 plugin-base@>=2.0.0"));
        assertEquals(PluginStoreOperation.Status.FAILED, op.getStatus());
        verify(repository, never()).upsertInstalled(any());
        verify(pluginFrameworkService, never()).loadPlugin(anyString());
    }

    @Test
    void replacementRequiresMatchingPlanFingerprintBeforeSubmittingTask() {
        stubNewAsset();
        Path oldJar = paths.pluginsDir().resolve("local-demo.jar");
        try {
            Files.writeString(oldJar, "OLD");
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
        PluginWrapper oldWrapper = startedWrapper("plugin-demo", "1.0.0", oldJar);
        when(pluginManager.getPlugin("plugin-demo")).thenReturn(oldWrapper);

        InstallPlan plan = service.getInstallPlan("asset-row-1");
        assertEquals("REPLACES", plan.action());
        assertEquals("LOCAL", plan.existing().sourceKind());
        assertEquals("1.0.0", plan.existing().version());
        assertFalse("NONE".equals(plan.fingerprint()));

        PluginStoreException missing = assertThrows(PluginStoreException.class,
                () -> service.submitInstall("asset-row-1", false, null, "admin"));
        assertTrue(missing.getMessage().contains("尚未确认替换"));
        verify(taskService, never()).submit(any(TaskSubmitRequest.class));
    }

    @Test
    void executeAbortsWhenExistingStateChangedAfterPlanConfirmation() {
        stubNewAsset();
        Path oldJar = paths.pluginsDir().resolve("local-demo.jar");
        try {
            Files.writeString(oldJar, "OLD");
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
        AtomicBoolean loaded = new AtomicBoolean(true);
        PluginWrapper oldWrapper = startedWrapper("plugin-demo", "1.0.0", oldJar);
        when(pluginManager.getPlugin("plugin-demo")).thenAnswer(i -> loaded.get() ? oldWrapper : null);
        when(taskService.submit(any(TaskSubmitRequest.class))).thenReturn("task-1");
        stubValidCandidate(List.of());
        InstallPlan plan = service.getInstallPlan("asset-row-1");
        PluginStoreOperation op = service.submitInstall("asset-row-1", true, plan.fingerprint(), "admin");
        // 提交计划后，本地插件被手动升级/替换：现有快照指纹不再匹配
        loaded.set(false);

        PluginStoreException error = assertThrows(PluginStoreException.class,
                () -> service.executeInstall(op.getId(), taskContext));

        assertTrue(error.getMessage().contains("现有插件状态已变化"));
        verify(pluginFrameworkService, never()).unloadPlugin(anyString(), eq(false));
        verify(pluginFrameworkService, never()).loadPlugin(anyString());
        verify(repository, never()).upsertInstalled(any());
    }

    @Test
    void upgradeLoadFailureRestoresBackupAndReloadsOldVersion() throws Exception {
        stubNewAsset();
        stubValidCandidate(List.of());
        Path oldJar = paths.pluginsDir().resolve("plugin-demo-1.0.0.jar");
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
        when(repository.findInstalled("plugin-demo")).thenReturn(Optional.of(oldPkg));
        when(taskService.submit(any(TaskSubmitRequest.class))).thenReturn("task-upgrade");
        InstallPlan plan = service.getInstallPlan("asset-row-1");
        PluginStoreOperation op = service.submitInstall("asset-row-1", true, plan.fingerprint(), "admin");

        PluginStoreException error = assertThrows(PluginStoreException.class,
                () -> service.executeInstall(op.getId(), taskContext));

        assertTrue(error.getMessage().contains("已恢复旧版本"), error.getMessage());
        assertEquals(PluginStoreOperation.Status.FAILED, op.getStatus());
        assertEquals("OLD-JAR-CONTENT", Files.readString(oldJar));
        assertFalse(Files.exists(paths.pluginsDir().resolve("plugin-demo-2.0.0.jar")));
        assertTrue(loaded.get());
        verify(repository, never()).upsertInstalled(any());
        assertFalse(Files.exists(paths.journalRoot().resolve(op.getId() + ".json")));
    }

    @Test
    void uninstallDeletesJarAndLedgerButKeepsPluginData() throws Exception {
        Path oldJar = paths.pluginsDir().resolve("plugin-demo-1.0.0.jar");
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
