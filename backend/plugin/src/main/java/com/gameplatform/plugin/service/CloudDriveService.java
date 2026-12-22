package com.gameplatform.plugin.service;

import java.io.OutputStream;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * 云盘宿主能力服务（ADR-0024）。
 * <p>
 * 主应用统一管理的多云盘传输层：账号按 name 寻址（管理入口在主前端「云盘账号」页），
 * 默认挂载 {@code /{providerType}/{accountName}/} 由主应用隐式派生，调用方只传
 * 挂载内相对路径。仅提供云盘原语；转存后下载到主机等业务编排由插件自行实现。
 * <p>
 * 能力是否可用取决于云盘 Provider（例如移动云盘 139 支持分享转存与文件整理，
 * 阿里云盘/迅雷不支持删除）。Provider 不支持时统一抛
 * {@link com.gameplatform.common.exception.BusinessException}，插件应按业务语义降级。
 * <p>
 * 每次调用自动携带调用方（插件 ID）写入日志审计，来源不可伪造。
 *
 * @author GamePlatform
 * @version 1.0.0
 */
public interface CloudDriveService {

    /**
     * 列目录（当前页）。
     *
     * @param accountName 云盘账号 name
     * @param path        挂载内相对路径（如 {@code /} 或 {@code maps/coop}）
     * @param refresh     true 绕过目录缓存强制刷新
     * @return 文件条目列表
     * @throws com.gameplatform.common.exception.BusinessException 账号不存在、路径无挂载覆盖或网盘请求失败
     */
    List<CloudFileInfo> list(String accountName, String path, boolean refresh);

    /**
     * 解析直链。注意：headers 是直链的一部分，自建 HTTP 客户端取回内容时必须逐项带上。
     *
     * @param accountName 云盘账号 name
     * @param path        挂载内相对路径（须为文件）
     * @return 直链信息（url + 必需请求头 + 有效期时间戳）
     * @throws com.gameplatform.common.exception.BusinessException 账号不存在、路径无挂载覆盖或直链不可用（含原因）
     */
    CloudLink link(String accountName, String path);

    /**
     * 流式下载（自动携带直链必需请求头）。
     *
     * @param accountName 云盘账号 name
     * @param path        挂载内相对路径（须为文件）
     * @param target      下载内容输出目标
     * @return 写入字节数
     * @throws com.gameplatform.common.exception.BusinessException 账号不存在、路径无挂载覆盖或下载失败
     */
    long download(String accountName, String path, OutputStream target);

    /**
     * 同步转存（ADR-0024/0025 契约）：阻塞至转存终态并返回转存产物。
     * <p>
     * 超时抛 BusinessException（消息含 jobId，底层作业可能仍在后台执行，可由业务方决策重试）；
     * 转存失败（分享失效等）同样抛 BusinessException。
     *
     * @param accountName 云盘账号 name（转存目标账号）
     * @param shareUrl    分享链接
     * @param passcode    提取码（null 或空 = 无提取码）
     * @param targetPath  挂载内相对目标目录（如 {@code /maps/orange-807}，目录不存在时由引擎创建）
     * @param timeout     等待上限；为 null 时用主应用配置的默认超时
     * @return 转存产物路径列表（挂载内相对路径；引擎未回填时返回空列表，此时目标目录即产物位置）
     * @throws com.gameplatform.common.exception.BusinessException 账号不存在、超时或转存失败
     */
    List<String> transfer(String accountName, String shareUrl, String passcode,
                          String targetPath, Duration timeout);

    /**
     * 带转存规则/选择范围的同步转存（clp-sdk TransferRule + TransferSelection）。
     * <p>
     * 阻塞至终态并返回转存产物路径列表；超时抛 BusinessException（消息含 jobId，
     * 底层作业可能仍在后台执行）。{@code options} 为 null 或空选项等价于整分享转存。
     *
     * @param accountName 云盘账号 name（转存目标账号）
     * @param shareUrl    分享链接
     * @param passcode    提取码（null 或空 = 无提取码）
     * @param targetPath  挂载内相对目标目录（如 {@code /maps/orange-807}）
     * @param options     转存过滤/重命名规则与文件选择（可空）
     * @param timeout     等待上限；为 null 时用主应用配置的默认超时
     * @return 转存产物路径列表（挂载内相对路径）
     * @throws com.gameplatform.common.exception.BusinessException 账号不存在、参数非法、超时或转存失败
     */
    List<String> transfer(String accountName, String shareUrl, String passcode,
                          String targetPath, CloudTransferOptions options, Duration timeout);

    /**
     * 只读预览分享内容（不提交转存、不写目录）。用于转存前判断文件数量/大小，
     * 或配合 {@link CloudTransferOptions} 选择部分文件转存。
     *
     * @param accountName 用于选择 Provider 的云盘账号 name（不写入该账号目录）
     * @param shareUrl    分享链接
     * @param passcode    提取码（null 或空 = 无提取码）
     * @param maxItems    最多返回条目数（含目录），1..5000；超出时 itemLimitReached=true
     * @param maxDepth    最多展开目录层数（0 表示只列分享根），0..10
     * @return 预览条目与统计（截断时 countsComplete=false）
     * @throws com.gameplatform.common.exception.BusinessException 账号不存在、分享失效或 Provider 不支持
     */
    CloudSharePreview previewShare(String accountName, String shareUrl, String passcode,
                                   int maxItems, int maxDepth);

    /**
     * 逐级创建目录（幂等；已存在的层级跳过）。
     *
     * @param accountName 云盘账号 name
     * @param path        挂载内相对目录路径（不能是挂载根）
     * @return 目录创建结果（path 为挂载内相对路径）
     * @throws com.gameplatform.common.exception.BusinessException 账号不存在、路径非法或 Provider 不支持
     */
    CloudMkdirResult mkdir(String accountName, String path);

    /**
     * 同目录重命名（不跨目录，目标名已存在时拒绝，不覆盖）。
     *
     * @param accountName 云盘账号 name
     * @param path        挂载内源文件/目录相对路径
     * @param newName     新名称（仅叶子名，不含路径分隔符）
     * @return 改动前后的挂载内相对路径
     * @throws com.gameplatform.common.exception.BusinessException 账号不存在、源缺失、目标名被占用或 Provider 不支持
     */
    CloudRenameResult rename(String accountName, String path, String newName);

    /**
     * 同挂载内跨目录搬移（名字不变；目标目录必须已存在；跨挂载/成环拒绝）。
     *
     * @param accountName 云盘账号 name
     * @param path        挂载内源相对路径
     * @param targetDirPath 挂载内目标目录相对路径（已存在）
     * @return 改动前后的挂载内相对路径
     * @throws com.gameplatform.common.exception.BusinessException 账号不存在、参数非法、源/目标缺失或 Provider 不支持
     */
    CloudMoveResult move(String accountName, String path, String targetDirPath);

    /**
     * 删除文件或目录（目录整树递归；挂载根拒绝）。去向由网盘语义决定（多为回收站）。
     *
     * @param accountName 云盘账号 name
     * @param path        挂载内相对路径（不能是挂载根）
     * @throws com.gameplatform.common.exception.BusinessException 账号不存在、目标缺失或 Provider 不支持
     */
    void remove(String accountName, String path);

    /** 文件条目（各网盘统一抽象） */
    record CloudFileInfo(String name, String path, boolean directory, long size, Long modifiedAtMillis) {
    }

    /** 直链：headers 必须与 url 连带使用 */
    record CloudLink(String url, Map<String, String> headers, Long expiresAtMillis) {
    }

    /** 目录创建结果：path 为挂载内相对路径，created=false 表示目录层级原本已存在 */
    record CloudMkdirResult(String path, String name, boolean created) {
    }

    /** 重命名结果：均为挂载内相对路径 */
    record CloudRenameResult(String fromPath, String toPath) {
    }

    /** 跨目录移动结果：均为挂载内相对路径 */
    record CloudMoveResult(String fromPath, String toPath) {
    }

    /**
     * 转存选项（各字段均可空；全部为空等价于整分享转存）。
     *
     * @param rulePattern       文件名过滤/重命名正则；null/空 = 不启用规则
     * @param ruleReplace       重命名模板（支持 \1 反向引用）；null/空 = 不改名
     * @param includePaths      仅转存分享内这些绝对路径（如 {@code /剧集/第01集.mp4}）
     * @param includeDirectories 仅转存分享内这些绝对目录（递归展开）
     * @param maxFiles          最多转存文件数（正数；null = 不限制）
     * @param maxBytes          最多转存字节数（正数；null = 不限制）
     */
    record CloudTransferOptions(String rulePattern, String ruleReplace,
                                List<String> includePaths, List<String> includeDirectories,
                                Integer maxFiles, Long maxBytes) {
    }

    /** 分享内一条目（path 为分享内绝对路径，如 {@code /剧集/第01集.mp4}） */
    record CloudShareItem(String path, String name, boolean directory, long size, String md5) {
    }

    /**
     * 只读分享预览结果。超出 maxItems/maxDepth 时对应标记为 true 且 countsComplete=false，
     * 此时计数只代表已返回的部分结果。
     */
    record CloudSharePreview(List<CloudShareItem> items, int fileCount, int directoryCount,
                             long totalBytes, boolean itemLimitReached,
                             boolean depthLimitReached, boolean countsComplete) {
    }
}
