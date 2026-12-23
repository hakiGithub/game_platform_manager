# ADR-0024: 云盘能力上提为主应用宿主服务（clp-sdk 嵌入）

- 状态：Accepted
- 日期：2026-09-15
- 关联：[ADR-0002](0002-main-app-plugin-scope-isolation.md)（范围隔离，本 ADR 扩展其 Extension 存储边界）、[ADR-0016](0016-rcon-host-capability.md)（同类宿主能力先例）

## Context

L4D2 地图中心需要"一键转存后下载"能力：从网盘分享链接（夸克/百度/阿里/天翼/迅雷/OpenList）把地图资源转存到平台托管的网盘账号，再下载到游戏主机。本地姊妹项目 `cloud_list_platform` 提供零 Spring 的 `clp-sdk`（`io.github.hakigithub:clp-sdk:0.2.0`，本地 `mvn install` 依赖；坐标与平台 SDK 同域），封装多 Provider 凭证、分享转存、列目录、直链与流式下载。

设计约束：

- 云盘账号（含 Cookie 等敏感凭证）是平台级资产，非 L4D2 专属；账号管理页放主前端，不出插件。
- 不新增数据库表。
- 转存不使用 SDK 的异步 TransferJob 体系，由业务方（插件）以同步语义实现自己的转存+下载编排。
- clp-sdk 索引/搜索/订阅能力不引入（避免 `clp-storage-jdbc` 建索引表）。

## Decision

1. **云盘传输层归主应用 core**：core 嵌入 `clp-sdk`（进程内一实例，`AutoCloseable` 生命周期随应用），依赖 clp-sdk 及全部 provider 模块（baidu/bdpan/quark/uc/aliyun/cloud189/xunlei/yun139/openlist）。plugin SDK 暴露 `CloudDriveService` 编程接口，形态复刻 RCON 的传输层/语义层切分（ADR-0016）：宿主只认"凭证 + 路径 + 操作"，不理解任何游戏/地图语义。不引入索引、搜索、订阅。

2. **ExtensionClient 宿主化（保留命名空间 `platform`）**：core 以保留 pluginId `"platform"` 实例化 `ExtensionClientImpl`，云盘账号模型声明 `@ExtensionModel(strategy = SHARED, group = "platform", kind = "cloud_account")`，数据落主应用启动时自动创建的既有 `extensions` 共享表——**不新增任何表**。插件绑定的 pluginId 不同于 `platform`，按 group_name 过滤天然互相不可见，隔离双向成立。ADR-0002 的"core 不含插件表"不受影响：`extensions` 是宿主共享表，插件专属表规则不变。`platform` 保留名记入本 ADR 为约定，真实插件不得取该 ID。

3. **账号管理 REST + 主前端页面**：core 出管理员权限的账号三件套 REST（CRUD / `verify` 凭证验证 / `quota` 配额查询），凭证字段以主应用现有 AES 体系加密后落 spec，任何接口不回显明文（仅脱敏尾号）。页面挂 `/system/accounts`，菜单名"云盘账号"；Header 的"账号与安全"占位跳转本次不动（平台账号语义与云盘账号无关）。

4. **转存/列目录/直链/下载只走 SDK 编程接口，不出 REST**：这些是业务语义，归调用方插件。`CloudDriveService` 以账号 name + 相对路径寻址，账号默认挂载点为 `/{providerType}/{accountName}/`，由宿主隐式派生，不做独立挂载管理。

5. **同步转存契约**：`transfer(account, shareUrl, targetPath, timeout)` 阻塞至完成并返回转存后的目标路径，供业务方（如 l4d2 地图中心的转存后下载编排）直接续接下载；默认超时 10 分钟、做成服务参数。clp-sdk 0.1.0 没有公开的 Job 取消 API，因此超时语义是**抛错并返回 jobId，底层作业可能继续执行**，不承诺远端取消；后续取消能力见独立票据。任务状态机、重试、进度展示一律由业务方实现（主应用任务中心扩展点照旧归插件 `TaskHandler`）。

6. **构建前置**：clp-sdk 及 Provider 0.1.0 未发布公共仓库，构建前需在 `cloud_list_platform` 执行 `mvn -DskipTests install` 安装全模块（含按需追加的 `clp-provider-aliyun`/`xunlei`/`yun139`）；该步骤写入构建脚本说明。

## 增补（2026-09-15）：起始目录下拉选择

- **两段式交互**：SDK 目录浏览要求账号已存在（浏览即探活），新增账号时起始目录手填（默认整盘）；保存后在账号列表对该账号点「起始目录」→ 级联懒加载浏览（el-cascader + checkStrictly，任意层级可选，失败降级手输）→ 选中即生效。
- **目录浏览按路径寻址**：`GET /api/cloud/accounts/{name}/folders`（管理员）只接受账号内路径；响应同时保留 `id` 与 `path`，但 `value` 始终为 `path`，前端直接作为下一次 `path` 回填。ID 仅作展示/审计元数据，避免 ID 型 provider 把文件夹 ID 当路径查询。
- **应用语义**：`POST /api/cloud/accounts/{name}/root-dir` 只接受账号内路径，并持久化到 `CloudAccountSpec.rootPath`（宿主侧起始目录，独立于 provider settings）。路径型 provider（quark/baidu/uc）同步写入 settings `rootPath`；ID 型 provider（cloud189/aliyun/xunlei）不把路径写入 `rootFolderId`，而是在重建默认挂载前按路径逐级列目录解析 provider 原生根值（cloud189 根为 `-11`，其余 provider 根语义由各自 SDK settings 决定）。路径命名空间随之切换，已转存产物需重新寻址——前端弹明确警告。
- **挂载重建**：宿主启动对账会按 `spec.rootPath` 重新解析原生根值；已有挂载的 `rootPath` 不一致时删除后重建，避免引擎态与扩展表权威态分叉。
- **SDK 边界**：cloud189 可用数字 ID 作为 mount root（SDK 会把 `-11` 规范化为 `/-11`，再由 cloud189 client 还原 ID）。Aliyun/Xunlei 的 `createMount` 只把非空 root 当路径规范化，尚无“文件夹 ID → 已校验 mount root”的公开 API；平台侧逐级路径解析可得到 ID，但无法安全穿透该 mount 归一化。因此这两个 provider 的子目录起始目录会 fail closed（保持整盘根，明确报错），见独立 triage 票。

## Consequences

- 主应用新增 OkHttp 依赖，Jackson 版本需与 clp-sdk 对齐；全 provider 依赖进入 core（parentFirst classloader），插件无需重复打包。
- 后续第二个插件需要云盘能力时直接复用 `CloudDriveService`，无需再上提。
- `extensions` 表首次承载宿主数据，ExtensionClient 语义从"插件唯一持久化入口"扩展为"插件与宿主共享的扩展存储入口（按 group 隔离）"。
- SDK 的订阅追更、跨盘搜索能力被明确排除，未来引入需重议存储（索引表与"不新增表"冲突）。
- l4d2 地图中心的一键转存后下载编排（TaskHandler、下载到主机路径等）不在本 ADR 范围，另行设计。

## Alternatives

- **落在 plugin-l4d2（fat jar 内嵌 SDK）**：被否——云盘账号是平台级资产、账号页要放主前端，且将来多插件复用。
- **独立部署 clp-web + REST 对接**：被否——个人运维场景多跑一个 :9090 进程过重，凭证/Job 状态还要跨进程对账。
- **引入 clp-storage-jdbc 索引**：被否——建索引表违反"不新增表"，当前无跨盘搜索需求。
- **使用 SDK 异步 TransferJob 体系**：被否——主应用已有任务中心语义，插件重启/热部署会取消任务，异步 Job 双轨增加状态对账负担；同步等待 + 超时抛错 + 业务方自编排更简单。clp-sdk 当前不支持撤销底层 Job，这是已记录的能力边界。

## 增补（2026-12-21）：跟随 clp-sdk 升级同步依赖与能力面

clp 上游已补齐移动云盘 139、文件整理、分享预览/选择、OpenList 聚合与同步等能力；主应用
重新安装上游 `0.1.0` 制品并同步适配（坐标不变，行为面扩张）：

- **Provider 依赖**：显式追加 `clp-provider-yun139`（`yun139` 个人云，含分享转存、直链、配额与
  mkdir/rename/move/remove）。`clp-sdk` 继续传递带入 baidu/quark/openlist 与 openlist 传递的
  cloud189；主应用 classpath 经 ServiceLoader 发现全部 9 个 ProviderType。
- **起始目录**：ID 型 Provider 中 `yun139` 与 `cloud189` 一样支持子目录起始目录：按路径逐级
  解析为文件夹 ID 后交给 `createMount`；`aliyun`/`xunlei` 仍 fail closed（其 `RootedSettings`
  尚不还原裸目录 ID）。`yun139` 的整盘哨兵为 `/`。
- **CloudDriveService 扩展**（插件按 `accountName` + 挂载内相对路径调用，自动带调用方审计）：
  - 文件整理：`mkdir`（幂等逐级创建）、`rename`（同目录改名、拒绝覆盖）、`move`（同挂载跨目录、
    目标目录须已存在）、`remove`（目录递归，挂载根拒绝）。返回路径均换回挂载内相对路径。
  - 分享预览：`previewShare(accountName, shareUrl, passcode, maxItems, maxDepth)` 只读遍历
    `openShare/listShare`，返回条目与计数及 `itemLimitReached`/`depthLimitReached`/`countsComplete`；
    不提交转存、不写任何目录。
  - 选择转存：`transfer(..., CloudTransferOptions, timeout)` 透传 `TransferRule`（过滤/重命名）
    与 `TransferSelection`（includePaths/includeDirectories/maxFiles/maxBytes）；为 null 或空等价旧整分享转存。
  - 能力缺失仍抛 `BusinessException`（上游 `NotImplementedProviderException` 语义），由插件降级。
- **OpenList 聚合管理（仅管理员 `/api/cloud/aggregators`）**：聚合实例 CRUD/连接更新/同步周期/
  删除保护与 `POST /{id}/sync`（支持 dryRun/挂载前缀）；响应永不回显管理凭证。
- **OpenList 同步账号镜像**：同步结果在既有 `extensions` 表建只读镜像（`spec.source=OPENLIST_SYNC`、
  `sourceId`、实际 `mountPath`、`rootPath/rootLabel`；不存凭证）。这类账号重贴凭证/应用起始目录
  被拒（凭证与挂载根跟随 OpenList，重新同步覆盖）；`verify/quota/list` 直接使用 SDK 副本，启动对账
  不再对同步账号调用 `replaceSettings`（会被上游以 aggregator-managed 拒绝）。
- **定时同步**：`Aggregator.syncCron` 是纯数据；宿主 `CloudAggregatorSyncScheduler` 独立守护线程
  按 `aggregator-sync-check-ms`（默认 30s；<=0 关闭）扫描到期聚合，成功后回写 `lastSyncedAt`。
  cron 同时接受 5 字段（分/时/日/月/周）与 6 字段（含秒）；脏值在保存时 400。
- **仍不引入**：索引/搜索/订阅（`clp-storage-jdbc` 不进入依赖闭包）、跨挂载移动、文件上传。
