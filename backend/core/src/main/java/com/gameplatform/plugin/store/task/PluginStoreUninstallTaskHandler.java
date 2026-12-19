package com.gameplatform.plugin.store.task;

import com.gameplatform.plugin.store.PluginStoreException;
import com.gameplatform.plugin.store.service.PluginStorePackageService;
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
 * 任务中心：平台插件商店包级卸载（只删运行时/JAR/台账，保留业务数据与历史）。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PluginStoreUninstallTaskHandler implements TaskHandler {

    private final TaskHandlerRegistry registry;
    private final PluginStorePackageService packageService;

    @PostConstruct
    public void init() {
        registry.register("MAIN", PluginStorePackageService.TASK_UNINSTALL, this);
    }

    @Override
    public String getType() {
        return PluginStorePackageService.TASK_UNINSTALL;
    }

    @Override
    public String getDisplayName() {
        return "插件商店卸载";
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
        return 5L * 60 * 1000;
    }

    @Override
    public String getMutexKey(TaskPayload payload) {
        return "";
    }

    @Override
    public TaskResult execute(TaskContext context, TaskPayload payload) {
        String operationId = payload.getString("operationId");
        if (operationId == null || operationId.isBlank()) {
            return TaskResult.failure("缺少插件商店操作 ID");
        }
        try {
            packageService.executeUninstall(operationId, context);
            return TaskResult.success(Map.of("operationId", operationId), "插件包已卸载");
        } catch (PluginStoreException e) {
            throw new TaskException(e.getMessage());
        } catch (Exception e) {
            log.error("插件商店卸载任务 {} 异常", context.getTaskId(), e);
            throw new TaskException("卸载插件失败，请查看任务日志");
        }
    }

    @Override
    public String getResultSummary(TaskResult result) {
        return result == null ? null : result.getMessage();
    }
}
