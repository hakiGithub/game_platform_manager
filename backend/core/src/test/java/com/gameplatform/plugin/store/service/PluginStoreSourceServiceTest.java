package com.gameplatform.plugin.store.service;

import com.gameplatform.plugin.store.PluginStoreException;
import com.gameplatform.plugin.store.model.PluginStoreModels.Asset;
import com.gameplatform.plugin.store.model.PluginStoreModels.Provider;
import com.gameplatform.plugin.store.model.PluginStoreModels.RemoteCatalog;
import com.gameplatform.plugin.store.model.PluginStoreModels.RemoteAsset;
import com.gameplatform.plugin.store.model.PluginStoreModels.RemoteRelease;
import com.gameplatform.plugin.store.model.PluginStoreModels.Source;
import com.gameplatform.plugin.store.repository.PluginStoreRepository;
import com.gameplatform.util.AesUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PluginStoreSourceServiceTest {

    @Mock
    PluginStoreRepository repository;
    @Mock
    PluginStoreRemoteClient remoteClient;

    PluginStoreSourceService service;

    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        service = new PluginStoreSourceService(repository, remoteClient);
    }

    private static RemoteCatalog catalogWithOneAsset() {
        RemoteRelease release = new RemoteRelease("r1", "v1.0.0", "First", false, 1000L,
                List.of(new RemoteAsset("a1", "plugin-demo-1.0.0.jar", 100L, "application/java-archive",
                        "https://api.github.com/repos/acme/demo/releases/assets/1")));
        return new RemoteCatalog(List.of(release), false);
    }

    private static Source source(String tokenEncrypted) {
        return new Source("s1", "demo", Provider.GITHUB, "https://github.com/acme/demo", "acme", "demo",
                tokenEncrypted, true, 1L, 1L, "old error", 0, false, 1L, 1L);
    }

    @Test
    void createFetchesBeforeWritingAndPersistsEncryptedTokenAndAssets() {
        when(remoteClient.fetchCatalog(Provider.GITHUB, "acme", "demo", "secret-token"))
                .thenReturn(catalogWithOneAsset());
        Source created = service.createSource("Demo", "https://github.com/acme/demo.git/", " secret-token ");
        assertEquals("Demo", created.name());
        assertEquals("https://github.com/acme/demo", created.repoUrl());
        assertNotNull(created.tokenEncrypted());
        assertTrue(!created.tokenEncrypted().contains("secret-token"));
        assertEquals("secret-token", AesUtil.decrypt(created.tokenEncrypted()));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Asset>> assetsCaptor = ArgumentCaptor.forClass(List.class);
        verify(repository).createSourceWithCatalog(any(Source.class), assetsCaptor.capture());
        assertEquals(1, assetsCaptor.getValue().size());
        assertEquals("plugin-demo-1.0.0.jar", assetsCaptor.getValue().get(0).assetName());
    }

    @Test
    void createFailureDoesNotTouchDatabase() {
        when(remoteClient.fetchCatalog(any(), anyString(), anyString(), any()))
                .thenThrow(new PluginStoreException("访问令牌无效"));
        PluginStoreException error = assertThrows(PluginStoreException.class,
                () -> service.createSource("Demo", "https://gitee.com/acme/demo", "bad"));
        assertEquals("访问令牌无效", error.getMessage());
        verify(repository, never()).createSourceWithCatalog(any(), any());
    }

    @Test
    void refreshFailureKeepsLastSnapshotAndRecordsReadableError() {
        when(repository.findSource("s1")).thenReturn(Optional.of(source(null)));
        when(remoteClient.fetchCatalog(any(), anyString(), anyString(), any()))
                .thenThrow(new PluginStoreException("上游服务暂时不可用"));
        PluginStoreException error = assertThrows(PluginStoreException.class, () -> service.refreshSource("s1"));
        assertTrue(error.getMessage().contains("上游服务暂时不可用"));
        verify(repository, never()).replaceCatalog(anyString(), anyLong(), anyLong(), any(Integer.class), any(Boolean.class), any());
        verify(repository).recordRefreshFailure(eq("s1"), anyLong(), contains("上游服务暂时不可用"));
    }

    @Test
    void updateWithBlankTokenPreservesTokenAndClearTokenRemovesIt() {
        String encrypted = AesUtil.encrypt("keep-me");
        when(repository.findSource("s1")).thenReturn(Optional.of(source(encrypted)));
        when(remoteClient.fetchCatalog(Provider.GITHUB, "acme", "demo", "keep-me"))
                .thenReturn(new RemoteCatalog(List.of(), false));
        Source kept = service.updateSource("s1", "Renamed", "https://github.com/acme/demo", "  ", false);
        assertEquals(encrypted, kept.tokenEncrypted());
        assertEquals("Renamed", kept.name());
        verify(repository).updateSourceWithCatalog(eq(kept), eq(List.of()));

        when(remoteClient.fetchCatalog(Provider.GITHUB, "acme", "demo", null))
                .thenReturn(new RemoteCatalog(List.of(), false));
        Source cleared = service.updateSource("s1", null, "https://github.com/acme/demo", null, true);
        assertNull(cleared.tokenEncrypted());
        verify(remoteClient).fetchCatalog(Provider.GITHUB, "acme", "demo", null);
    }
}
