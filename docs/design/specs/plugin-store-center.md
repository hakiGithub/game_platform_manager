# 平台插件商店中心实施规格

> 决策依据：[ADR-0038](../adr/0038-platform-plugin-store.md)。本文只记录落地契约，领域词汇见 [GLOSSARY.md](../../../GLOSSARY.md)。

## 1. 范围

### 1.1 交付

- 主应用后端：多 GitHub/Gitee 商店源、持久目录快照、受管下载校验、安装/版本切换/接管、包级卸载、依赖保护、任务反馈、启动文件事务恢复、管理员权限。
- 主前端：扩展中心 `/extensions/store`“插件商店”页，左侧源列表、右侧 Release JAR 表格、源配置对话框、安装/替换确认、已安装台账与卸载入口。
- 文档：GLOSSARY 领域术语、ADR-0038、本规格。

### 1.2 明确不做

- 不管理 L4D2 等游戏实例内的 SourceMod/Mod 插件，不改 ADR-0022 的插件市场。
- 不自动检查更新、定时刷新、后台轮询上游、自动降级、自动安装依赖、级联卸载、强制忽略依赖、手动回滚中心。
- 不解析 README/截图/评分/下载量，不制作插件详情页或卡片式商店，不预下载 JAR 来展示插件 ID。
- 不支持 JAR 数字签名、多资产批量安装、整 Release 安装、自建 GitHub/Gitee 实例、HTTP 源、`owner/repo` 简写、每源代理或自定义 CA。
- 包级卸载不清理插件业务数据、扩展表、文件或任务/日志历史。

## 2. 后端结构

包 `com.gameplatform.plugin.store`（`backend/core`）：

| 类/包 | 职责 |
|---|---|
| `controller/PluginStoreController` | `/plugin-store` REST；写方法 `@PreAuthorize("hasRole('ADMIN')")` |
| `service/PluginStoreSourceService` | 源增改禁删、地址解析、刷新与保存前校验、目录读取 |
| `service/PluginStoreRemoteClient` | GitHub/Gitee Releases 元数据、令牌、重定向/主机约束、重试、流式受控下载 |
| `service/PluginJarInspector` | 不执行 JAR，只读 `plugin.properties`/`MANIFEST.MF`，校验并生成 `CandidateJar` |
| `service/PluginStoreOperationRegistry` | 内存操作状态机、等待替换确认、按资产复用活动操作 |
| `service/PluginStorePackageService` | 下载校验、替换确认、全局变更锁、依赖保护、文件事务与回滚、包级卸载 |
| `task/PluginStoreInstallTaskHandler` | 任务中心 `MAIN:plugin-store-install`，执行上述操作 |
| `task/PluginStoreUninstallTaskHandler` | 任务中心 `MAIN:plugin-store-uninstall` |
| `runner/PluginStoreRecoveryRunner` | `@Order(10)`，早于任务崩溃恢复与 PF4J 自动加载，回放文件事务并清理暂存 |
| `repository/PluginStoreRepository` | JdbcTemplate 访问三张表，快照替换在事务中完成 |

配置 `game-platform.plugin-store`：

```yaml
game-platform:
  plugin-store:
    max-artifact-size: 536870912   # 512 MiB
    max-releases-per-source: 100
    confirmation-timeout-seconds: 300
    api-timeout-seconds: 20
    download-timeout-seconds: 600
    retry-attempts: 3
```

固定规则：

- API 主机：GitHub `https://api.github.com`，Gitee `https://gitee.com/api/v5`。
- GitHub 资产优先使用 `assets[].url`（API 资产地址，`Accept: application/octet-stream`）；Gitee 使用 `assets[].browser_download_url`。
- 下载/重定向允许的主机：GitHub 为 `api.github.com`、`github.com` 与 `*.githubusercontent.com`；Gitee 为 `gitee.com` 与 `*.gitee.com`。全部必须 HTTPS、无 userinfo；最多 5 次重定向。
- 令牌只注入对应平台请求；GitHub 用 `Authorization: Bearer`，Gitee 用请求参数 `access_token`。跨主机重定向不转发令牌，日志/响应/任务文本不输出 URI 查询串。
- API 与下载对 `IOException`、408、429、500/502/503/504 做最多 `retry-attempts` 次总尝试，退避 500ms/1000ms；用户取消、4xx 鉴权/不存在/大小超限不重试。
- JAR 只收 `.jar` 且排除 `-sources.jar`、`-javadoc.jar`、`-tests.jar`、`-test-sources.jar`（忽略大小写）。无 JAR 的 Release 不生成目录行。

## 3. 数据模型与文件布局

### 3.1 `plugin_store_source`

`id` VARCHAR(64) PK、`name` VARCHAR(100)、`provider` VARCHAR(16)（GITHUB/GITEE）、`repo_url` VARCHAR(500)、`repo_owner` VARCHAR(100)、`repo_name` VARCHAR(100)、`token_encrypted` TEXT NULL、`enabled` INT 默认 1、`last_success_at` BIGINT NULL、`last_attempt_at` BIGINT NULL、`last_error` TEXT NULL、`cached_asset_count` INT 默认 0、`truncated` INT 默认 0、`create_time`/`update_time` BIGINT。允许重复 `repo_url`，不设唯一约束。

### 3.2 `plugin_store_asset`

`id` VARCHAR(64) PK（`sourceId|releaseId|assetId或资产名+URL` 的 UUIDv3 稳定派生）、`source_id`、`release_id`、`release_tag`、`release_name` TEXT、`prerelease` INT、`asset_id`、`asset_name` VARCHAR(500)、`size_bytes` BIGINT（未知为 -1）、`content_type`、`download_url` TEXT、`published_at` BIGINT。`source_id` 索引。刷新时同事务删除该源旧行并插入新快照，再更新源统计；失败不动旧快照。

### 3.3 `plugin_store_installed`

`plugin_id` VARCHAR(100) PK、`version` VARCHAR(64)、`plugin_name` VARCHAR(255)、`provider`、`source_id`、`source_name`、`repo_url`、`release_tag`、`asset_id`、`asset_name`、`sha256` CHAR(64)、`jar_name` VARCHAR(255)、`installed_at` BIGINT、`installed_by` VARCHAR(50)。来源为安装时快照，无外键；删源不影响行。`jar_name` 是相对插件目录的文件名。

### 3.4 文件布局

- 活动插件目录：`<pluginsDir>`（默认 `./plugins`），只有活动 JAR 位于根目录。
- 私有目录：`<pluginsDir>/.store/`，包含 `staging/<operationId>/`（`.part`/下载文件/清理标记）、`backup/`、`journal/`。私有目录在插件卷内，容器重建仍保留；PF4J 自动加载不读取其 `.part`/`.bak`/`.json` 文件。
- 安装文件名：`<sanitized plugin.id>-<sanitized version>.jar`，同插件同版本切换重复使用同路径。
- 暂存成功但等待确认超过 5 分钟：任务失败、清理暂存，未触碰运行时。

## 4. 源生命周期与目录刷新

1. **解析地址**：仅 `https://github.com/{owner}/{repo}`、`https://gitee.com/{owner}/{repo}`；去末尾 `/` 与仓库名末尾 `.git`，拒绝 query/fragment/userinfo/端口/额外路径/其他主机。显示名默认 `owner/repo`，可传 1–100 字符名称。
2. **添加/编辑校验**：先以候选配置拉取一页 Release（最多 100）；成功（包括 0 个 Release）才落库；新源失败不创建，编辑失败旧配置与旧快照不变。编辑令牌留空保留旧密文，`clearToken=true` 清除，非空替换。响应只返回 `hasToken`，不返回密文或明文。
3. **刷新**：管理员显式触发。成功替换快照、`last_success_at=now`、清空错误、记录条目数与截断；返回最新源及资产。上游/鉴权/限流失败保留快照，只更新 `last_attempt_at` 与可读 `last_error`。
4. **禁用/启用**：禁用后源仍列出但置灰且不可选；不发刷新；启用后可继续读旧快照并手动刷新。
5. **删除**：删源行和其资产快照；安装台账不动。
6. **读取**：`GET /sources` 返回所有源（含禁用）按创建时间；`GET /sources/{id}/assets` 返回缓存资产按 `published_at DESC, asset_name`。无 `source_id` 不返回资产。

稳定错误文本：401/403“访问令牌无效、权限不足或 API 频率受限”、404“仓库不存在或无权访问”、429“请求过于频繁，请稍后重试”、5xx“上游服务暂时不可用，请稍后重试”、网络超时“连接 GitHub/Gitee 超时，请检查服务端网络或代理”。

## 5. JAR 校验与候选信息

`PluginJarInspector.inspect(Path)`：

- 必须可由 `ZipFile` 打开，含非空 `plugin.id`、`plugin.version`、`plugin.class`。
- 优先读根 `plugin.properties`（UTF-8，最大 64 KiB），缺项回退 `META-INF/MANIFEST.MF` 的 `Plugin-Id`/`Plugin-Version`/`Plugin-Class`/`Plugin-Dependencies`/`Plugin-Requires`/`Plugin-Description`/`Plugin-Provider`。不加载任何类。
- 依赖字符串按 PF4J `PluginDependency` 解析，保留 `pluginId`、版本约束、`optional`。
- `plugin.requires` 非空时用 `DefaultVersionManager.checkVersionConstraint("3.10.0", requires)` 判定平台兼容；不兼容直接拒绝。
- 返回 `CandidateJar(pluginId, version, pluginClass, pluginName/description, provider, requires, dependencies, sha256, size, filePath)`。

保存前依赖检查：

- 对候选每个必选依赖：平台已加载插件存在、状态不是 FAILED/DISABLED、版本满足约束；否则列出“缺少/不可用/版本不满足：`id@constraint`”。
- 对每个当前已加载插件的必选依赖（依赖候选 `plugin.id`）：候选版本必须满足其约束；否则列出阻挡插件与约束。
- 候选替换自己时忽略自身反向依赖。卸载时检查同样反向依赖，任何必选依赖者存在即拒绝并列出。

## 6. 操作状态机与 API

### 6.1 状态

`PREPARING`（下载/校验）→ `WAITING_CONFIRMATION`（仅替换）→ `APPLYING` → `COMPLETED`；任一步可到 `FAILED`/`CANCELLED`。新插件校验成功直接进入 `APPLYING`。卸载任务从 `APPLYING` 开始。操作 VO：`id/taskId/action(INSTALL|UNINSTALL)/status(assetId,assetName,sourceId,repoUrl,releaseTag)/progress/message/error/candidate{pluginId,version,pluginName,provider}/existing{pluginId,version,pluginName,sourceKind(LOCAL|STORE),sourceName,repoUrl,releaseTag,jarName}/createdAt/updatedAt`。不返回令牌、下载 URL 或暂存绝对路径给普通响应。

操作只保存在内存（最多保留最近 100 条终态）；任务记录在任务中心持久化。服务重启后运行中操作丢失，由任务崩溃恢复标记失败；暂存由启动恢复清理。

### 6.2 REST

所有路径相对 `/api`；JSON 统一 `Result` 包装。

| 方法与路径 | 权限 | 说明 |
|---|---|---|
| `GET /plugin-store/sources` | 登录 | 源列表 |
| `GET /plugin-store/sources/{id}/assets` | 登录 | 所选源缓存资产；响应含 `source` 与 `assets` |
| `GET /plugin-store/installed` | 登录 | 商店包台账，附加当前运行时 `runtimeState`、`runtimeLoaded`、`jarExists` |
| `GET /plugin-store/operations/{id}` | 登录 | 查询内存操作；不存在/过期 404 |
| `GET /plugin-store/operations/active` | 登录 | 尚未终态操作，用于刷新页面后恢复等待确认对话框 |
| `POST /plugin-store/sources` | ADMIN | body `{name?, repoUrl, token?}`；同步校验并建立快照 |
| `PUT /plugin-store/sources/{id}` | ADMIN | body `{name?, repoUrl, token?, clearToken}`；候选成功才替换配置与快照 |
| `POST /plugin-store/sources/{id}/refresh` | ADMIN | 同步刷新，失败返回业务失败但旧快照保留 |
| `POST /plugin-store/sources/{id}/disable` | ADMIN | 禁用源 |
| `POST /plugin-store/sources/{id}/enable` | ADMIN | 启用源（不自动刷新） |
| `DELETE /plugin-store/sources/{id}` | ADMIN | 删源与目录缓存 |
| `POST /plugin-store/assets/{assetId}/install` | ADMIN | 提交安装任务；若该资产已有活动操作返回同一操作 |
| `POST /plugin-store/operations/{id}/confirm` | ADMIN | 仅 `WAITING_CONFIRMATION` 可确认替换，幂等接受一次 |
| `POST /plugin-store/operations/{id}/cancel` | ADMIN | 仅等待确认可取消；任务结束为失败文本“已取消替换，未做任何更改” |
| `POST /plugin-store/installed/{pluginId}/uninstall` | ADMIN | 提交包级卸载任务，返回 `{operationId, taskId}` |

管理端 403 由 `@PreAuthorize` 抛 AccessDenied，Security 的 AccessDeniedHandler 返回统一 JSON；非管理员仍可调用所有 GET。

## 7. 安装/替换事务

安装任务执行：

1. 标记 `PREPARING`。下载到 `staging/<opId>/download.part`：检查 Content-Length 与流式字节数不超过上限，边写边算 SHA-256、边报进度 0–45；完成后改名 `candidate.jar`。
2. `PluginJarInspector` 校验，写候选信息；检查候选依赖与反向约束。失败清理暂存，任务/操作 `FAILED`。
3. 获取全局 `ReentrantLock`（只包住检查现有状态、必要时释放等待确认、再获取并应用）：
   - 现有插件由 PF4J 同 ID wrapper 或台账/目标文件确定；`sourceKind=LOCAL` 若无台账。
   - 若现有存在，捕获 `ExistingSnapshot`；释放锁，置 `WAITING_CONFIRMATION`，任务进度 50，等待内存 `CompletableFuture<Boolean>` 最多配置超时。取消/超时返回失败，不改运行目录。
   - 确认后再次获取锁，重新读取现有；与确认时的快照不一致（版本、来源类型/名称、文件）则失败“现有插件状态已变化，请重新发起安装确认”。
   - 新插件在锁内检查，如果此时被并发安装则按替换流程要求确认。
4. 应用阶段 `APPLYING`，进度 55–90。写文件事务日志 `{kind:INSTALL, pluginId, target, oldJarPath, backup, oldSha, newSha, oldExisted, oldJarName}` 到 `.store/journal/<opId>.json`。
5. 若旧插件已加载，调用 `unloadPlugin(pluginId,false)`（保留任务历史，取消运行中任务并暂停计划）；失败则删除日志并失败，不碰文件。
6. 旧文件存在则复制到 `.store/backup/<opId>-<oldJarName>`；记录 oldSha。新 JAR 复制到插件目录临时名 `.plugin-store-<opId>.tmp` 后原子移动到规范目标（必要时替换旧路径）。
7. `loadPlugin(target)`；要求返回相同 `pluginId` 且 wrapper 状态 `STARTED`。成功后若是不同旧路径则删除旧 JAR；写/更新台账（来源快照、摘要、jarName、操作人），删除日志与暂存，保留备份清理（可删）；操作/任务成功。
8. 任一步失败：若新 wrapper 存在/加载过先 `unloadPlugin(pluginId,false)`；删除目标新包；旧包存在时从备份恢复到旧路径（若旧路径不同则目标新路径删除），调用 `loadPlugin(oldJarPath)`，验证状态并恢复台账原样；清理日志与暂存，任务/操作失败并给出原因与回滚结果。若旧包恢复加载失败：日志与备份保留，错误明确包含“旧包未加载，备份位置 `.store/backup/...`”，下次启动恢复仍会先回放旧文件。

卸载任务执行：

1. 获取全局锁；按 `pluginId` 找台账，若无台账失败“不是商店管理的插件包”。
2. 检查已加载插件的反向必选依赖；有则失败并列出，不改任何东西。
3. 写 `UNINSTALL` 文件事务日志与备份；若运行时存在调用 `unloadPlugin(pluginId,false)`（取消活动任务、暂停计划、保留历史/业务数据），失败则结束。
4. 删除活动 JAR；失败则清理备份/日志并尝试重新加载旧包，任务失败。成功后删除台账，删日志与备份（备份可在成功后立即删，崩溃时启动日志判断台账是否存在：存在则从备份恢复，不存在则清理）；任务/操作成功。

任务类型：

- `MAIN:plugin-store-install`，显示“插件商店安装”，`isRetryable=false`，默认超时 30 分钟；`getMutexKey` 返回 `""`（下载并发，应用由全局锁串行）。
- `MAIN:plugin-store-uninstall`，显示“插件商店卸载”，`isRetryable=false`，默认超时 5 分钟，互斥键同上 `""`。

## 8. 启动恢复

`PluginStoreRecoveryRunner implements ApplicationRunner @Order(10)`：

1. 清空 `.store/staging` 下全部内容，记录日志。
2. 逐个读取 `.store/journal/*.json`：
   - `INSTALL`：若目标路径存在且备份存在，删除目标（若目标与 oldJarPath 不同）并把备份复制回 `oldJarPath`；若 `oldExisted=false` 则删除目标。结束后删除日志与备份。这样 PF4J 后续自动加载只看到完整旧包或没有新包。
   - `UNINSTALL`：若 `plugin_store_installed` 中仍有该 `plugin_id`，从备份恢复旧 JAR（保留台账）；若台账已删除，则不恢复、只清日志备份。
3. 扫描台账：若某行 `jarExists=false` 且 PF4J 尚未加载（Runner 在加载之前，仅看文件），删除该台账行并告警；若文件存在则保留。
4. 备份目录中无对应日志/操作的文件可按时间清理超过 24 小时者（不强制）。

回放必须幂等；单文件失败只记录错误并保留日志，不删除证据。

## 9. 前端页面

路由 `/extensions/store`，扩展中心静态菜单“插件商店”，`meta.navPath` 指向该路由；页面标题“插件商店”。普通登录用户可看；写操作按钮用 `userStore.isAdmin` 隐藏且后端仍强制管理员。

布局与交互：

- 左侧 300px 左右“插件源”面板：标题+管理员“添加源”按钮；源项显示名称、GitHub/Gitee 徽标、`owner/repo`、启用/禁用、资产数、上次成功时间、刷新失败图标/错误摘要；管理员有编辑/刷新/禁用/启用/删除操作，行点击选中（禁用源不可选）。空态：图标+“还没有插件源”+“添加第一个源”。无启用源时右侧引导启用/添加。
- 右侧“可安装插件”区域：标题显示选中源名称与“刷新”按钮；表格列：Release/tag（名称、tag、预发布标签、发布时间）、资产文件名（大小）、状态（已安装/进行中/等待确认/失败）、操作（安装/重装/查看任务/取消等待）。关键词搜索（仓库、tag、文件名，客户端过滤）、预发布筛选（全部/仅正式/仅预发布）、分页 20 条可选 10/20/50。无资产空态区分：刷新成功 0 条 vs 无缓存/刷新失败。
- 添加/编辑源对话框：名称（可选）、仓库地址、访问令牌 password 输入（编辑时提示“留空保留现有令牌”，有令牌时显示“已配置”与“清除令牌”勾选）；保存时加载禁用重复提交，错误文本来自后端，不清空输入。地址辅助说明只接受 GitHub/Gitee 仓库完整 HTTPS 地址。
- 删除源确认：说明只移除源与目录缓存，已安装插件不受影响；禁用确认同样说明。
- 安装：点击调用安装 API，立即在行上显示进度并从操作接口每秒轮询，直到终态或等待确认。`WAITING_CONFIRMATION` 时弹确认框：候选 `pluginId/version/名称` → 现有版本、类型（本地/商店）、来源、路径；本地接管文案明确“将替换本地版本并纳入商店管理”；按钮“确认替换/取消”。确认后继续轮询；取消调用 cancel 后展示已取消。轮询页面卸载时清理定时器；网络瞬断不立即判定失败，显示重连并继续有限轮询。
- 安装完成刷新左源计数/右侧资产与“已安装”台账区域/现有插件列表无需刷新。页面下方或侧栏“已安装商店包”表格：pluginId、版本、来源、摘要前 12 位、安装时间与运行时状态、管理员“卸载”（确认说明保留业务数据与历史，只删插件代码和台账）。
- 公共样式用 Element Plus 与全局 CSS 变量，不引入新依赖、不改主题契约；行操作 loading 防重复提交；失败有可读原因。

## 10. 验证

后端测试（JUnit 5 + Mockito/临时目录）：

- `PluginRepositoryUrlTest`：GitHub/Gitee 合法地址与 `.git`/斜杠归一化；简写、HTTP、子路径、query、其他主机、userinfo 拒绝。
- `PluginStoreRemoteClientParsingTest`：GitHub/Gitee fixture 解析、draft/prerelease、发布时间、assets 过滤 sources/javadoc/tests、截断标记；错误映射。
- `PluginJarInspectorTest`：临时 JAR 的 `plugin.properties`/MANIFEST、缺失字段、依赖/requires、摘要、非 ZIP 拒绝。
- `PluginStoreSourceServiceTest`：添加校验成功才落库、编辑失败保留旧配置、令牌保持/替换/清除、刷新失败保留快照、删源不动台账。
- `PluginStorePackageServiceTest`：新插件安装、替换确认超时/取消不动运行时、确认后状态变化中止、依赖阻挡、升级加载失败回滚旧包、回滚也失败明确报告、卸载保留台账外数据、删源后卸载仍可。
- `PluginStoreRecoveryRunnerTest`：未提交安装回放旧包、新装未提交删除、卸载未删台账恢复、事务完成清理。
- `PluginStoreControllerSecurityTest`（如上下文成本可控）：至少验证写接口带管理员 PreAuthorize，读接口不要求。
- `DatabaseSchemaContractTest`：三方言 schema 与 SQLite 迁移包含三表关键列。

前端：

- `pluginStore` API 单测：URL、方法、params/data、silent 行为。
- `views/pluginStore.test.js`：源列表/选择加载与无缓存、空态、搜索/预发布筛选/分页、管理员控件显隐、添加/编辑/删除/刷新调用、安装轮询到等待确认→确认/取消、安装完成刷新、卸载确认。mock API 与定时器。
- `npm run test:run`、`npm run build`；后端 `mvn -pl core -am test` 或模块可用测试（离线依赖不足时说明）。

手工/接口验收：

1. 后端测试环境或实际服务添加 GitHub/Gitee 源（外部可达时）并看到源列表、缓存资产；断网刷新保留旧列表并标失败。
2. 使用本地 fixture JAR 走新装→台账出现→重装需确认→取消不变→降级/升级→失败回滚→卸载；确认重启后状态一致。
