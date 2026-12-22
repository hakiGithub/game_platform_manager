package com.gameplatform.clouddrive;

import com.gameplatform.clouddrive.extension.CloudAccountResource;
import com.gameplatform.common.exception.BusinessException;
import com.haki.clouddrive.core.domain.JobRecord;
import com.haki.clouddrive.core.domain.TransferRule;
import com.haki.clouddrive.core.model.CloudObject;
import com.haki.clouddrive.core.model.LinkOptions;
import com.haki.clouddrive.core.model.LinkResolution;
import com.haki.clouddrive.core.model.ListOptions;
import com.haki.clouddrive.core.model.ListResult;
import com.haki.clouddrive.core.model.MkdirResult;
import com.haki.clouddrive.core.model.ShareLink;
import com.haki.clouddrive.core.model.ShareSession;
import com.haki.clouddrive.core.provider.Capabilities;
import com.haki.clouddrive.core.provider.Provider;
import com.haki.clouddrive.core.provider.ShareTransferCapability;
import com.haki.clouddrive.core.transfer.TransferRequest;
import com.haki.clouddrive.core.transfer.TransferSelection;
import com.haki.clouddrive.sdk.CloudDriveClient;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.OutputStream;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Optional;

/**
 * 云盘宿主能力执行器（ADR-0024）：传输层实现，账号按 name 寻址。
 * 调用方标识（插件 ID 或 main-app）统一写入日志审计。
 *
 * @author GamePlatform
 * @version 1.0.0
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CloudDriveExecutor {

    private static final long POLL_INTERVAL_MS = 500L;

    private final CloudAccountService accountService;
    private final CloudDriveClient client;
    private final CloudDriveProperties properties;

    public List<com.gameplatform.plugin.service.CloudDriveService.CloudFileInfo> list(
            String accountName, String path, boolean refresh, String caller) {
        ListResult page;
        try {
            page = client.list(unifiedPath(accountName, path), refresh);
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            throw new BusinessException("列目录失败: " + e.getMessage());
        }
        log.info("[CloudDrive][{}] list account={} path={} refresh={} -> {} 项",
                caller, accountName, path, refresh, page.items().size());
        return page.items().stream()
                .map(this::toFileInfo)
                .toList();
    }

    public com.gameplatform.plugin.service.CloudDriveService.CloudLink link(
            String accountName, String path, String caller) {
        LinkResolution resolution;
        try {
            resolution = client.link(unifiedPath(accountName, path), LinkOptions.forApi());
        } catch (Exception e) {
            throw new BusinessException("直链解析失败: " + e.getMessage());
        }
        if (resolution instanceof LinkResolution.Available available) {
            log.info("[CloudDrive][{}] link account={} path={}", caller, accountName, path);
            return new com.gameplatform.plugin.service.CloudDriveService.CloudLink(
                    available.url(),
                    available.headers(),
                    available.expiresAt() == null ? null : available.expiresAt().toEpochMilli());
        }
        LinkResolution.Unavailable unavailable = (LinkResolution.Unavailable) resolution;
        throw new BusinessException("直链不可用: " + unavailable.reason()
                + (unavailable.retryable() ? "（可重试）" : ""));
    }

    public long download(String accountName, String path, OutputStream target, String caller) {
        try {
            long bytes = client.download(unifiedPath(accountName, path), target);
            log.info("[CloudDrive][{}] download account={} path={} -> {} bytes", caller, accountName, path, bytes);
            return bytes;
        } catch (Exception e) {
            throw new BusinessException("下载失败: " + e.getMessage());
        }
    }

    /**
     * 同步转存（ADR-0024/0025）：submitTransfer + 轮询到终态；超时抛错并附 jobId。
     * SDK 无取消作业 API，超时后底层作业继续后台执行。
     */
    public List<String> transfer(String accountName, String shareUrl, String passcode,
                                 String targetPath, Duration timeout, String caller) {
        return transfer(accountName, shareUrl, passcode, targetPath, null, timeout, caller);
    }

    /**
     * 带规则/选择范围的同步转存（clp-sdk TransferRule + TransferSelection）。
     */
    public List<String> transfer(String accountName, String shareUrl, String passcode,
                                 String targetPath, com.gameplatform.plugin.service.CloudDriveService.CloudTransferOptions options,
                                 Duration timeout, String caller) {
        TransferRule rule;
        TransferSelection selection;
        try {
            rule = ruleOf(options);
            selection = selectionOf(options);
        } catch (IllegalArgumentException e) {
            throw new BusinessException("转存选项无效: " + e.getMessage());
        }
        return doTransfer(accountName, shareUrl, passcode, targetPath, rule, selection, timeout, caller);
    }

    private List<String> doTransfer(String accountName, String shareUrl, String passcode,
                                    String targetPath, TransferRule rule, TransferSelection selection,
                                    Duration timeout, String caller) {
        Duration effectiveTimeout = timeout == null
                ? Duration.ofMillis(properties.getTransferTimeoutMillis())
                : timeout;
        String target = unifiedPath(accountName, targetPath);
        String code = (passcode == null || passcode.isBlank()) ? null : passcode;

        String jobId;
        try {
            jobId = client.submitTransfer(new TransferRequest(shareUrl, code, target, rule, selection));
        } catch (Exception e) {
            throw new BusinessException("提交转存失败: " + e.getMessage());
        }
        log.info("[CloudDrive][{}] transfer account={} share={} -> {} jobId={}",
                caller, accountName, shareUrl, target, jobId);

        long deadline = System.currentTimeMillis() + effectiveTimeout.toMillis();
        while (System.currentTimeMillis() < deadline) {
            Optional<JobRecord> job = client.getJob(jobId);
            if (job.isPresent()) {
                JobRecord record = job.get();
                switch (record.status()) {
                    case COMPLETED -> {
                        List<String> result = record.resultFiles() == null ? List.of() : record.resultFiles();
                        log.info("[CloudDrive][{}] transfer jobId={} 完成，产物 {} 项", caller, jobId, result.size());
                        return result;
                    }
                    case FAILED -> throw new BusinessException("转存失败: "
                            + (record.message() == null ? record.failureKind() : record.message()));
                    default -> { /* RUNNING：继续轮询 */ }
                }
            }
            try {
                Thread.sleep(POLL_INTERVAL_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new BusinessException("转存等待被中断: jobId=" + jobId);
            }
        }
        throw new BusinessException("转存超时（" + effectiveTimeout.toSeconds() + "s），jobId="
                + jobId + "；底层作业仍在后台执行，可稍后重试");
    }

    /**
     * 只读预览分享内容（clp-sdk openShareProvider + ShareTransferCapability）：
     * 只调用 openShare/listShare，不提交转存、不创建/修改任何文件。
     */
    public com.gameplatform.plugin.service.CloudDriveService.CloudSharePreview previewShare(
            String accountName, String shareUrl, String passcode, int maxItems, int maxDepth,
            String caller) {
        if (shareUrl == null || shareUrl.isBlank()) {
            throw new BusinessException("分享链接不能为空");
        }
        int itemLimit = Math.max(1, Math.min(maxItems, 5_000));
        int depthLimit = Math.max(0, Math.min(maxDepth, 10));
        String mountBase = unifiedPath(accountName, "/");

        List<com.gameplatform.plugin.service.CloudDriveService.CloudShareItem> items = new ArrayList<>();
        int fileCount = 0;
        int directoryCount = 0;
        long totalBytes = 0;
        boolean itemLimitReached = false;
        boolean depthLimitReached = false;
        boolean countsComplete = true;

        try (Provider provider = client.openShareProvider(mountBase)) {
            ShareTransferCapability capability = Capabilities.find(provider, ShareTransferCapability.class)
                    .orElseThrow(() -> new BusinessException(
                            "当前云盘不支持分享预览: " + provider.descriptor().displayName()));
            ShareSession session = capability.openShare(new ShareLink(shareUrl.trim(), passcode));

            Deque<PreviewDirectory> queue = new ArrayDeque<>();
            queue.add(new PreviewDirectory("/", 0));
            boolean stop = false;
            while (!queue.isEmpty() && !stop) {
                PreviewDirectory current = queue.poll();
                String cursor = null;
                int pages = 0;
                while (true) {
                    ListOptions options = cursor == null
                            ? ListOptions.first() : ListOptions.first().after(cursor);
                    ListResult page = capability.listShare(
                            session, com.haki.clouddrive.core.model.DirectoryRef.of(current.path()), options);
                    for (CloudObject object : page.items()) {
                        if (items.size() >= itemLimit) {
                            itemLimitReached = true;
                            countsComplete = false;
                            stop = true;
                            break;
                        }
                        if (object.directory()) {
                            directoryCount++;
                            if (current.depth() >= depthLimit) {
                                depthLimitReached = true;
                                countsComplete = false;
                            } else {
                                queue.add(new PreviewDirectory(object.path(), current.depth() + 1));
                            }
                        } else {
                            fileCount++;
                            totalBytes += Math.max(0L, object.size());
                        }
                        items.add(new com.gameplatform.plugin.service.CloudDriveService.CloudShareItem(
                                object.path(), object.name(), object.directory(), object.size(), object.md5()));
                    }
                    if (stop) {
                        break;
                    }
                    cursor = page.nextCursor();
                    if (cursor == null || cursor.isBlank()) {
                        break;
                    }
                    if (++pages >= 1_000) {
                        // 防御异常游标死循环；已返回部分仍是真实数据，但不宣称完整
                        countsComplete = false;
                        stop = true;
                        break;
                    }
                }
            }
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            throw new BusinessException("预览分享失败: " + e.getMessage());
        }
        log.info("[CloudDrive][{}] preview account={} share={} -> {} items (files={}, dirs={}, bytes={}, "
                        + "itemLimit={}, depthLimit={}, complete={})",
                caller, accountName, shareUrl, items.size(), fileCount, directoryCount, totalBytes,
                itemLimitReached, depthLimitReached, countsComplete);
        return new com.gameplatform.plugin.service.CloudDriveService.CloudSharePreview(
                List.copyOf(items), fileCount, directoryCount, totalBytes,
                itemLimitReached, depthLimitReached, countsComplete);
    }

    public com.gameplatform.plugin.service.CloudDriveService.CloudMkdirResult mkdir(
            String accountName, String path, String caller) {
        try {
            MkdirResult result = client.mkdir(unifiedPath(accountName, path));
            log.info("[CloudDrive][{}] mkdir account={} path={} -> withinMount={} created={}",
                    caller, accountName, path, result.pathWithinMount(), result.created());
            return new com.gameplatform.plugin.service.CloudDriveService.CloudMkdirResult(
                    result.pathWithinMount(), result.name(), result.created());
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            throw new BusinessException("创建目录失败: " + e.getMessage());
        }
    }

    public com.gameplatform.plugin.service.CloudDriveService.CloudRenameResult rename(
            String accountName, String path, String newName, String caller) {
        String base = mountBase(accountName);
        try {
            var outcome = client.rename(unifiedPath(accountName, path), newName);
            log.info("[CloudDrive][{}] rename account={} path={} newName={} -> {}",
                    caller, accountName, path, newName, outcome.toPath());
            return new com.gameplatform.plugin.service.CloudDriveService.CloudRenameResult(
                    withinMount(base, outcome.fromPath()), withinMount(base, outcome.toPath()));
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            throw new BusinessException("重命名失败: " + e.getMessage());
        }
    }

    public com.gameplatform.plugin.service.CloudDriveService.CloudMoveResult move(
            String accountName, String path, String targetDirPath, String caller) {
        String base = mountBase(accountName);
        try {
            var outcome = client.move(unifiedPath(accountName, path),
                    unifiedPath(accountName, targetDirPath));
            log.info("[CloudDrive][{}] move account={} path={} targetDir={} -> {}",
                    caller, accountName, path, targetDirPath, outcome.toPath());
            return new com.gameplatform.plugin.service.CloudDriveService.CloudMoveResult(
                    withinMount(base, outcome.fromPath()), withinMount(base, outcome.toPath()));
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            throw new BusinessException("移动失败: " + e.getMessage());
        }
    }

    public void remove(String accountName, String path, String caller) {
        try {
            client.remove(unifiedPath(accountName, path));
            log.info("[CloudDrive][{}] remove account={} path={}", caller, accountName, path);
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            throw new BusinessException("删除失败: " + e.getMessage());
        }
    }

    // ── 内部 ────────────────────────────────────────────────

    private String unifiedPath(String accountName, String relativePath) {
        String base = mountBase(accountName);
        if (relativePath == null || relativePath.isBlank() || relativePath.equals("/")) {
            return base + "/";
        }
        return base + (relativePath.startsWith("/") ? relativePath : "/" + relativePath);
    }

    private String mountBase(String accountName) {
        CloudAccountResource res = accountService.get(accountName)
                .orElseThrow(() -> new BusinessException("云盘账号不存在: " + accountName));
        String base = accountService.mountPath(res);
        return base.endsWith("/") && base.length() > 1 ? base.substring(0, base.length() - 1) : base;
    }

    private static String withinMount(String base, String unifiedPath) {
        if (unifiedPath == null) {
            return null;
        }
        if (unifiedPath.equals(base)) {
            return "/";
        }
        String prefix = base.endsWith("/") ? base : base + "/";
        return unifiedPath.startsWith(prefix) ? "/" + unifiedPath.substring(prefix.length()) : unifiedPath;
    }

    private static TransferRule ruleOf(
            com.gameplatform.plugin.service.CloudDriveService.CloudTransferOptions options) {
        if (options == null || options.rulePattern() == null || options.rulePattern().isBlank()) {
            return null;
        }
        return new TransferRule(options.rulePattern(), options.ruleReplace());
    }

    private static TransferSelection selectionOf(
            com.gameplatform.plugin.service.CloudDriveService.CloudTransferOptions options) {
        if (options == null) {
            return null;
        }
        boolean noPaths = (options.includePaths() == null || options.includePaths().isEmpty())
                && (options.includeDirectories() == null || options.includeDirectories().isEmpty());
        if (noPaths && options.maxFiles() == null && options.maxBytes() == null) {
            return null;
        }
        return new TransferSelection(options.includePaths(), options.includeDirectories(),
                options.maxFiles(), options.maxBytes());
    }

    private com.gameplatform.plugin.service.CloudDriveService.CloudFileInfo toFileInfo(CloudObject obj) {
        return new com.gameplatform.plugin.service.CloudDriveService.CloudFileInfo(
                obj.name(), obj.path(), obj.directory(), obj.size(),
                obj.modifiedAt() == null ? null : obj.modifiedAt().toEpochMilli());
    }

    private record PreviewDirectory(String path, int depth) {
    }
}
