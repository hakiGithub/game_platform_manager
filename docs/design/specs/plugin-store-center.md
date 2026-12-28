# 平台插件商店中心实施规格

> 决策依据：[ADR-0038](../adr/0038-platform-plugin-store.md) 与修订 [ADR-0039](../adr/0039-platform-plugin-package-admission.md)。领域词汇见 [GLOSSARY.md](../../../GLOSSARY.md)。本文记录当前落地契约。

## 1. 范围与边界

- 主应用 `core` 管理**平台插件包**（GamePlatform PF4J 插件 JAR）的多个 GitHub/Gitee 商店源、异步静态校验、有效目录、安装计划、受管安装/替换/包级卸载及恢复。
- 游戏内插件市场（如 L4D2 的 SourceMod 插件市场）仍归各自插件，不在本功能范围。
- 不做自动更新、定时刷新、依赖自动安装、级联卸载、手动回滚中心、插件签名验证、README/截图/评分/下载排行、批量安装、每源代理或自定义 CA、自建 GitHub/Gitee 实例。

## 2. 平台插件包静态规范（准入核心）

校验器 `PluginJarInspector` **只读 ZIP 与 class 字节，不加载/初始化插件类**。有效 JAR 必须满足：

1. JAR 根目录存在 `plugin.properties`（UTF-8，≤64 KiB），存在时**不回退、不合并 `MANIFEST.MF` 的身份/依赖字段**。
2. `plugin.id` 非空且匹配 `[A-Za-z0-9][A-Za-z0-9._-]{0,99}`、非保留字 `platform`；`plugin.version` 非空且匹配 `[A-Za-z0-9][A-Za-z0-9._+~-]{0,63}`；`plugin.class` 为合法 Java 类名。
3. `plugin.class` 对应 `.class` 在 JAR 内存在，经同 JAR 类继承链可证明是 `org.pf4j.Plugin` 的具体子类，并有非 private 的 `(PluginWrapper)` 构造器。
4. `META-INF/extensions.idx` 存在（≤256 KiB），忽略空行与 `#` 注释后**恰好一条**类名；该类存在于 JAR、带 `@Extension` 注解、是具体类，并直接或经 JAR 内接口/父类实现 `com.gameplatform.plugin.extension.GameEnhancementExtension`。
5. 平台元数据：`plugin.gameCode` 存在时须匹配 `[A-Za-z0-9][A-Za-z0-9_-]{0,99}`；`plugin.basePackage` 存在时为合法 Java package；两者省略合法，分别展示为“由扩展运行时提供”/不展示。不强制 `plugin-` 前缀，不推导 ID 与 gameCode 的关系。
6. `ui/` 可省略；JAR 中只要出现任意 `ui/` 条目，就必须存在非目录条目 `ui/index.html`。不读取已废弃的 `ui/manifest.json`。
7. `plugin.dependencies` 只取生效 properties，按 PF4J `PluginDependency` 语法解析；语法无效即无效 JAR。依赖是否满足当前已装插件在安装/升级时检查，不作为目录准入。
8. `plugin.requires` 只记录展示为声明，不用 PF4J 库版本 `3.10.0` 冒充宿主系统版本判定。
9. 无签名校验。静态规范不证明 `getGameCode()` 返回值、菜单/路由一致性、Spring 子容器或实际加载启动；这些留给安装后真实 PF4J 加载与自动回滚。

每个否定结论抛 `PluginPackageRejectedException(reasonCode, 中文消息)`；ZIP/class 损坏也属确定不合规；本地读文件/磁盘等基础设施错误不冒充“不合规”，使整轮校验失败。

## 3. 数据模型（在 ADR-0038 三表上扩展）

### 3.1 `plugin_store_source`

保留原列；新增：

- `filtered_count INT DEFAULT 0`、`validation_truncated INT DEFAULT 0`
- `validation_status VARCHAR(20) DEFAULT 'IDLE'`：`IDLE / VALIDATING / READY / FAILED / CANCELLED`
- `validation_progress INT`、`validation_message VARCHAR(500)`、`validation_done INT`、`validation_total INT`
- `validation_run_id VARCHAR(64)`（本轮所有权标识）、`validation_task_id VARCHAR(64)`（任务中心 ID，可空）
- `repo_generation BIGINT DEFAULT 0`（仓库范围代数）
- `filtered_summary TEXT`（最近一次成功快照对应的过滤分组 JSON）

`last_success_at` 只在完整校验成功后更新；`last_attempt_at` 记录最近开始/失败尝试。

### 3.2 `plugin_store_asset`（仅当前有效目录）

保留 Release/远端资产列；新增解析元数据：`plugin_id`、`plugin_version`、`plugin_name`、`plugin_class`、`game_code`（声明值可空）、`base_package`（可空）、`plugin_provider`、`has_ui INT`、`sha256`、`requires_text`。`size_bytes` 为资产声明大小，摘要与内容以静态校验成功时的字节为准。

### 3.3 `plugin_store_inspection`（校验结论缓存）

`cache_key VARCHAR(64) PK`（SHA-256(sourceId|repoGeneration|validatorVersion|资产身份|文件名|大小|远端 updated_at)）、`source_id`、`repo_generation`、`validator_version`、`eligible INT`、`reason_code`、`reason_message`、`sha256`、解析插件元数据列、`inspected_at`；索引 `(source_id, repo_generation)`。缓存与目录分离：缓存记录有效/无效确定结论；目录只存有效资产。

### 3.4 迁移

SQLite 追加 `V1.13__plugin_store_validation.sql`（对 V1.12 两表 `ALTER TABLE ADD COLUMN` + 新建校验缓存表/索引）并在 `SchemaMigrationRunner` 登记。三方言最终 schema 同步。已有 MySQL/PostgreSQL 库按 ADR-0015 手工执行增量 DDL。

## 4. 商店源、异步校验与缓存

### 4.1 源操作

| 操作 | 契约 |
|---|---|
| 添加 | 同步解析完整 GitHub/Gitee HTTPS 仓库地址并请求元数据验证连通性/鉴权；失败不保存。成功写入 IDLE 源后立即登记并提交后台校验，返回源当前状态（通常 `VALIDATING`） |
| 编辑 | 同样先做元数据连通性校验，失败不保存/不清目录；成功则取消旧校验、作废旧轮提交权。编辑后立即清空旧有效目录/统计/上次成功时间，`repo_generation` 仅在仓库范围变化时 +1 并删除该源旧校验缓存（仅换令牌保留缓存），随后 enabled 则自动新校验，disabled 保存配置但不校验 |
| 刷新 | 仅启用源可刷新；已有 VALIDATING 时拒绝。登记新 run 并提交任务，接口快速返回源 `VALIDATING` 状态，不在 HTTP 线程下载 |
| 禁用 | 若在校验则请求取消任务、条件更新为 `CANCELLED` 并清 run；保留有效目录与缓存；`enabled=0` |
| 启用 | 不自动校验；若状态为 CANCELLED 则按有无旧有效目录恢复 `READY` 或 `IDLE`，其它状态保留 |
| 删除 | 请求取消任务；事务删除资产、校验缓存、源；旧任务后续条件写均失败，不能写回 |

元数据连通性检查会重复一次（保存前与任务内）。会话令牌仍 AES 加密落库，仅服务端解密；响应/日志/任务不含令牌或下载 URL。

### 4.2 校验任务与状态

任务类型 `MAIN:plugin-store-refresh`，显示“插件商店目录校验”，不可重试，默认超时 60 分钟，互斥键 `plugin-store-refresh:{sourceId}`。Payload `sourceId / repoGeneration / runId`。

1. 任务确认 run 仍是当前、源 enabled 且源配置代数匹配，否则直接放弃（被新配置取代）。
2. 重新拉取最新元数据（最近 100 个已发布 Release，排除 draft，保留 prerelease，过滤明显 sources/javadoc/tests JAR；达到 100 个 Release 时 `truncated`）。
3. 聚合 JAR 候选，最多检查 `max-inspection-candidates`（默认 100）个；超过时 `validation_truncated=true`，未检查项不算无效/不计过滤。`inspection-concurrency` 默认 2。
4. 每个候选先按 cacheKey 查当前源代数缓存且 `validator_version==PluginJarInspector.VALIDATOR_VERSION`。命中直接复用，不下载/不解析。
5. 未命中下载到 `.store/staging/validation-{runId}/{cacheKey}.part`（沿用 HTTPS 平台主机、重定向、512 MiB、超时、有限重试），计算 SHA-256，调用静态校验器；确定有效/无效后条件写入缓存（仅当 run 仍当前）。写缓存后删除暂存文件。
6. 每完成一个候选更新 `validation_done/total/progress/message`（DB 条件 SQL 同时确认 run 当前），并向任务中心上报总进度。被取代时立即停止后续工作，不覆盖新配置。
7. 全部候选完成后，在**一个事务**中条件更新源为 READY、写入有效资产/过滤分组/计数/时间、清理该源当前代数不在候选集合中的旧缓存并移除旧 validator_version 缓存。条件不满足返回 0 → 放弃提交。
8. 任一下载/磁盘/内部错误导致整轮失败：条件更新 `FAILED`、可读错误、清 run/task ID，**不修改旧有效目录与缓存中已完成结论**。任务抛 `TaskException`，任务中心为 FAILED。
9. 任务中心取消或协作停止：`CANCELLED`，保留旧目录，已完成缓存仍有效；任务中心显示 CANCELLED。超时按失败处理。
10. 应用重启：`PluginStoreRecoveryRunner @Order(10)` 清理校验暂存，并将所有遗留 `VALIDATING` 条件置 `FAILED`，消息“应用重启，目录校验被中断，请重新刷新”；保留旧目录/缓存，不自动续跑。

任务线程不再等待替换确认。`PluginStoreRefreshTaskHandler` 失败一律抛 `TaskException`（TaskService 将正常返回的 `TaskResult` 视作 COMPLETED）。

### 4.3 过滤诊断

过滤分组按 `reasonCode/reasonMessage` 聚合 `assetNames`，随成功快照存 `filtered_summary` 并由 `SourceView.filteredGroups` 返回；未成功校验的轮次不覆盖当前诊断。前端源列表显示有效/已过滤数量、进度与截断/失败/取消；已过滤 JAR 只在源项 details 展示原因与文件，不进入插件表格、无安装按钮。

## 5. 目录与安装

### 5.1 有效资产目录

`GET /plugin-store/sources/{id}/assets` 只返回当前有效资产（含 Release 信息及解析插件元数据），无缓存/校验中返回空数组，由 SourceView 状态区分“校验中/失败/取消/没有有效资产”。资产响应不含下载 URL、暂存路径、缓存或令牌。

### 5.2 安装计划与确认

- `GET /plugin-store/assets/{assetId}/install-plan`：只读。用目录 `plugin_id/plugin_version` 与 PF4J 运行时/商店台账检查现有同 ID 插件，返回 `action=NEW|REPLACES`、候选资产、`existing`（可空）与当前状态指纹；无现有插件指纹为 `NONE`。现有快照字段：pluginId/version/pluginName、`sourceKind=STORE|LOCAL`、来源名、repoUrl、releaseTag、jarName；指纹是字段规范化后的 SHA-256。本地已加载插件取运行时描述符版本；台账包在未加载时取台账并看文件是否存在。
- `POST /plugin-store/assets/{assetId}/install` 请求体 `{confirmReplace, confirmationFingerprint}`：
  - 计划时/提交时现有插件非空：必须 `confirmReplace=true` 且指纹等于服务端当前重新计算的指纹，否则拒绝、不创建任务。
  - 现有没有且携带非 `NONE` 指纹：状态已变，拒绝。
  - 同资产已有活动操作可幂等返回同一操作。
- 前端每次点击先取计划；`NEW` 直接提交 `confirmReplace=false, confirmationFingerprint=NONE`；`REPLACES` 展示现有与候选，确认后才提交 `true/fingerprint`，取消不创建任务。
- 任务执行再下载到 operation 暂存，重新通过静态平台插件包校验，并要求 `pluginId/version/sha256` 与目录资产完全一致，否则失败且不动运行时。获得全局变更锁后再次计算现有状态指纹，不等于操作创建时保存的期望指纹则失败（“现有插件状态已变化”），不替换。

### 5.3 安装任务（保留文件事务）

任务 `MAIN:plugin-store-install`：下载/复核/依赖检查后，加全局锁校验指纹。现有插件先 `unloadPlugin(pluginId,false)` 保留任务历史；旧包备份、写新 JAR、`loadPlugin` 并校验 STARTED；成功后若本地旧路径不同则删旧路径，写商店台账，删日志/备份。失败自动卸载新包、恢复旧包并重新加载；无法恢复时保留事务日志/备份并报告位置。启动恢复日志回放/已提交判断/缺失 JAR 清理沿用 ADR-0038：存在未解决事务日志时跳过缺失台账清理。

任务取消：下载/复核阶段取消后 operation 标 CANCELLED、任务通过 ctx 取消；已进入运行时替换的短临界区不允许半途放弃，走成功或回滚。`POST /operations/{id}/confirm|cancel` 已移除。

### 5.4 包级卸载

任务 `MAIN:plugin-store-uninstall` 不变：全局锁、检查已装反向必选依赖、写日志/备份、卸载运行时保历史与业务数据、删 JAR、删台账；失败回滚恢复旧文件/重新加载。

## 6. REST 与权限

基路径 `/api`，统一 `Result`。读接口登录可访问；写接口 (POST/PUT/DELETE) 均 `@PreAuthorize("hasRole('ADMIN')")`。

| 方法路径 | 权限 | 用途 |
|---|---|---|
| `GET /plugin-store/sources` | 登录 | 源列表（状态/进度/计数/过滤分组） |
| `GET /plugin-store/sources/{id}/assets` | 登录 | 当前有效资产 |
| `GET /plugin-store/installed` | 登录 | 商店包台账 + 运行时 |
| `GET /plugin-store/assets/{id}/install-plan` | 登录 | 安装计划/现有指纹 |
| `GET /plugin-store/operations/{id}`、`/operations/active` | 登录 | 内存安装/卸载进度 |
| `POST/PUT .../sources...`、refresh/disable/enable/delete | ADMIN | 源写操作 |
| `POST /plugin-store/assets/{id}/install` | ADMIN | 携带确认标志/指纹提交安装任务 |
| `POST /plugin-store/installed/{pluginId}/uninstall` | ADMIN | 提交包级卸载 |

## 7. 前端

路由 `/extensions/store`，扩展中心静态菜单“插件商店”。主从布局，源列表始终可见。

- 源项：名称、GitHub/Gitee 徽标、仓库、状态标签（已禁用优先 / `校验中 done/total` / 已校验 / 校验失败 / 校验已取消 / 未校验）、有效 N、已过滤 M、Release 或校验截断提示、进度条、可展开过滤原因与文件名、上次成功时间、失败错误。管理员有刷新（禁用或校验中禁用）、编辑、禁用/启用、删除。
- 右区：标题“有效插件包”，显示仓库与“仅显示通过平台插件包静态规范校验”。搜索覆盖插件 ID/名称/gameCode/Release tag/文件名；预发布筛选与分页在有效目录客户端工作。
- 状态提示：Release 截断、校验截断、校验中（显示 x/y，保留旧目录时标明）、失败/取消（有旧目录说明保留，无则提供重试）。
- 表格列：平台插件包（pluginId、名称、预发布、gameCode 或运行时提供、含 UI/纯后端）、版本/Release、JAR 资产/大小/短摘要、状态、管理员安装操作。全局安装/卸载操作进行中禁用其它操作，行内显示进度标签，顶部操作条可跳任务中心。
- 空态区分：校验中进度、校验失败/取消可重试、成功但无有效资产（显示已过滤数）、搜索筛选无匹配。
- 已安装商店包表格及卸载确认保留。
- 校验轮询：存在 VALIDATING 源时每 1 秒静默重读源列表；状态从 VALIDATING 进入终态时提示结果并重新读取所选源有效目录；无 VALIDATING 或卸载页面即清定时器；`startValidationPolling` 先清理旧 timer，轮询防重入。安装/卸载操作轮询 1 秒，连续 5 次失败停止并提示到任务中心。
- 安装操作：点击先取计划；`REPLACES` 显示现有（含本地接管说明）→ 候选插件 ID/版本/名称/来源/摘要；取消不发请求；确认提交带确认标志与指纹，失败保持弹窗便于刷新重试；`NEW` 直接提交并开始进度轮询。
- 所有新文件遵循 Element Plus 与 CSS 变量，不新增依赖。

## 8. 验证基线

- 后端单测：URL 解析；GitHub/Gitee 元数据解析；严格 JAR 规范全部分支（根 properties、身份语法、主类继承/构造器、扩展索引唯一性/注解/平台接口、UI、依赖、无效 ZIP、`requires` 不误杀）；源元数据先验/异步任务/cancel/disable/delete；校验服务有效+无效分组、缓存命中不下载、下载失败不提交、取消/取代不提交；安装计划 NEW/REPLACES、未确认拒绝、提交后状态变化中止、摘要不一致、依赖阻挡、升级失败回滚、卸载；启动恢复；SQLite 迁移/三方言契约。
- 前端单测：API（含 install-plan、install body、无 confirm/cancel API）；页面源状态/过滤诊断/元数据列、搜索筛选分页、异步校验轮询完成、添加/编辑异步校验、刷新失败、NEW 直接安装、REPLACES 确认/取消/状态变化错误、卸载、页面刷新恢复活动操作。
- 真实冒烟：隔离 SQLite 启动，真实 GitHub 仓库 `google/guava` 的 19 个 Release JAR 全部被确定为不符合平台插件包（DESCRIPTOR_MISSING）→ 源 READY、有效 0、已过滤 19、插件表格 0；四个正式插件 JAR（plugin-l4d2/plugin-dst/plugin-dnf-tw/plugin-sdtd）通过静态规范；普通写 API 令牌写源 403、读接口 200。
- 正式前端生产构建与既有全量测试为回归门禁；由临时未跟踪基线文件/既有失败导致的无关问题单独注明，不混入提交。
