package com.gameplatform.clouddrive;

import com.gameplatform.common.exception.BusinessException;
import com.haki.clouddrive.core.account.OpenListSyncService.SyncReport;
import com.haki.clouddrive.core.account.OpenListSyncService.SyncResult;
import com.haki.clouddrive.core.domain.Aggregator;
import com.haki.clouddrive.sdk.CloudDriveClient;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("OpenList 聚合实例服务与定时同步")
class CloudAggregatorServiceTest {

    @Test
    @DisplayName("cron 同时接受 5 字段标准格式与 6 字段 Spring 格式")
    void normalizesCron() {
        assertThat(CloudAggregatorService.normalizeCron(null)).isNull();
        assertThat(CloudAggregatorService.normalizeCron("  ")).isNull();
        assertThat(CloudAggregatorService.normalizeCron("*/10 * * * *")).isEqualTo("0 */10 * * * *");
        assertThat(CloudAggregatorService.normalizeCron("0 */10 * * * *")).isEqualTo("0 */10 * * * *");
        assertThatThrownBy(() -> CloudAggregatorService.normalizeCron("bad cron"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("设置同步周期前校验并归一化 cron")
    void updateSyncCronPersistsNormalizedValue() {
        CloudDriveClient client = mock(CloudDriveClient.class);
        CloudAccountService accountService = mock(CloudAccountService.class);
        CloudAggregatorService service = new CloudAggregatorService(client, accountService);
        Aggregator existing = new Aggregator("agg-1", "ol", "openlist", "http://127.0.0.1:5244",
                "cipher", Instant.now(), Instant.now(), null, null);
        Aggregator updated = existing.withSyncCron("0 */5 * * * *", Instant.now());
        when(client.getAggregator("agg-1")).thenReturn(Optional.of(existing));
        when(client.updateAggregatorSyncCron("agg-1", "0 */5 * * * *")).thenReturn(updated);

        Aggregator result = service.updateSyncCron("agg-1", "*/5 * * * *");

        assertThat(result.syncCron()).isEqualTo("0 */5 * * * *");
        verify(client).updateAggregatorSyncCron("agg-1", "0 */5 * * * *");
        assertThatThrownBy(() -> service.updateSyncCron("agg-1", "not a cron"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("同步 OpenList 后把结果镜像到扩展表并返回脱敏摘要")
    void syncMirrorsReportToExtensionTable() {
        CloudDriveClient client = mock(CloudDriveClient.class);
        CloudAccountService accountService = mock(CloudAccountService.class);
        CloudAggregatorService service = new CloudAggregatorService(client, accountService);
        Aggregator existing = new Aggregator("agg-1", "ol", "openlist", "http://127.0.0.1:5244",
                "cipher", Instant.now(), Instant.now(), null, null);
        when(client.getAggregator("agg-1")).thenReturn(Optional.of(existing));
        SyncResult created = new SyncResult("/139pan", "139Yun", "work", "yun139",
                "139pan", "/139pan", "created", null, "a1", "HEALTHY", null, null, "/", "/");
        SyncReport report = new SyncReport(1, 1, 0, 0, 0, List.of(created));
        when(client.syncFromOpenList("agg-1", false, "/cloud")).thenReturn(report);

        Map<String, Object> view = service.sync("agg-1", false, "/cloud");

        assertThat(view.get("scanned")).isEqualTo(1);
        assertThat(view.get("created")).isEqualTo(1);
        assertThat(view.get("dryRun")).isEqualTo(false);
        verify(accountService).mirrorSyncReport(report, "agg-1", false);
    }

    @Test
    @DisplayName("删除仍被账号引用的聚合实例映射为业务异常")
    void deleteReferencedAggregatorFailsWithBusinessMessage() {
        CloudDriveClient client = mock(CloudDriveClient.class);
        CloudAggregatorService service = new CloudAggregatorService(client, mock(CloudAccountService.class));
        Aggregator existing = new Aggregator("agg-1", "ol", "openlist", "http://127.0.0.1:5244",
                "cipher", Instant.now(), Instant.now(), null, null);
        when(client.getAggregator("agg-1")).thenReturn(Optional.of(existing));
        org.mockito.Mockito.doThrow(new IllegalStateException("aggregator is referenced by: account:x"))
                .when(client).removeAggregator("agg-1");

        assertThatThrownBy(() -> service.delete("agg-1"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("仍被 OpenList 账号引用");
    }

    @Test
    @DisplayName("调度器按 syncCron 到期触发同步并回写同步时刻")
    void schedulerFiresWhenDue() {
        CloudDriveClient client = mock(CloudDriveClient.class);
        CloudAggregatorService service = mock(CloudAggregatorService.class);
        CloudDriveProperties props = new CloudDriveProperties();
        CloudAggregatorSyncScheduler scheduler = new CloudAggregatorSyncScheduler(client, service, props);
        Aggregator existing = new Aggregator("agg-1", "ol", "openlist", "http://127.0.0.1:5244",
                "cipher", Instant.EPOCH, Instant.EPOCH, "* * * * * *", null);
        when(client.listAggregators()).thenReturn(List.of(existing));
        when(service.sync("agg-1", false, "")).thenReturn(Map.of("scanned", 0));

        Instant t0 = Instant.parse("2026-01-01T00:00:00Z");
        scheduler.tick(t0);
        verify(service, never()).sync(anyString(), anyBoolean(), anyString());

        Instant t1 = Instant.parse("2026-01-01T00:00:02Z");
        scheduler.tick(t1);

        verify(service).sync("agg-1", false, "");
        verify(service).markSynced("agg-1", t1);
        scheduler.stop();
    }
}
