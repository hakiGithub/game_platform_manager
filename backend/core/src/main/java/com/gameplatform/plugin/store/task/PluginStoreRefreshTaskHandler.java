package com.gameplatform.plugin.store.task;

import com.gameplatform.plugin.store.PluginStoreException;
import com.gameplatform.plugin.store.service.PluginStoreCatalogValidationService;
import com.gameplatform.plugin.task.TaskContext;
import com.gameplatform.plugin.task.TaskHandler;
import com.gameplatform.plugin.task.TaskPayload;
import com.gameplatform.plugin.task.TaskResult;
import com.gameplatform.task.TaskHandlerRegistry;
import com.gameplatform.task.exception.TaskException;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * 任务中心：平台插件商店目录校验。只替换静态校验通过的有效平台插件包目录（ADR-0039）。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PluginStoreRefreshTaskHandler implements TaskHandler {

    public static final String TASK_TYPE = "plugin-store-refresh";

    private final TaskHandlerRegistry registry;
    private final PluginStoreCatalogValidationService validationService;

    @PostConstruct
    public void init() {
        registry.register("MAIN", TASK_TYPE, this);
    }

    @Override
    public String getType() {
        return TASK_TYPE;
    }

    @Override
    public String getDisplayName() {
        return "插件商店目录校验";
    }

    @Override
    public boolean isRetryable() {
        return false;
    }

    @Override
    public int getMaxRetryCount() {
        return 0;
    }

    @Override
    public long getDefaultTimeoutMs() {
        return 60L * 60 * 1000;
    }

    @Override
    public String getMutexKey(TaskPayload payload) {
        // 同源互斥由源状态与 runId 条件提交保证；不同源可各自最多 2 并发校验
        return "plugin-store-refresh:" + payload.getString("sourceId", "");
    }

    @Override
    public TaskResult execute(TaskContext context, TaskPayload payload) {
        String sourceId = payload.getString("sourceId");
        String runId = payload.getString("runId");
        Long repoGeneration = payload.getLong("repoGeneration");
        if (sourceId == null || runId == null || repoGeneration == null) {
            throw new TaskException("目录校验任务缺少来源标识");
        }
        try {
            validationService.validateSource(sourceId, repoGeneration, runId, context);
            String summary = context.isCancelled() ? "目录校验已取消，保留上次有效目录" : "目录校验完成";
            return TaskResult.success(Map.of("sourceId", sourceId, "runId", runId), summary);
        } catch (PluginStoreException e) {
            if (context.isCancelled()) {
                return TaskResult.success(Map.of("sourceId", sourceId), "目录校验已取消，保留上次有效目录");
            }
            throw new TaskException(e.getMessage());
        } catch (Exception e) {
            log.error("插件商店目录校验任务 {} 异常", context.getTaskId(), e);
            if (context.isCancelled()) {
                return TaskResult.success(Map.of("sourceId", sourceId), "目录校验已取消，保留上次有效目录");
            }
            throw new TaskException("目录校验发生内部异常，请稍后重试");
        }
    }

    @Override
    public String getResultSummary(TaskResult result) {
        return result == null ? null : result.getMessage();
    }
}
