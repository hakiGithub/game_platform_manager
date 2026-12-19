package com.gameplatform.plugin.store.model;

import com.gameplatform.plugin.store.model.PluginStoreModels.CandidateJar;
import com.gameplatform.plugin.store.model.PluginStoreModels.ExistingSnapshot;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 内存操作状态。等待确认用 CompletableFuture 唤醒同一任务线程，不占全局变更锁。
 */
public class PluginStoreOperation {

    public enum Action {
        INSTALL, UNINSTALL
    }

    public enum Status {
        PREPARING, WAITING_CONFIRMATION, APPLYING, COMPLETED, FAILED, CANCELLED
    }

    private final String id;
    private final Action action;
    private final String assetId;
    private final String targetPluginId;
    private final long createdAt;
    private final CompletableFuture<Boolean> confirmation = new CompletableFuture<>();
    private final AtomicBoolean cancelled = new AtomicBoolean(false);

    private volatile String taskId;
    private volatile Status status;
    private volatile int progress;
    private volatile String message;
    private volatile String error;
    private volatile CandidateJar candidate;
    private volatile ExistingSnapshot existing;
    private volatile String installedBy;
    private volatile long updatedAt;

    public PluginStoreOperation(String id, Action action, String assetId, String targetPluginId) {
        this.id = id;
        this.action = action;
        this.assetId = assetId;
        this.targetPluginId = targetPluginId;
        this.createdAt = System.currentTimeMillis();
        this.updatedAt = createdAt;
        this.status = action == Action.UNINSTALL ? Status.APPLYING : Status.PREPARING;
        this.message = action == Action.UNINSTALL ? "等待执行卸载" : "等待开始下载";
    }

    public String getId() {
        return id;
    }

    public Action getAction() {
        return action;
    }

    public String getAssetId() {
        return assetId;
    }

    public String getTargetPluginId() {
        return targetPluginId;
    }

    public long getCreatedAt() {
        return createdAt;
    }

    public CompletableFuture<Boolean> getConfirmation() {
        return confirmation;
    }

    public AtomicBoolean getCancelled() {
        return cancelled;
    }

    public String getTaskId() {
        return taskId;
    }

    public void setTaskId(String taskId) {
        this.taskId = taskId;
        touch();
    }

    public Status getStatus() {
        return status;
    }

    public int getProgress() {
        return progress;
    }

    public String getMessage() {
        return message;
    }

    public String getError() {
        return error;
    }

    public CandidateJar getCandidate() {
        return candidate;
    }

    public ExistingSnapshot getExisting() {
        return existing;
    }

    public String getInstalledBy() {
        return installedBy;
    }

    public long getUpdatedAt() {
        return updatedAt;
    }

    public boolean isTerminal() {
        return status == Status.COMPLETED || status == Status.FAILED || status == Status.CANCELLED;
    }

    public synchronized void update(Status newStatus, int newProgress, String newMessage) {
        this.status = newStatus;
        this.progress = Math.max(0, Math.min(100, newProgress));
        this.message = newMessage;
        touch();
    }

    public synchronized void progress(int newProgress, String newMessage) {
        this.progress = Math.max(0, Math.min(100, newProgress));
        this.message = newMessage;
        touch();
    }

    public synchronized void candidate(CandidateJar jar) {
        this.candidate = jar;
        touch();
    }

    public synchronized void waitForConfirmation(ExistingSnapshot snapshot) {
        this.existing = snapshot;
        this.status = Status.WAITING_CONFIRMATION;
        this.progress = 50;
        this.message = "下载校验完成，等待确认替换现有插件";
        touch();
    }

    public synchronized void existing(ExistingSnapshot snapshot) {
        this.existing = snapshot;
        touch();
    }

    public synchronized void complete(String newMessage) {
        this.status = Status.COMPLETED;
        this.progress = 100;
        this.error = null;
        this.message = newMessage;
        touch();
    }

    public synchronized void fail(String newError) {
        this.status = Status.FAILED;
        this.error = newError;
        this.message = newError;
        touch();
    }

    public synchronized void markCancelled(String newMessage) {
        this.status = Status.CANCELLED;
        this.error = newMessage;
        this.message = newMessage;
        touch();
    }

    public synchronized void markInstalledBy(String username) {
        this.installedBy = username;
        touch();
    }

    public void requestCancel() {
        cancelled.set(true);
        confirmation.complete(false);
    }

    private void touch() {
        this.updatedAt = System.currentTimeMillis();
    }
}
