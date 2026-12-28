package com.gameplatform.plugin.store.task;

import com.gameplatform.plugin.store.PluginStoreException;
import com.gameplatform.plugin.store.model.PluginStoreOperation;
import com.gameplatform.plugin.store.service.PluginStoreOperationRegistry;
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
 * 任务中心：平台插件商店安装/替换。下载并发，运行时变更由 PackageService 全局锁串行。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PluginStoreInstallTaskHandler implements TaskHandler {

    private final TaskHandlerRegistry registry;
    private final PluginStorePackageService packageService;
    private final PluginStoreOperationRegistry operationRegistry;

    @PostConstruct
    public void init() {
        registry.register("MAIN", PluginStorePackageService.TASK_INSTALL, this);
    }

    @Override
    public String getType() {
        return PluginStorePackageService.TASK_INSTALL;
    }

    @Override
    public String getDisplayName() {
        return "插件商店安装";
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
        return 30L * 60 * 1000;
    }

    @Override
    public String getMutexKey(TaskPayload payload) {
        // 下载不占全局变更锁；需要串行的短临界区由 PackageService 的 ReentrantLock 负责
        return "";
    }

    @Override
    public TaskResult execute(TaskContext context, TaskPayload payload) {
        String operationId = payload.getString("operationId");
        if (operationId == null || operationId.isBlank()) {
            return TaskResult.failure("缺少插件商店操作 ID");
        }
        try {
            packageService.executeInstall(operationId, context);
            PluginStoreOperation op = operationRegistry.get(operationId);
            return TaskResult.success(Map.of("operationId", operationId, "pluginId", op.getCandidate().pluginId(),
                    "version", op.getCandidate().version()), op.getMessage());
        } catch (PluginStoreException e) {
            // TaskService 对正常返回的 TaskResult 一律标 COMPLETED；失败必须抛出异常才会落 FAILED。
            throw new TaskException(e.getMessage());
        } catch (Exception e) {
            log.error("插件商店安装任务 {} 异常", context.getTaskId(), e);
            throw new TaskException("安装插件失败，请查看任务日志");
        }
    }

    @Override
    public String getResultSummary(TaskResult result) {
        if (result == null) {
            return null;
        }
        return result.isSuccess() ? result.getMessage() : result.getMessage();
    }
}
