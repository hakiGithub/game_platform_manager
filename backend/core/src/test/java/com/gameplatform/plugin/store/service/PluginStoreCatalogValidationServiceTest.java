package com.gameplatform.plugin.store.service;

import com.gameplatform.plugin.config.PluginConfig;
import com.gameplatform.plugin.store.PluginPackageRejectedException;
import com.gameplatform.plugin.store.PluginStoreException;
import com.gameplatform.plugin.store.config.PluginStorePaths;
import com.gameplatform.plugin.store.config.PluginStoreProperties;
import com.gameplatform.plugin.store.model.PluginStoreModels.Asset;
import com.gameplatform.plugin.store.model.PluginStoreModels.CandidateJar;
import com.gameplatform.plugin.store.model.PluginStoreModels.FilteredGroup;
import com.gameplatform.plugin.store.model.PluginStoreModels.InspectionCache;
import com.gameplatform.plugin.store.model.PluginStoreModels.Provider;
import com.gameplatform.plugin.store.model.PluginStoreModels.RemoteAsset;
import com.gameplatform.plugin.store.model.PluginStoreModels.RemoteCatalog;
import com.gameplatform.plugin.store.model.PluginStoreModels.RemoteRelease;
import com.gameplatform.plugin.store.model.PluginStoreModels.Source;
import com.gameplatform.plugin.store.model.PluginStoreModels.ValidationStatus;
import com.gameplatform.plugin.store.repository.PluginStoreRepository;
import com.gameplatform.plugin.task.TaskContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PluginStoreCatalogValidationServiceTest {

    @TempDir
    Path temp;
    @Mock
    PluginStoreRepository repository;
    @Mock
    PluginStoreRemoteClient remoteClient;
    @Mock
    PluginJarInspector jarInspector;
    @Mock
    TaskContext context;

    PluginStorePaths paths;
    PluginStoreProperties properties;
    PluginStoreCatalogValidationService service;
    Source source;

    @BeforeEach
    void setUp() throws Exception {
        MockitoAnnotations.openMocks(this);
        PluginConfig config = new PluginConfig();
        Path plugins = temp.resolve("plugins");
        var field = PluginConfig.class.getDeclaredField("pluginsDir");
        field.setAccessible(true);
        field.set(config, plugins.toString());
        paths = new PluginStorePaths(config);
        paths.ensureDirectories();
        properties = new PluginStoreProperties();
        properties.setInspectionConcurrency(1);
        service = new PluginStoreCatalogValidationService(repository, remoteClient, jarInspector, paths, properties,
                new PluginStoreArtifactCache(paths));
        source = new Source("s1", "Demo", Provider.GITHUB, "https://github.com/acme/demo", "acme", "demo",
                null, true, null, null, null, 0, 0, false, false, ValidationStatus.VALIDATING,
                5, "准备校验", 0, 2, "run-1", "task-1", 2L, List.of(), 1L, 1L);
        when(repository.findSource("s1")).thenReturn(Optional.of(source));
        when(repository.updateValidationProgress(eq("s1"), eq(2L), eq("run-1"), anyInt(), anyInt(),
                anyInt(), anyString(), anyLong())).thenReturn(true);
        when(repository.saveInspectionIfCurrent(any(InspectionCache.class), eq("run-1"))).thenReturn(true);
        when(repository.completeValidation(eq("s1"), eq(2L), eq("run-1"), any(), anyInt(), any(), anyBoolean(),
                anyBoolean(), anyInt(), any(), anyLong(), anyInt())).thenReturn(true);
    }

    private RemoteCatalog catalog(RemoteAsset... assets) {
        return new RemoteCatalog(List.of(new RemoteRelease("r1", "v2.0.0", "Release", false, 1000L,
                List.of(assets))), false);
    }

    private RemoteAsset remote(String id, String name) {
        return new RemoteAsset(id, name, 100L, "application/java-archive",
                "https://api.github.com/repos/acme/demo/releases/assets/" + id, 1000L);
    }

    private void stubDownload() {
        doAnswer(invocation -> {
            Path dest = invocation.getArgument(3);
            Files.writeString(dest, "downloaded");
            return 10L;
        }).when(remoteClient).download(eq(Provider.GITHUB), anyString(), any(), any(Path.class), any(), any());
    }

    private CandidateJar candidate() {
        return new CandidateJar("plugin-demo", "2.0.0", "com.acme.DemoPlugin", "Demo Plugin", "Acme",
                "demo_game", "com.acme", true, ">=0.1.0", List.of(), "a".repeat(64), 100L,
                temp.resolve("inspect.jar"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void commitsOnlyStaticallyValidPlatformPackageAndReportsFilteredGroup() throws Exception {
        when(remoteClient.fetchCatalog(Provider.GITHUB, "acme", "demo", null))
                .thenReturn(catalog(remote("a1", "plugin-demo-2.0.0.jar"), remote("a2", "plain-library.jar")));
        stubDownload();
        AtomicInteger inspections = new AtomicInteger();
        when(jarInspector.inspect(any(Path.class))).thenAnswer(i -> {
            if (inspections.getAndIncrement() == 0) {
                return candidate();
            }
            throw new PluginPackageRejectedException("DESCRIPTOR_MISSING", "平台插件 JAR 根目录必须包含 plugin.properties");
        });

        service.validateSource("s1", 2L, "run-1", context);

        ArgumentCaptor<List<Asset>> valid = ArgumentCaptor.forClass(List.class);
        ArgumentCaptor<List<FilteredGroup>> groups = ArgumentCaptor.forClass(List.class);
        ArgumentCaptor<Set<String>> keys = ArgumentCaptor.forClass(Set.class);
        verify(repository).completeValidation(eq("s1"), eq(2L), eq("run-1"), valid.capture(), eq(1),
                groups.capture(), eq(false), eq(false), eq(2), keys.capture(), anyLong(),
                eq(PluginJarInspector.VALIDATOR_VERSION));
        assertEquals("plugin-demo", valid.getValue().get(0).pluginId());
        assertEquals("2.0.0", valid.getValue().get(0).pluginVersion());
        assertEquals("demo_game", valid.getValue().get(0).gameCode());
        assertTrue(valid.getValue().get(0).hasUi());
        assertEquals(1, groups.getValue().size());
        assertEquals("DESCRIPTOR_MISSING", groups.getValue().get(0).reasonCode());
        assertEquals(List.of("plain-library.jar"), groups.getValue().get(0).assetNames());
        assertEquals(2, keys.getValue().size());
        verify(repository, times(2)).saveInspectionIfCurrent(any(InspectionCache.class), eq("run-1"));
        verify(repository, never()).finishValidationUnsuccessful(anyString(), anyLong(), anyString(),
                any(), anyString(), anyString(), anyLong());
        assertTrue(!Files.exists(paths.stagingRoot().resolve("validation-run-1")));
    }

    @Test
    void signatureCacheHitReusesInspectionWithoutDownloadOrInspector() {
        when(remoteClient.fetchCatalog(Provider.GITHUB, "acme", "demo", null))
                .thenReturn(catalog(remote("a1", "plugin-demo-2.0.0.jar")));
        when(repository.findInspection(eq("s1"), eq(2L), anyString())).thenReturn(Optional.of(
                new InspectionCache("key", "s1", 2L, PluginJarInspector.VALIDATOR_VERSION, true, null, null,
                        "a".repeat(64), "plugin-demo", "2.0.0", "Demo Plugin", "com.acme.DemoPlugin",
                        "demo_game", "com.acme", "Acme", true, ">=0.1.0", 1000L)));

        service.validateSource("s1", 2L, "run-1", context);

        verify(remoteClient, never()).download(any(), anyString(), any(), any(Path.class), any(), any());
        verify(jarInspector, never()).inspect(any(Path.class));
        verify(repository, never()).saveInspectionIfCurrent(any(), anyString());
        verify(repository).completeValidation(eq("s1"), eq(2L), eq("run-1"), any(), eq(0), eq(List.of()),
                eq(false), eq(false), eq(1), any(), anyLong(), eq(PluginJarInspector.VALIDATOR_VERSION));
    }

    @Test
    void cannotConcludeDownloadFailureFailsWholeRefreshAndKeepsOldCatalog() {
        when(remoteClient.fetchCatalog(Provider.GITHUB, "acme", "demo", null))
                .thenReturn(catalog(remote("a1", "plugin-demo-2.0.0.jar")));
        when(remoteClient.download(eq(Provider.GITHUB), anyString(), any(), any(Path.class), any(), any()))
                .thenThrow(new PluginStoreException("连接 GitHub 失败，请检查服务端网络或代理配置"));

        PluginStoreException error = assertThrows(PluginStoreException.class,
                () -> service.validateSource("s1", 2L, "run-1", context));

        assertTrue(error.getMessage().contains("连接 GitHub 失败"));
        verify(repository, never()).completeValidation(anyString(), anyLong(), anyString(), any(), anyInt(),
                any(), anyBoolean(), anyBoolean(), anyInt(), any(), anyLong(), anyInt());
        verify(repository).finishValidationUnsuccessful(eq("s1"), eq(2L), eq("run-1"),
                eq(ValidationStatus.FAILED), eq("连接 GitHub 失败，请检查服务端网络或代理配置"), anyString(), anyLong());
        verify(repository, never()).saveInspectionIfCurrent(any(), anyString());
    }

    @Test
    void metadataFailureBeforeInspectionAlsoFailsAndKeepsOldSnapshot() {
        when(remoteClient.fetchCatalog(Provider.GITHUB, "acme", "demo", null))
                .thenThrow(new PluginStoreException("仓库不存在或无权访问"));
        PluginStoreException error = assertThrows(PluginStoreException.class,
                () -> service.validateSource("s1", 2L, "run-1", context));
        assertEquals("仓库不存在或无权访问", error.getMessage());
        verify(repository).finishValidationUnsuccessful(eq("s1"), eq(2L), eq("run-1"),
                eq(ValidationStatus.FAILED), eq("仓库不存在或无权访问"), anyString(), anyLong());
        verify(repository, never()).completeValidation(anyString(), anyLong(), anyString(), any(), anyInt(),
                any(), anyBoolean(), anyBoolean(), anyInt(), any(), anyLong(), anyInt());
    }

    @Test
    void cancellationStopsAtCheckpointAndCommitsNothing() {
        when(remoteClient.fetchCatalog(Provider.GITHUB, "acme", "demo", null))
                .thenReturn(catalog(remote("a1", "plugin-demo-2.0.0.jar")));
        when(context.isCancelled()).thenReturn(true);

        service.validateSource("s1", 2L, "run-1", context);

        verify(remoteClient, never()).download(any(), anyString(), any(), any(Path.class), any(), any());
        verify(repository, never()).completeValidation(anyString(), anyLong(), anyString(), any(), anyInt(),
                any(), anyBoolean(), anyBoolean(), anyInt(), any(), anyLong(), anyInt());
        verify(repository).finishValidationUnsuccessful(eq("s1"), eq(2L), eq("run-1"),
                eq(ValidationStatus.CANCELLED), anyString(), anyString(), anyLong());
    }

    @Test
    void supersededRunCannotCommitOrOverwriteNewerSourceConfiguration() {
        when(repository.findSource("s1")).thenReturn(Optional.of(new Source("s1", "Demo", Provider.GITHUB,
                "https://github.com/acme/new", "acme", "new", null, true, null, null, null, 0, 0,
                false, false, ValidationStatus.VALIDATING, 0, "准备校验", 0, 0, "run-new", "task-new",
                3L, List.of(), 1L, 1L)));
        when(remoteClient.fetchCatalog(Provider.GITHUB, "acme", "new", null))
                .thenReturn(catalog(remote("a1", "plugin-demo-2.0.0.jar")));

        service.validateSource("s1", 2L, "run-1", context);

        verify(remoteClient, never()).fetchCatalog(any(), anyString(), anyString(), any());
        verify(repository, never()).completeValidation(anyString(), anyLong(), anyString(), any(), anyInt(),
                any(), anyBoolean(), anyBoolean(), anyInt(), any(), anyLong(), anyInt());
        verify(repository, never()).finishValidationUnsuccessful(anyString(), anyLong(), anyString(),
                any(), anyString(), anyString(), anyLong());
    }
}
