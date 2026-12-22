package com.gameplatform.clouddrive;

import com.haki.clouddrive.core.domain.Aggregator;
import com.haki.clouddrive.sdk.CloudDriveClient;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * OpenList 聚合同步的宿主侧调度（clp-sdk 只保存 syncCron 纯数据，不内置调度器）。
 * <p>
 * 独立守护线程周期扫描 {@link Aggregator#syncCron()}：到期执行一次完整同步，
 * 成功后回写 lastSyncedAt；错过的触发合并为一次（下次只算下一次）。单条脏 cron 不阻断整轮。
 *
 * @author GamePlatform
 * @version 1.0.0
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class CloudAggregatorSyncScheduler {

    private final CloudDriveClient client;
    private final CloudAggregatorService aggregatorService;
    private final CloudDriveProperties properties;

    private final Map<String, ScheduleState> states = new ConcurrentHashMap<>();
    private ScheduledExecutorService loop;

    @PostConstruct
    public void start() {
        long interval = properties.getAggregatorSyncCheckMillis();
        if (interval <= 0) {
            log.info("[CloudDrive] OpenList 定时同步扫描已关闭（aggregator-sync-check-ms<=0）");
            return;
        }
        loop = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "cloud-aggregator-sync");
            thread.setDaemon(true);
            return thread;
        });
        loop.scheduleWithFixedDelay(this::tickSafely, interval, interval, TimeUnit.MILLISECONDS);
    }

    @PreDestroy
    public void stop() {
        if (loop != null) {
            loop.shutdownNow();
        }
    }

    private void tickSafely() {
        try {
            tick(Instant.now());
        } catch (RuntimeException e) {
            log.warn("[CloudDrive] OpenList 同步调度扫描失败: {}", e.getMessage());
        }
    }

    /** 推进一轮调度（测试可直接调用）。 */
    public void tick(Instant now) {
        List<Aggregator> aggregators;
        try {
            aggregators = client.listAggregators();
        } catch (Exception e) {
            log.warn("[CloudDrive] 读取聚合适例列表失败，跳过本轮同步调度: {}", e.getMessage());
            return;
        }
        Set<String> alive = new HashSet<>();
        for (Aggregator aggregator : aggregators) {
            String cron = aggregator.syncCron();
            if (cron == null || cron.isBlank()) {
                states.remove(aggregator.id());
                continue;
            }
            alive.add(aggregator.id());
            try {
                tickOne(aggregator, cron, now);
            } catch (Exception e) {
                // 单条脏 cron / 外部异常不阻断其他聚合实例
                log.warn("[CloudDrive] 聚合实例 [{}] 定时同步跳过: {}", aggregator.name(), e.getMessage());
            }
        }
        states.keySet().removeIf(id -> !alive.contains(id));
    }

    private void tickOne(Aggregator aggregator, String cron, Instant now) {
        ScheduleState state = states.get(aggregator.id());
        if (state == null || !cron.equals(state.cron())) {
            CronExpression parsed = CronExpression.parse(CloudAggregatorService.normalizeCron(cron));
            Instant next = nextFire(parsed, now);
            if (next == null) {
                states.remove(aggregator.id());
            } else {
                states.put(aggregator.id(), new ScheduleState(cron, next));
            }
            return;
        }
        if (now.isBefore(state.nextFire())) {
            return;
        }
        CronExpression parsed = CronExpression.parse(CloudAggregatorService.normalizeCron(cron));
        Instant next = nextFire(parsed, now);
        if (next == null) {
            return;
        }
        states.put(aggregator.id(), new ScheduleState(cron, next));
        try {
            Map<String, Object> report = aggregatorService.sync(aggregator.id(), false, "");
            aggregatorService.markSynced(aggregator.id(), now);
            log.info("[CloudDrive] 聚合实例 [{}] 定时同步完成: scanned={} created={} updated={} failed={}",
                    aggregator.name(), report.get("scanned"), report.get("created"),
                    report.get("updated"), report.get("failed"));
        } catch (Exception e) {
            log.warn("[CloudDrive] 聚合实例 [{}] 定时同步失败（下个周期重试）: {}",
                    aggregator.name(), e.getMessage());
        }
    }

    private static Instant nextFire(CronExpression expression, Instant after) {
        ZonedDateTime next = expression.next(ZonedDateTime.ofInstant(after, ZoneId.systemDefault()));
        return next == null ? null : next.toInstant();
    }

    private record ScheduleState(String cron, Instant nextFire) {
    }
}
