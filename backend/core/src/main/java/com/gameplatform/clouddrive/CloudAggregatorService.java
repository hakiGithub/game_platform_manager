package com.gameplatform.clouddrive;

import com.gameplatform.common.exception.BusinessException;
import com.haki.clouddrive.core.account.OpenListSyncService;
import com.haki.clouddrive.core.account.OpenListSyncService.SyncReport;
import com.haki.clouddrive.core.domain.Aggregator;
import com.haki.clouddrive.sdk.CloudDriveClient;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * OpenList 聚合实例管理（clp-sdk Aggregator/OpenListSync，ADR-0024 2026-12-21 增补）。
 * <p>
 * 聚合实例的管理凭证只由 SDK 持久化；REST 视图永不回显凭证。
 * 从 OpenList 同步出的账号在平台扩展表只建展示镜像（来源 {@code OPENLIST_SYNC}），
 * 凭证事实源仍在 OpenList 侧。
 *
 * @author GamePlatform
 * @version 1.0.0
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CloudAggregatorService {

    private final CloudDriveClient client;
    private final CloudAccountService accountService;

    public List<Aggregator> list() {
        try {
            return client.listAggregators();
        } catch (Exception e) {
            throw new BusinessException("读取 OpenList 聚合实例失败: " + e.getMessage());
        }
    }

    public Aggregator get(String id) {
        try {
            return client.getAggregator(id)
                    .orElseThrow(() -> new BusinessException("OpenList 聚合实例不存在: " + id));
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            throw new BusinessException("读取 OpenList 聚合实例失败: " + e.getMessage());
        }
    }

    public Aggregator create(String name, String type, String baseUrl, String username, String password) {
        requireText(name, "聚合名称");
        requireText(type, "聚合类型");
        requireText(baseUrl, "聚合地址");
        try {
            return client.addAggregator(name.trim(), type.trim(), baseUrl.trim(), username, password);
        } catch (Exception e) {
            throw new BusinessException("新增 OpenList 聚合实例失败: " + e.getMessage());
        }
    }

    public Aggregator updateConnection(String id, String baseUrl, String username, String password) {
        requireText(baseUrl, "聚合地址");
        get(id);
        try {
            return client.updateAggregatorConnection(id, baseUrl.trim(), username, password);
        } catch (Exception e) {
            throw new BusinessException("更新 OpenList 聚合连接失败: " + e.getMessage());
        }
    }

    /**
     * 设置凭证同步周期（支持 5 字段标准 cron 或 6 字段 Spring cron；空 = 关闭定时同步）。
     */
    public Aggregator updateSyncCron(String id, String syncCron) {
        String normalized = normalizeCron(syncCron);
        get(id);
        try {
            return client.updateAggregatorSyncCron(id, normalized);
        } catch (Exception e) {
            throw new BusinessException("更新同步周期失败: " + e.getMessage());
        }
    }

    public void markSynced(String id, Instant when) {
        try {
            client.markAggregatorSynced(id, when);
        } catch (Exception e) {
            log.warn("[CloudDrive] 回写聚合实例 [{}] 同步时间失败: {}", id, e.getMessage());
        }
    }

    public void delete(String id) {
        get(id);
        try {
            client.removeAggregator(id);
        } catch (IllegalStateException e) {
            throw new BusinessException("聚合实例仍被 OpenList 账号引用，请先删除相关账号: " + e.getMessage());
        } catch (Exception e) {
            throw new BusinessException("删除 OpenList 聚合实例失败: " + e.getMessage());
        }
    }

    /**
     * 扫描 OpenList 存储并同步为本平台直连账号 + 挂载；同步结果镜像到扩展表。
     * dryRun=true 只返回将执行的动作，不写 SDK 也不写扩展表。
     */
    public Map<String, Object> sync(String id, boolean dryRun, String mountPrefix) {
        get(id);
        try {
            SyncReport report = client.syncFromOpenList(id, dryRun, mountPrefix);
            accountService.mirrorSyncReport(report, id, dryRun);
            Map<String, Object> view = new LinkedHashMap<>(report.toView());
            view.put("dryRun", dryRun);
            log.info("[CloudDrive] OpenList 同步 aggregator={} dryRun={} -> scanned={} created={} updated={} "
                            + "skipped={} failed={}",
                    id, dryRun, report.scanned(), report.created(), report.updated(),
                    report.skipped(), report.failed());
            return view;
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            throw new BusinessException("OpenList 同步失败: " + e.getMessage());
        }
    }

    public Map<String, String> syncableDrivers() {
        return OpenListSyncService.supportedDrivers();
    }

    /**
     * 归一化并校验 cron：空/空白返回 null（关闭定时）；5 字段补秒位，6 字段保持原样。
     *
     * @throws IllegalArgumentException cron 非法（由全局异常处理映射为 400）
     */
    public static String normalizeCron(String cron) {
        if (cron == null || cron.isBlank()) {
            return null;
        }
        String trimmed = cron.trim();
        String[] fields = trimmed.split("\\s+");
        if (fields.length == 5) {
            trimmed = "0 " + trimmed;
        } else if (fields.length != 6) {
            throw new IllegalArgumentException("cron 必须为 5 字段（分 时 日 月 周）或 6 字段（秒 分 时 日 月 周）");
        }
        CronExpression.parse(trimmed);
        return trimmed;
    }

    private static void requireText(String value, String label) {
        if (value == null || value.isBlank()) {
            throw new BusinessException(label + "不能为空");
        }
    }
}
