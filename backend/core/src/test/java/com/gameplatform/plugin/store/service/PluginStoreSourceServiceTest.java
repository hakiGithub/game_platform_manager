package com.gameplatform.plugin.store.service;

import com.gameplatform.plugin.store.PluginStoreException;
import com.gameplatform.plugin.store.model.PluginStoreModels.Provider;
import com.gameplatform.plugin.store.model.PluginStoreModels.RemoteCatalog;
import com.gameplatform.plugin.store.model.PluginStoreModels.Source;
import com.gameplatform.plugin.store.model.PluginStoreModels.ValidationStatus;
import com.gameplatform.plugin.store.repository.PluginStoreRepository;
import com.gameplatform.plugin.store.task.PluginStoreRefreshTaskHandler;
import com.gameplatform.plugin.task.TaskService;
import com.gameplatform.plugin.task.TaskSubmitRequest;
import com.gameplatform.service.TaskAdminService;
import com.gameplatform.util.AesUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PluginStoreSourceServiceTest {

    @Mock
    PluginStoreRepository repository;
    @Mock
    PluginStoreRemoteClient remoteClient;
    @Mock
    TaskService taskService;
    @Mock
    TaskAdminService taskAdminService;

    PluginStoreSourceService service;

    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        service = new PluginStoreSourceService(repository, remoteClient, taskService, taskAdminService);
    }

    private static Source source(ValidationStatus status, String tokenEncrypted, long generation) {
        return new Source("s1", "demo", Provider.GITHUB, "https://github.com/acme/demo", "acme", "demo",
                tokenEncrypted, true, status == ValidationStatus.READY ? 100L : null, 50L, null,
                status == ValidationStatus.READY ? 3 : 0, 0, false, false, status,
                status == ValidationStatus.VALIDATING ? 25 : 0, "msg", 1, 4,
                status == ValidationStatus.VALIDATING ? "run-old" : null,
                status == ValidationStatus.VALIDATING ? "task-old" : null,
                generation, List.of(), 1L, 1L);
    }

    private void stubLaunch(Source source) {
        when(repository.findSource("s1")).thenReturn(Optional.of(source));
        when(repository.beginValidation(eq("s1"), anyLong(), anyString(), anyLong())).thenReturn(true);
        when(taskService.submit(any(TaskSubmitRequest.class))).thenReturn("task-v1");
    }

    @Test
    void createValidatesMetadataSynchronouslyThenPersistsAndSubmitsBackgroundValidation() {
        when(remoteClient.fetchCatalog(Provider.GITHUB, "acme", "demo", "secret-token"))
                .thenReturn(new RemoteCatalog(List.of(), false));
        when(taskService.submit(any(TaskSubmitRequest.class))).thenReturn("task-create");
        ArgumentCaptor<Source> inserted = ArgumentCaptor.forClass(Source.class);
        AtomicReference<Source> saved = new AtomicReference<>();
        org.mockito.Mockito.doAnswer(i -> {
            saved.set(i.getArgument(0));
            return null;
        }).when(repository).insertSource(any(Source.class));
        when(repository.findSource(anyString())).thenAnswer(i -> Optional.ofNullable(saved.get()));
        when(repository.beginValidation(anyString(), eq(0L), anyString(), anyLong())).thenReturn(true);

        Source created = service.createSource("Demo", "https://github.com/acme/demo.git/", " secret-token ");

        verify(repository).insertSource(inserted.capture());
        assertEquals("Demo", inserted.getValue().name());
        assertEquals("https://github.com/acme/demo", inserted.getValue().repoUrl());
        assertEquals("secret-token", AesUtil.decrypt(inserted.getValue().tokenEncrypted()));
        assertFalse(inserted.getValue().tokenEncrypted().contains("secret-token"));
        assertEquals(ValidationStatus.IDLE, inserted.getValue().validationStatus());
        assertEquals(0, inserted.getValue().cachedAssetCount());
        ArgumentCaptor<TaskSubmitRequest> request = ArgumentCaptor.forClass(TaskSubmitRequest.class);
        verify(taskService).submit(request.capture());
        assertEquals(PluginStoreRefreshTaskHandler.TASK_TYPE, request.getValue().getTaskType());
        assertEquals(inserted.getValue().id(), request.getValue().getPayload().get("sourceId"));
        assertNotNull(created);
    }

    @Test
    void metadataConnectivityFailureDoesNotSaveOrSubmitTask() {
        when(remoteClient.fetchCatalog(any(), anyString(), anyString(), any()))
                .thenThrow(new PluginStoreException("访问令牌无效"));
        PluginStoreException error = assertThrows(PluginStoreException.class,
                () -> service.createSource("Demo", "https://gitee.com/acme/demo", "bad"));
        assertEquals("访问令牌无效", error.getMessage());
        verify(repository, never()).insertSource(any());
        verify(taskService, never()).submit(any(TaskSubmitRequest.class));
    }

    @Test
    void editWithBlankTokenKeepsTokenAndClearsCatalogBeforeLaunchingValidation() {
        String encrypted = AesUtil.encrypt("keep-me");
        Source old = source(ValidationStatus.READY, encrypted, 2L);
        Source launching = source(ValidationStatus.IDLE, encrypted, 2L);
        when(repository.findSource("s1")).thenReturn(Optional.of(old), Optional.of(launching));
        when(remoteClient.fetchCatalog(Provider.GITHUB, "acme", "demo", "keep-me"))
                .thenReturn(new RemoteCatalog(List.of(), false));
        when(repository.beginValidation(eq("s1"), eq(2L), anyString(), anyLong())).thenReturn(true);
        when(taskService.submit(any(TaskSubmitRequest.class))).thenReturn("task-new");

        service.updateSource("s1", "Renamed", "https://github.com/acme/demo", "  ", false);

        ArgumentCaptor<Source> updated = ArgumentCaptor.forClass(Source.class);
        verify(repository).updateSourceConfigAndClearCatalog(updated.capture(), eq(false));
        assertEquals("Renamed", updated.getValue().name());
        assertEquals(encrypted, updated.getValue().tokenEncrypted());
        assertEquals(2L, updated.getValue().repoGeneration());
        assertNull(updated.getValue().lastSuccessAt());
        assertEquals(0, updated.getValue().cachedAssetCount());
        assertEquals(0, updated.getValue().filteredCount());
        assertEquals(ValidationStatus.IDLE, updated.getValue().validationStatus());
        verify(taskService).submit(any(TaskSubmitRequest.class));
    }

    @Test
    void changingRepositoryClearsInspectionCacheAndIncrementsGeneration() {
        Source old = source(ValidationStatus.READY, null, 2L);
        Source launching = source(ValidationStatus.IDLE, null, 3L);
        when(repository.findSource("s1")).thenReturn(Optional.of(old), Optional.of(launching));
        when(remoteClient.fetchCatalog(Provider.GITEE, "other", "repo", null))
                .thenReturn(new RemoteCatalog(List.of(), false));
        when(repository.beginValidation(eq("s1"), eq(3L), anyString(), anyLong())).thenReturn(true);
        when(taskService.submit(any(TaskSubmitRequest.class))).thenReturn("task-new");

        service.updateSource("s1", null, "https://gitee.com/other/repo", null, false);

        ArgumentCaptor<Source> updated = ArgumentCaptor.forClass(Source.class);
        verify(repository).updateSourceConfigAndClearCatalog(updated.capture(), eq(true));
        assertEquals(Provider.GITEE, updated.getValue().provider());
        assertEquals(3L, updated.getValue().repoGeneration());
        assertEquals("other/repo", updated.getValue().name());
    }

    @Test
    void editConnectivityFailureKeepsOldConfigAndDoesNotClearCatalog() {
        Source old = source(ValidationStatus.READY, AesUtil.encrypt("tok"), 2L);
        when(repository.findSource("s1")).thenReturn(Optional.of(old));
        when(remoteClient.fetchCatalog(any(), anyString(), anyString(), any()))
                .thenThrow(new PluginStoreException("仓库不存在或无权访问"));
        assertThrows(PluginStoreException.class,
                () -> service.updateSource("s1", "x", "https://github.com/acme/missing", null, false));
        verify(repository, never()).updateSourceConfigAndClearCatalog(any(), anyBoolean());
        verify(repository, never()).cancelValidationForSource(anyString(), any(), anyString(), any(), anyLong());
    }

    @Test
    void refreshIsAsyncAndRejectedWhenDisabledOrAlreadyValidating() {
        when(repository.findSource("s1")).thenReturn(Optional.of(source(ValidationStatus.VALIDATING, null, 2L)));
        assertThrows(PluginStoreException.class, () -> service.refreshSource("s1"));
        assertTrue(service.requireSource("s1").validationStatus() == ValidationStatus.VALIDATING);

        Source disabled = new Source("s2", "demo", Provider.GITHUB, "https://github.com/acme/demo", "acme", "demo",
                null, false, null, null, null, 0, 0, false, false, ValidationStatus.IDLE, 0, null, 0, 0,
                null, null, 0L, List.of(), 1L, 1L);
        when(repository.findSource("s2")).thenReturn(Optional.of(disabled));
        PluginStoreException error = assertThrows(PluginStoreException.class, () -> service.refreshSource("s2"));
        assertTrue(error.getMessage().contains("已禁用"));
    }

    @Test
    void disablingCancelsActiveValidationAndDoesNotAutoValidateOnReenable() {
        Source validating = source(ValidationStatus.VALIDATING, null, 2L);
        Source disabled = new Source("s1", "demo", Provider.GITHUB, "https://github.com/acme/demo", "acme", "demo",
                null, false, null, null, null, 0, 0, false, false, ValidationStatus.CANCELLED,
                0, "已禁用插件源，校验已取消", 0, 0, null, null, 2L, List.of(), 1L, 1L);
        when(repository.findSource("s1")).thenReturn(Optional.of(validating), Optional.of(disabled));

        service.setEnabled("s1", false);

        verify(taskAdminService).cancel("task-old");
        verify(repository).cancelValidationForSource(eq("s1"), eq(ValidationStatus.CANCELLED),
                anyString(), any(), anyLong());
        verify(repository).setSourceEnabled(eq("s1"), eq(false), anyLong());
        verify(taskService, never()).submit(any(TaskSubmitRequest.class));

        service.setEnabled("s1", true);
        verify(repository).enableSource(eq("s1"), eq(false), anyLong());
        verify(taskService, never()).submit(any(TaskSubmitRequest.class));
    }

    @Test
    void deletingSourceCancelsTaskAndRepositoryDeletesConfigCatalogAndCache() {
        Source validating = source(ValidationStatus.VALIDATING, null, 2L);
        when(repository.findSource("s1")).thenReturn(Optional.of(validating));
        service.deleteSource("s1");
        verify(taskAdminService).cancel("task-old");
        verify(repository).deleteSource("s1");
    }
}
