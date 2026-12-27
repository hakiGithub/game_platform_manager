# 插件能力与 SDK API 使用矩阵

> 本文是 [插件登记表](plugins.md) 的**配套盘点文档**。
>
> - `plugins.md` 回答「**哪些游戏有插件、仓库在哪、走哪条通信路线**」——判断有无插件以它为准。
> - 本文回答「**每个插件具体做了什么、用到了宿主 SDK 的哪些能力**」——为插件选型、能力复用、SDK 演进提供依据。
>
> 统计口径：基于各插件仓库源码实际扫描（2026-12-24），非按文档估算。SDK 面以主仓库 `backend/plugin/` 源码为准。

---

## 一、能力面总览

| 维度 | plugin-l4d2 | plugin-dst | plugin-dnf-tw | plugin-sdtd | plugin-stardew |
|------|-------------|------------|---------------|-------------|----------------|
| 游戏 | 求生之路 2 | 饥荒联机版 | DNF 台服 | 7 Days to Die | 星露谷物语 |
| `plugin.id` | `plugin-l4d2` | `plugin-dst` | `plugin-dnf-tw` | `plugin-sdtd` | `plugin-stardew` |
| `gameCode` | `l4d2` | `dst` | `dnf_tw` | `sdtd` | `stardew` |
| 仓库目录 | `plugin-l4d2` | `plugin-dst` | `plugin-dnf-tw` | `plugin-7dtd` ⚠️ | `plugin-stardew` |
| 状态 | 已上线 | 已上线 | 已上线 | 已上线 | **开发中（未登记）** |
| Java 文件数 | 223 | 56 | 70 | 25 | 41 |
| Java 代码行数 | ≈28.9k | ≈7.2k | ≈7.0k | ≈2.1k | ≈3.8k |
| Controller 数 | 20 | 8 | 13 | 7 | 6 |
| 菜单项数 | 18（六组） | 7 | 11 | 6 | 5 |
| **游戏通信路线** | RCON 直连 | tmux send-keys + 日志解析 | MySQL JDBC 直连（5 库） | 游戏原生 HTTP Web API | REST + 自研 bridge 双通道 |

> ⚠️ `plugin-sdtd` 的仓库目录名是 `plugin-7dtd`（游戏俗称），而 `plugin.id` / `gameCode` 用 LinuxGSM 短名 `sdtd`。搜索时两个名字都要试。

---

## 二、各插件功能明细

### plugin-l4d2（求生之路 2）——功能最完整，事实上的 SDK 能力样板

**18 项菜单，六组：**

| 分组 | 菜单项 |
|------|--------|
| 概览 | 仪表盘 |
| 配置管理 | 服务器配置 · 服务器信息 · 预设场景 |
| 运维控制 | 控制台 · 系统监控 · 日志 · 重启管理 |
| 地图管理 | 地图管理 · 地图中心 |
| 玩家管理 | 玩家统计 · 管理员 |
| 扩展与数据 | 插件管理 · 备份还原 · 下载管理 |

**特色能力**（其他插件没有的）：
- VPK 地图文件识别与结构解析（`HostToolingService.runToolScript` 调用 `tooling/vpk_analyze.py`）
- 云盘转存安装（链接转存 → 流式下载 → VPK 校验 → 落位）
- 地图批量上传、在线插件市场、内置插件批装
- 地图爬取定时任务

**注册的任务中心 Handler（6 个 taskType）：** `crawl` / `map-upload` / `builtin-plugin-install` / `builtin-plugin-batch-install` / `cloud-install` / `map-recognize`

### plugin-dst（饥荒联机版）

**7 项菜单：** 服务器控制台 · 房间设置 · 玩家管理 · 玩家统计 · Mod 管理 · 备份管理 · 定时任务

**通信要点：** DST 无 RCON，通过容器内 `docker exec -u linuxgsm <容器> tmux -L <socket> send-keys -t <会话> "<cmd>" Enter` 下发命令，再解析控制台日志取结果。注意容器内用户与 socket 动态后缀（见插件仓库 ADR-0002）。

**注册的任务中心 Handler（3 个 taskType）：** `console-query` / `backup` / `game-update`

### plugin-dnf-tw（DNF 台服 GM 工具）

**11 项菜单：** 仪表盘 · 连接管理 · 账号管理 · 角色管理 · 邮件发放 · 在线监控 · 活动管理 · 拍卖行 · 字典管理 · 版本管理 · 日志查询

**通信要点：** 直连游戏 MySQL，涉及 5 个库：`d_taiwan` / `taiwan_cain` / `taiwan_cain_2nd` / `taiwan_billing` / `taiwan_login`。当数据库在内网时经 `SshTunnelService` 建立隧道访问（唯一需要隧道穿透数据库的插件）。

**注册的任务中心 Handler（3 个：）** `pvf-import` / `auction-run` / `server-version-apply`；另有 2 个定时计划 Handler（气泡发放、拍卖开跑）。

### plugin-sdtd（7 Days to Die）

**6 项菜单：** 仪表盘 · 控制台 · 玩家管理 · 日志 · 事件记录 · Modlet 管理

**通信要点：** 消费游戏原生 HTTP Web API（Basic 鉴权）。插件对外 API 前缀 `\api/plugin/sdtd\`。体量最小、结构最干净，适合作「新插件最小基线」参考。

### plugin-stardew（星露谷物语，开发中）

**5 项菜单：** 概览 · 玩家 · 存档与备份 · 模组 · 日志与控制台

**通信要点：** **Composite 双通道**——
- **读**：`JunimoRestClient`（游戏上游 REST，玩家/状态查询）
- **写**：`PlatformBridgeClient`（自研 C# bridge，6 端点：踢人/封禁/解封/存档/触发事件/备份）

选组合而非继承，是因为两条通道失败语义不同，组合能表达「bridge 未安装」的降级语义。

**其他能力：** API Key 密文存储（AES）、自动备份定时计划、审计日志、模组清单解析。

---

## 三、宿主 SDK 能力使用矩阵

宿主 SDK（`io.github.hakigithub:gpm-plugin:1.0.0`）提供 **7 类宿主能力 SPI** 与若干扩展点。下表为各插件实际引用情况（数字为源码引用处数，`—` 表示未使用）：

### 3.1 宿主服务 SPI（`com.gameplatform.plugin.service`）

| SDK 接口 | 职责 | l4d2 | dst | dnf-tw | sdtd | stardew |
|----------|------|:----:|:---:|:------:|:----:|:-------:|
| `InstanceQueryService` | 实例查询（元信息、状态） | ✅100 | ✅41 | ✅23 | ✅14 | ✅8 |
| `InstanceFileService` | 实例文件读写 | ✅149 | ✅55 | ✅13 | ✅7 | ✅7 |
| `FileAccessService` | 宿主侧文件访问 | ✅16 | ✅30 | ✅3 | ✅1 | ✅3 |
| `RconService` | Source RCON 命令执行 | ✅46 | — | — | — | — |
| `SshTunnelService` | SSH 隧道（穿透内网） | — | — | ✅12 | ✅9 | — |
| `HostQueryService` | 主机信息查询 | ✅8 | — | — | — | — |
| `HostToolingService` | 主机工具/脚本执行、文件摘要 | ✅11 | — | — | — | — |
| `CloudDriveService` | 云盘列表/转存/下载/直链 | ✅12 | — | — | — | — |
| `InstanceArchiveImportService` | 归档导入（校验+原子落位） | ✅7 | — | — | — | — |
| `ScheduleService` | 定时计划增删改查/启停/触发 | —¹ | ✅9 | ✅8 | — | ✅12 |

> ¹ l4d2 已声明 `ScheduledTaskDeclarationExtension` 并通过 `ScheduledTaskHandler` 实现定时任务，但**不注入** `ScheduleService`——计划本身由声明式描述，运行时不直接调用服务。

### 3.2 扩展点实现（`com.gameplatform.plugin.extension` / `schedule` / `task`）

| 扩展点 | 职责 | l4d2 | dst | dnf-tw | sdtd | stardew |
|--------|------|:----:|:---:|:------:|:----:|:-------:|
| `GameEnhancementExtension` | 插件主扩展点（图标/包名/API 端点） | ✅ | ✅ | ✅ | ✅ | ✅ |
| `PluginMenuDeclaration` | 菜单声明 | ✅ | ✅ | ✅ | ✅ | ✅ |
| `InstanceInfoProvider` | 实例动态信息（玩家数等） | ✅ | ✅ | — | — | ✅ |
| `TaskHandlerExtension` | 任务中心 Handler 注册 | ✅ 6 | ✅ 3 | ✅ 3 | — | — |
| `ScheduledTaskHandler` | 定时计划执行体 | ✅ | ✅ | ✅ | — | ✅ |
| `ScheduledTaskDeclarationExtension` | 定时计划声明式注册 | ✅ | — | — | — | ✅ |
| `DeployConfigDeclaration` | 部署配置声明 | — | — | — | — | ✅ |

### 3.3 数据持久化

全部 5 个插件均使用 `ExtensionClient` 做插件自管数据持久化（`ext_plugin_{pluginId}_{resource}` 模式），符合 [ADR-0002](design/adr/0002-main-app-plugin-scope-isolation.md) 的范围隔离约定：

| 插件 | `ExtensionClient` 引用处数 |
|------|------:|
| plugin-l4d2 | 130 |
| plugin-dnf-tw | 47 |
| plugin-dst | 35 |
| plugin-sdtd | 32 |
| plugin-stardew | 17 |

---

## 四、结论与观察

### 4.1 能力梯队分化明显

- **第一梯队 `plugin-l4d2`**：使用了 SDK 的几乎全部能力，且是唯一用到 `HostQueryService` / `HostToolingService` / `CloudDriveService` / `InstanceArchiveImportService` 的插件。**SDK 新能力的实际验证载体**，新增宿主能力应优先在此回归。
- **第二梯队 `plugin-dst` / `plugin-dnf-tw` / `plugin-stardew`**：覆盖实例查询、文件、调度、任务中心等核心面，各有一两个特色能力（DST 的 tmux 通道、DNF 的隧道+JDBC、stardew 的双通道+密文存储）。
- **第三梯队 `plugin-sdtd`**：只用 3 个基础能力，无调度、无任务中心。功能面与其 6 个菜单匹配，属于轻量插件定位。

### 4.2 能力与场景的配对规律

| 场景特征 | 对应 SDK 能力 | 使用插件 |
|----------|--------------|---------|
| 外部服务在远端内网 | `SshTunnelService` | dnf-tw（数据库）、sdtd（HTTP API） |
| 周期性作业（备份/拍卖/活动） | `ScheduleService` + `ScheduledTaskHandler` | dst、dnf-tw、stardew |
| 长耗时作业需进度/取消/日志 | `TaskHandlerExtension` + 任务中心 | l4d2、dst、dnf-tw |
| Source 引擎系 | `RconService` | 仅 l4d2 |

**可复用但未接的能力：** 登记表指出 `fctr`（Factorio）元数据已具备 `rconport` + `rconpassword`，补齐 YAML 标准键即可直接复用 `RconService`；`palworld` 的 REST API 默认开启（端口 8212）未接。

### 4.3 值得注意的不一致点

1. **定时计划有两种接入姿势**
   - **声明式**（`ScheduledTaskDeclarationExtension`）：计划形态由插件静态声明 —— l4d2、stardew
   - **服务式**（注入 `ScheduleService` 动态增删改）：dst、dnf-tw、stardew（两者混用）

   两种都受支持，但混用会增加理解成本。新插件建议优先声明式，仅在需要运行期动态调整计划时注入服务。

2. **定时计划与任务中心是两套体系**（ADR-0011 平台约定），`TaskHandler` 管「用户主动提交的作业」，`ScheduledTaskHandler` 管「定时触发的作业」。DST 在定时计划内部提交任务中心 Handler 并等待完成，属于第三种用法，实现最重也最灵活。

3. **`plugin.properties` 扩展字段不统一**：l4d2 额外声明 `plugin.tooling.scripts=tooling/vpk_analyze.py`（配合 `HostToolingService.runToolScript`），其余四个没有。若要复用该能力需照此声明。

### 4.4 文档缺口

- `plugins.md` 仅登记 4 个**已上线**插件，`plugin-stardew` 处于开发中未入表——这是设计如此，但盘点时容易遗漏。
- `plugins.md` 中「Java 文件 / 后端行数 / 前端页面」等规模数据与当前源码统计已存在偏差（如 dnf-tw 实际 70 个 Java 文件，表内写 47）。**规模数据请以本文第一节为准**，`plugins.md` 维护者可在下次登记时同步。

---

## 五、维护说明

新增或改动插件时，需同步更新本文：

1. **新增插件**：在第一节总览、第二节明细、第三节矩阵中补一列。
2. **新增宿主能力**：确认哪些插件接入，更新 3.1 矩阵；若全部插件都未使用，考虑该能力是否需要引导落地。
3. **统计口径**：Java 文件数与行数不含 `target/`、`node_modules/`；引用处数为源码中该符号出现次数，用于横向对比，不代表精确 API 调用数。

### 相关文档

- [插件登记表](plugins.md) — 权威的「游戏 ↔ 插件」映射
- [插件开发指南](plugin-development/README.md)
- [ADR-0002 主应用与插件范围隔离](design/adr/0002-main-app-plugin-scope-isolation.md)
- [ADR-0016 RCON 宿主能力](design/adr/0016-rcon-host-capability.md)
- [ADR-0017 实例信息 Provider 扩展点](design/adr/0017-instance-info-provider.md)
- [ADR-0024 云盘宿主能力](design/adr/0024-cloud-drive-host-capability.md)
- [ADR-0025 L4D2 云盘地图安装](design/adr/0025-l4d2-cloud-map-install.md)
- [ADR-0011 定时任务管理](design/adr/0011-scheduled-task-management.md)
