package com.gameplatform.controller;

import com.gameplatform.clouddrive.CloudAggregatorService;
import com.gameplatform.common.result.Result;
import com.haki.clouddrive.core.domain.Aggregator;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * OpenList 聚合实例管理控制器（clp-sdk Aggregator，仅管理员）。
 * <p>
 * 凭证只进不出：响应 {@link AggregatorView} 不含 encryptedCredentials。
 *
 * @author GamePlatform
 * @version 1.0.0
 */
@Tag(name = "云盘聚合服务", description = "OpenList 聚合实例管理与同步（仅管理员）")
@RestController
@RequestMapping("/cloud/aggregators")
@RequiredArgsConstructor
public class CloudAggregatorController {

    private final CloudAggregatorService aggregatorService;

    @Operation(summary = "聚合实例列表（不回显管理凭证）")
    @GetMapping
    public Result<List<AggregatorView>> list() {
        return Result.success(aggregatorService.list().stream().map(AggregatorView::of).toList());
    }

    @Operation(summary = "新增聚合实例")
    @PostMapping
    public Result<AggregatorView> create(@RequestBody AggregatorDTO dto) {
        return Result.success(AggregatorView.of(aggregatorService.create(
                dto.getName(), dto.getType(), dto.getBaseUrl(), dto.getUsername(), dto.getPassword())));
    }

    @Operation(summary = "更新聚合连接（地址/管理账号密码）")
    @PutMapping("/{id}/connection")
    public Result<AggregatorView> updateConnection(@PathVariable String id,
                                                   @RequestBody AggregatorDTO dto) {
        return Result.success(AggregatorView.of(aggregatorService.updateConnection(
                id, dto.getBaseUrl(), dto.getUsername(), dto.getPassword())));
    }

    @Operation(summary = "设置定时同步周期（5/6 字段 cron，空 = 关闭）")
    @PutMapping("/{id}/sync-cron")
    public Result<AggregatorView> updateSyncCron(@PathVariable String id,
                                                 @RequestBody SyncCronDTO dto) {
        return Result.success(AggregatorView.of(
                aggregatorService.updateSyncCron(id, dto == null ? null : dto.getSyncCron())));
    }

    @Operation(summary = "删除聚合实例（仍被 openlist 账号引用时拒绝）")
    @DeleteMapping("/{id}")
    public Result<Void> delete(@PathVariable String id) {
        aggregatorService.delete(id);
        return Result.success(null);
    }

    @Operation(summary = "从 OpenList 同步存储为直连账号与挂载", description = "dryRun=true 只预览将执行动作")
    @PostMapping("/{id}/sync")
    public Result<Map<String, Object>> sync(@PathVariable String id,
                                            @RequestParam(defaultValue = "false") boolean dryRun,
                                            @RequestParam(required = false) String mountPrefix) {
        return Result.success(aggregatorService.sync(id, dryRun, mountPrefix));
    }

    @Operation(summary = "可同步的 OpenList 驱动 → Provider 映射")
    @GetMapping("/syncable-drivers")
    public Result<Map<String, String>> syncableDrivers() {
        return Result.success(aggregatorService.syncableDrivers());
    }

    /** 聚合实例脱敏视图（不含 management credentials）。 */
    public record AggregatorView(String id, String name, String type, String baseUrl,
                                 String syncCron, String lastSyncedAt,
                                 String createdAt, String updatedAt) {
        static AggregatorView of(Aggregator aggregator) {
            return new AggregatorView(aggregator.id(), aggregator.name(), aggregator.type(),
                    aggregator.baseUrl(), aggregator.syncCron(),
                    aggregator.lastSyncedAt() == null ? null : aggregator.lastSyncedAt().toString(),
                    aggregator.createdAt() == null ? null : aggregator.createdAt().toString(),
                    aggregator.updatedAt() == null ? null : aggregator.updatedAt().toString());
        }
    }

    @Data
    public static class AggregatorDTO {
        private String name;
        private String type;
        private String baseUrl;
        private String username;
        private String password;
    }

    @Data
    public static class SyncCronDTO {
        private String syncCron;
    }
}
