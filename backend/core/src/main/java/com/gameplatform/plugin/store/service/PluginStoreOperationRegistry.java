package com.gameplatform.plugin.store.service;

import com.gameplatform.plugin.store.PluginStoreException;
import com.gameplatform.plugin.store.model.PluginStoreOperation;
import org.springframework.stereotype.Component;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 内存操作台账；进程重启即清空，持久任务由任务中心崩溃恢复标记失败。
 */
@Component
public class PluginStoreOperationRegistry {

    private static final int MAX_OPERATIONS = 100;
    private final Map<String, PluginStoreOperation> operations = new ConcurrentHashMap<>();

    public synchronized PluginStoreOperation createInstall(String assetId, String expectedFingerprint) {
        PluginStoreOperation existing = findActiveInstall(assetId);
        if (existing != null) {
            return existing;
        }
        return add(new PluginStoreOperation(UUID.randomUUID().toString(), PluginStoreOperation.Action.INSTALL,
                assetId, null, expectedFingerprint));
    }

    public synchronized PluginStoreOperation createUninstall(String pluginId) {
        PluginStoreOperation existing = findActiveUninstall(pluginId);
        if (existing != null) {
            return existing;
        }
        return add(new PluginStoreOperation(UUID.randomUUID().toString(), PluginStoreOperation.Action.UNINSTALL,
                null, pluginId, null));
    }

    public PluginStoreOperation get(String id) {
        return operations.get(id);
    }

    public PluginStoreOperation require(String id) {
        PluginStoreOperation op = operations.get(id);
        if (op == null) {
            throw new PluginStoreException("插件商店操作不存在或已过期，请重新发起");
        }
        return op;
    }

    public List<PluginStoreOperation> active() {
        return operations.values().stream()
                .filter(op -> !op.isTerminal())
                .sorted(Comparator.comparingLong(PluginStoreOperation::getCreatedAt))
                .toList();
    }

    public void attachTask(String operationId, String taskId) {
        require(operationId).setTaskId(taskId);
    }

    public PluginStoreOperation findActiveInstall(String assetId) {
        return operations.values().stream()
                .filter(op -> op.getAction() == PluginStoreOperation.Action.INSTALL
                        && assetId.equals(op.getAssetId()) && !op.isTerminal())
                .findFirst().orElse(null);
    }

    public PluginStoreOperation findActiveUninstall(String pluginId) {
        return operations.values().stream()
                .filter(op -> op.getAction() == PluginStoreOperation.Action.UNINSTALL
                        && pluginId.equals(op.getTargetPluginId()) && !op.isTerminal())
                .findFirst().orElse(null);
    }

    private PluginStoreOperation add(PluginStoreOperation operation) {
        operations.put(operation.getId(), operation);
        trim();
        return operation;
    }

    private void trim() {
        if (operations.size() <= MAX_OPERATIONS) {
            return;
        }
        operations.values().stream()
                .filter(PluginStoreOperation::isTerminal)
                .sorted(Comparator.comparingLong(PluginStoreOperation::getUpdatedAt))
                .limit(operations.size() - MAX_OPERATIONS)
                .forEach(op -> operations.remove(op.getId()));
    }
}
