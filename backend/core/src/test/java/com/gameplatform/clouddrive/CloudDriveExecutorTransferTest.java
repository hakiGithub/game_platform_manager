package com.gameplatform.clouddrive;

import com.gameplatform.clouddrive.extension.CloudAccountResource;
import com.gameplatform.clouddrive.extension.CloudAccountSpec;
import com.haki.clouddrive.core.domain.JobRecord;
import com.haki.clouddrive.core.domain.JobSource;
import com.haki.clouddrive.core.domain.JobStatus;
import com.haki.clouddrive.core.domain.JobType;
import com.haki.clouddrive.core.domain.TransferRule;
import com.haki.clouddrive.core.model.CloudObject;
import com.haki.clouddrive.core.model.ListOptions;
import com.haki.clouddrive.core.model.ListResult;
import com.haki.clouddrive.core.model.MkdirResult;
import com.haki.clouddrive.core.model.ShareLink;
import com.haki.clouddrive.core.model.ShareSession;
import com.haki.clouddrive.core.mount.MountFileService;
import com.haki.clouddrive.core.provider.Provider;
import com.haki.clouddrive.core.provider.ProviderDescriptor;
import com.haki.clouddrive.core.provider.ShareTransferCapability;
import com.haki.clouddrive.core.transfer.TransferRequest;
import com.haki.clouddrive.sdk.CloudDriveClient;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("CloudDriveExecutor 转存请求")
class CloudDriveExecutorTransferTest {

    @Test
    @DisplayName("passcode 原样透传到 SDK TransferRequest，并轮询到完成")
    void passesPasscodeAndPollsToCompletion() {
        CloudAccountService accountService = mock(CloudAccountService.class);
        CloudDriveClient client = mock(CloudDriveClient.class);
        CloudDriveProperties properties = new CloudDriveProperties();
        CloudDriveExecutor executor = new CloudDriveExecutor(accountService, client, properties);

        CloudAccountResource account = new CloudAccountResource();
        account.setName("cloud189-main");
        CloudAccountSpec spec = new CloudAccountSpec();
        spec.setProviderType("cloud189");
        account.setSpec(spec);
        when(accountService.get("cloud189-main")).thenReturn(Optional.of(account));
        when(accountService.mountPath(account)).thenReturn("/cloud189/cloud189-main");
        when(client.submitTransfer(any())).thenReturn("job-1");
        when(client.getJob("job-1")).thenReturn(Optional.of(completedJob()));

        List<String> result = executor.transfer("cloud189-main",
                "https://cloud.189.cn/t/example", "abcd",
                "/maps/orange-807", java.time.Duration.ofSeconds(5), "test-plugin");

        ArgumentCaptor<TransferRequest> request = ArgumentCaptor.forClass(TransferRequest.class);
        verify(client).submitTransfer(request.capture());
        assertThat(request.getValue().shareUrl()).isEqualTo("https://cloud.189.cn/t/example");
        assertThat(request.getValue().passcode()).isEqualTo("abcd");
        assertThat(request.getValue().targetMountPath()).isEqualTo("/cloud189/cloud189-main/maps/orange-807");
        assertThat(result).containsExactly("/maps/orange-807/map.vpk");
    }

    @Test
    @DisplayName("空白 passcode 归一化后交由 SDK 处理")
    void normalizesBlankPasscode() {
        CloudAccountService accountService = mock(CloudAccountService.class);
        CloudDriveClient client = mock(CloudDriveClient.class);
        CloudDriveExecutor executor = new CloudDriveExecutor(accountService, client, new CloudDriveProperties());

        CloudAccountResource account = new CloudAccountResource();
        account.setName("quark-main");
        CloudAccountSpec spec = new CloudAccountSpec();
        spec.setProviderType("quark");
        account.setSpec(spec);
        when(accountService.get("quark-main")).thenReturn(Optional.of(account));
        when(accountService.mountPath(account)).thenReturn("/quark/quark-main");
        when(client.submitTransfer(any())).thenReturn("job-2");
        when(client.getJob("job-2")).thenReturn(Optional.of(completedJob()));

        executor.transfer("quark-main", "https://pan.quark.cn/s/example", "  ",
                "/maps/share-test", java.time.Duration.ofSeconds(5), "test-plugin");

        ArgumentCaptor<TransferRequest> request = ArgumentCaptor.forClass(TransferRequest.class);
        verify(client).submitTransfer(request.capture());
        // SDK 的 TransferRequest 构造器把 null 规范化为空串，空提取码以 SDK 契约表示。
        assertThat(request.getValue().passcode()).isEmpty();
    }

    @Test
    @DisplayName("超时抛出含 jobId 的异常，不承诺远端取消")
    void timeoutReportsJobMayContinue() {
        CloudAccountService accountService = mock(CloudAccountService.class);
        CloudDriveClient client = mock(CloudDriveClient.class);
        CloudDriveExecutor executor = new CloudDriveExecutor(accountService, client, new CloudDriveProperties());

        CloudAccountResource account = new CloudAccountResource();
        account.setName("cloud189-main");
        CloudAccountSpec spec = new CloudAccountSpec();
        spec.setProviderType("cloud189");
        account.setSpec(spec);
        when(accountService.get("cloud189-main")).thenReturn(Optional.of(account));
        when(accountService.mountPath(account)).thenReturn("/cloud189/cloud189-main");
        when(client.submitTransfer(any())).thenReturn("job-timeout");
        when(client.getJob("job-timeout")).thenReturn(Optional.of(runningJob()));

        assertThatThrownBy(() -> executor.transfer("cloud189-main",
                "https://cloud.189.cn/t/example", null,
                "/maps/orange-807", java.time.Duration.ZERO, "test-plugin"))
                .isInstanceOf(com.gameplatform.common.exception.BusinessException.class)
                .hasMessageContaining("jobId=job-timeout")
                .hasMessageContaining("底层作业仍在后台执行")
                .hasMessageNotContaining("已取消");
    }

    @Test
    @DisplayName("带规则与选择范围的转存透传到 TransferRequest")
    void passesRuleAndSelection() {
        CloudAccountService accountService = mock(CloudAccountService.class);
        CloudDriveClient client = mock(CloudDriveClient.class);
        CloudDriveExecutor executor = new CloudDriveExecutor(accountService, client, new CloudDriveProperties());

        CloudAccountResource account = accountWithProvider("yun139-main", "yun139");
        when(accountService.get("yun139-main")).thenReturn(Optional.of(account));
        when(accountService.mountPath(account)).thenReturn("/yun139/yun139-main");
        when(client.submitTransfer(any())).thenReturn("job-opt");
        when(client.getJob("job-opt")).thenReturn(Optional.of(completedJob()));

        var options = new com.gameplatform.plugin.service.CloudDriveService.CloudTransferOptions(
                ".*\\.mp4", "s\\1", List.of("/剧集/第01集.mp4"), List.of(), 2, 1024L);
        executor.transfer("yun139-main", "https://yun.139.com/shareweb/#/w/i/abc", "ab12",
                "/maps/season", options, java.time.Duration.ofSeconds(5), "test-plugin");

        ArgumentCaptor<TransferRequest> captor = ArgumentCaptor.forClass(TransferRequest.class);
        verify(client).submitTransfer(captor.capture());
        TransferRequest request = captor.getValue();
        assertThat(request.targetMountPath()).isEqualTo("/yun139/yun139-main/maps/season");
        assertThat(request.passcode()).isEqualTo("ab12");
        assertThat(request.rule()).isEqualTo(new TransferRule(".*\\.mp4", "s\\1"));
        assertThat(request.selection().includePaths()).containsExactly("/剧集/第01集.mp4");
        assertThat(request.selection().maxFiles()).isEqualTo(2);
        assertThat(request.selection().maxBytes()).isEqualTo(1024L);
    }

    @Test
    @DisplayName("只读分享预览按游标与层级遍历，且遇到条目上限时显式标记不完整")
    @SuppressWarnings("unchecked")
    void previewShareTraversesAndReportsTruncation() throws Exception {
        CloudAccountService accountService = mock(CloudAccountService.class);
        CloudDriveClient client = mock(CloudDriveClient.class);
        CloudDriveExecutor executor = new CloudDriveExecutor(accountService, client, new CloudDriveProperties());
        CloudAccountResource account = accountWithProvider("quark-main", "quark");
        when(accountService.get("quark-main")).thenReturn(Optional.of(account));
        when(accountService.mountPath(account)).thenReturn("/quark/quark-main");

        Provider provider = mock(Provider.class, org.mockito.Mockito.withSettings()
                .extraInterfaces(ShareTransferCapability.class));
        when(provider.descriptor()).thenReturn(new ProviderDescriptor("夸克", Set.of("quark"), null));
        when(client.openShareProvider("/quark/quark-main/")).thenReturn(provider);
        ShareTransferCapability capability = (ShareTransferCapability) provider;
        when(capability.openShare(new ShareLink("https://pan.quark.cn/s/abc", "1234")))
                .thenReturn(mock(ShareSession.class));
        when(capability.listShare(any(), any(), any(ListOptions.class)))
                .thenReturn(ListResult.complete(List.of(
                        CloudObject.directory("d1", "Season 1", "/Season 1"),
                        CloudObject.file("f1", "E01.mp4", 100L, Instant.EPOCH, "/E01.mp4"),
                        CloudObject.file("f2", "E02.mp4", 200L, Instant.EPOCH, "/E02.mp4"))));

        var preview = executor.previewShare("quark-main", "https://pan.quark.cn/s/abc",
                "1234", 2, 1, "test-plugin");

        assertThat(preview.items()).hasSize(2);
        assertThat(preview.fileCount()).isEqualTo(1);
        assertThat(preview.directoryCount()).isEqualTo(1);
        assertThat(preview.totalBytes()).isEqualTo(100L);
        assertThat(preview.itemLimitReached()).isTrue();
        assertThat(preview.countsComplete()).isFalse();
        verify(provider).close();
        // 不应发出任何写操作（只读预览）
        verify(client, org.mockito.Mockito.never()).submitTransfer(any());
        verify(client, org.mockito.Mockito.never()).mkdir(anyString());
        verify(client, org.mockito.Mockito.never()).remove(anyString());
    }

    @Test
    @DisplayName("文件整理原语透传并换算回挂载内相对路径")
    void fileOperationsMapUnifiedPathsBackToRelative() throws Exception {
        CloudAccountService accountService = mock(CloudAccountService.class);
        CloudDriveClient client = mock(CloudDriveClient.class);
        CloudDriveExecutor executor = new CloudDriveExecutor(accountService, client, new CloudDriveProperties());
        CloudAccountResource account = accountWithProvider("quark-main", "quark");
        when(accountService.get("quark-main")).thenReturn(Optional.of(account));
        when(accountService.mountPath(account)).thenReturn("/quark/quark-main");

        when(client.mkdir("/quark/quark-main/maps/new")).thenReturn(new MkdirResult("/maps/new", "new", true));
        when(client.rename(eq("/quark/quark-main/maps/a.vpk"), eq("b.vpk")))
                .thenReturn(new MountFileService.RenameOutcome("m1", "/quark/quark-main",
                        "/quark/quark-main/maps/a.vpk", "/quark/quark-main/maps/b.vpk"));
        when(client.move(eq("/quark/quark-main/maps/b.vpk"), eq("/quark/quark-main/archive")))
                .thenReturn(new MountFileService.MoveOutcome("m1", "/quark/quark-main",
                        "/quark/quark-main/maps/b.vpk", "/quark/quark-main/archive/b.vpk"));

        var mkdir = executor.mkdir("quark-main", "/maps/new", "test-plugin");
        var rename = executor.rename("quark-main", "/maps/a.vpk", "b.vpk", "test-plugin");
        var move = executor.move("quark-main", "/maps/b.vpk", "/archive", "test-plugin");
        executor.remove("quark-main", "/maps/old.vpk", "test-plugin");

        assertThat(mkdir).isEqualTo(new com.gameplatform.plugin.service.CloudDriveService.CloudMkdirResult(
                "/maps/new", "new", true));
        assertThat(rename.fromPath()).isEqualTo("/maps/a.vpk");
        assertThat(rename.toPath()).isEqualTo("/maps/b.vpk");
        assertThat(move.fromPath()).isEqualTo("/maps/b.vpk");
        assertThat(move.toPath()).isEqualTo("/archive/b.vpk");
        verify(client).remove("/quark/quark-main/maps/old.vpk");
    }

    private static CloudAccountResource accountWithProvider(String name, String providerType) {
        CloudAccountResource account = new CloudAccountResource();
        account.setName(name);
        CloudAccountSpec spec = new CloudAccountSpec();
        spec.setProviderType(providerType);
        account.setSpec(spec);
        return account;
    }

    private static JobRecord completedJob() {
        Instant now = Instant.now();
        return new JobRecord("job", JobType.TRANSFER, JobStatus.COMPLETED, "done", "ok",
                null, List.of("/maps/orange-807/map.vpk"), now, now, JobSource.MANUAL, null,
                "/cloud189/cloud189-main/maps/orange-807", null);
    }

    private static JobRecord runningJob() {
        Instant now = Instant.now();
        return new JobRecord("job-timeout", JobType.TRANSFER, JobStatus.RUNNING, "POLL", "running",
                null, List.of(), now, null, JobSource.MANUAL, null,
                "/cloud189/cloud189-main/maps/orange-807", null);
    }
}
