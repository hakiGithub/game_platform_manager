# Minecraft（我的世界）服务端调研报告

> 调研日期：2026-12-24
> 用途：为 GPM（GamePlatform）开发 `plugin-minecraft` 插件提供事实依据
> 证据等级：`[确认]` = 已读到源码 / 官方文档 / 实测 API 响应原文；`[推测]` = 基于证据的合理推断，未直接验证
> 实测环境：本机 PowerShell 7 直连各 API（`Invoke-WebRequest`），响应状态码与正文片段已记录在案

---

## 0. 结论摘要

### 0.1 一句话定论（给架构决策用）

**Minecraft Java 版是四个候选插件里"通信路线最干净"的一个 —— 它有官方内建、无需装插件、协议稳定二十年的记事本 TCP 协议（RCON），宿主的 `RconService` 只要补三个补丁就能直接复用；真正的工作量不在通信，而在于"服务端生态分叉极多 + 版本格式频繁破坏性变更"。**

### 0.2 五条最关键的判断

#### 判断一：宿主 `RconService` **可以复用，但必须改三处**，不改则"单包命令能跑、长输出必截断、并发必串包"

这是本次调研最重要的一条。宿主的 `RconService` 是按 **Source RCON（Valve SRCDS）** 实现的，而 Minecraft 虽然"自称实现了 Source RCON"（minecraft.wiki 原话："it's an implementation of the Source RCON protocol"），但两者在 **3 个字节级行为** 上不同。下面每一条都有源码级证据，详见 §3.2：

| # | 差异 | Source（宿主现状） | Minecraft（实际行为） | 不改的后果 |
|---|---|---|---|---|
| **D1** | **包必须整包单次写出** | 无要求，分片写合法 | **服务器每次 `read()` 只读一个 socket 包，多读或读不全就断开连接** | 用 `BufferedOutputStream` 或分两次 `write()` 会随机被踢，表现为"命令偶发无响应 / 连接重置" |
| **D2** | **无"双包结束哨兵"** | SRCDS 会把客户端发的**空 `RESPONSE_VALUE`(type 0)** 原样回吐，据此判断响应结束 | **不原样回吐**，而是返回一条 `Unknown request` 文本（type 0，同 request id） | 长输出（>4096 字符）被截断；`list` 在百人服、`help`、`plugins` 都会被切 |
| **D3** | **鉴权成功无前置空包** | SRCDS 会先发一个空 `RESPONSE_VALUE` 再发 `AUTH_RESPONSE` | **不发前置空包**，直接回 `AUTH_RESPONSE`(type 2, 同 id) | 若宿主按"跳过第一个包"写，会把成功当失败 —— 反之若宿主按"跳过前置空包"已实现则**无需改**（见 §3.2 判定） |

> **结论**：type 值本身（3/2/0）与 Source **完全一致**，`-1` 表示鉴权失败**也一致**，小端序**一致**，`2 字节 null` 填充**一致**。所以**不是"协议不兼容"，而是"3 个状态机细节不同"**。改动量大约是 80~150 行 Java，属于"可控的一周内工作量"。

#### 判断二：版本号体系已经换了 —— 平台现有 `minecraft.yml` 的 `version: "1.20.1"` 已过时 20 个大版本

Mojang 在 **2025-12-16**（26.1 Snapshot 1）宣布改用 **CalVer**：`年.掉落序号.补丁`。截至目前：

- 最新正式版 **26.4.1**（2026-12-17 发布）`[实测 launchermeta]`
- 已发布的 CalVer 正式版：**26.1 / 26.1.1 / 26.1.2 / 26.2 / 26.3 / 26.4 / 26.4.1** `[实测 fill.papermc.io/v3]`
- **26.1 起要求 Java 25**（不再是 17/21），平台 `dependencies.java: ">=17"` 描述已严重偏低 `[确认]`

#### 判断三：**PaperMC 官方 API v2 已经下线（HTTP 410 Gone）**

`https://api.papermc.io/v2/projects/paper` → **HTTP 410 Gone**（实测）；`https://api.papermc.io/v3/...` → **HTTP 403 Forbidden**（实测）。
**新地址是 `https://fill.papermc.io/v3/`**（实测 200）。任何照抄旧教程写的 `api.papermc.io/v2` 集成代码都会直接挂。详见 §6.2。

#### 判断四：**Crafty Controller 用 stdin，MCSManager 用 RCON** —— 两个开源面板走了两条完全不同的路，我们的选择应偏向 MCSManager

读到源码后发现的分野（详见 §8）：

- **Crafty Controller**：`app/classes/shared/server.py` 的 `send_command()` 就是 `self.process.stdin.write(f"{command}\n")` —— **纯 stdin 管道**，完全不用 RCON `[确认，读了源码]`
- **MCSManager**：`daemon/src/entity/commands/steam/rcon_command.ts` 用 `rcon-srcds` 库连 RCON，**每次命令新建连接、执行完即断开**（`rconServer.disconnect()`）`[确认，读了源码]`

前者简单但和"容器化 + 跨主机"架构天然冲突（父进程必须自己持有子进程）；后者跨主机友好，正好契合 GPM 的"宿主管实例、插件管语义"分层。**推荐 RCON 为主通道。**

#### 判断五：1.20.3 起 `/list` 输出格式变了 —— 这是最容易踩的解析坑，而且已经踩过两次

`list` 命令返回文本经历了 **3 代**：

| 代际 | 输出样例 | 退出历史版本 |
|---|---|---|
| 第 1 代 | `There are 2/20 players online: a, b` | < 1.20.3 |
| 第 2 代 | `There are 2 of a max of 20 players online: a, b` | 1.20.3 ~ 26.1 |
| 第 3 代（Paper 26.2 起） | `There are 2 out of maximum 20 players online.` | 26.2+（Paper 侧实测报告）`[确认，见 PR]` |

**用一个正则只能匹配一代。必须写多正则 fallback，或者干脆别解析文本。**

### 0.3 推荐范围（MVP → 完整）

| 阶段 | 服务端范围 | 理由 |
|---|---|---|
| **MVP** | **Paper / Purpur（Java）+ Velocity（代理）** | 覆盖 90%+ 的国内/国外商业服；RCON + Query 全支持；配置文件结构统一 |
| **MVP+** | 加 **Fabric / NeoForge**（整合包服） | mod 管理是刚需；加载器元数据都有公开 API（§6.4/6.5） |
| **二期** | 加 **Vanilla / Spigot / Folia** | 与 Paper 同一目录结构，增量成本极低 |
| **不建议一期做** | **基岩版 BDS** | 无 RCON，只有 stdin + 8888 UDP 查询；且 GPM 现有 `mcb.yml` 端口配置全错（见 §1.6） |
| **不建议做** | **Waterfall** | **官方已 EOL（end of life），Paper 团队不再维护** `[确认]` |

### 0.4 三项技术风险（详见 §9）

1. **RCON 是明文 TCP，且 MC 服务端对"非整包写入"零容忍** —— 若宿主 `RconService` 用了缓冲流/分片写，生产环境会出现"偶发命令丢失"，极难复现定位。
2. **世界存档格式在 26.1 被彻底重构** —— `DIM-1`/`DIM1` 变成 `dimensions/minecraft/the_nether` 等，`playerdata` 变成 `players/data`。任何"直接读玩家 NBT / 备份白名单"的代码必须按版本分叉。
3. **`ops.json` / `whitelist.json` 的"文件 vs 命令"双写不一致** —— 手工改文件后不 reload，服务端内存里还是旧列表；反过来用命令改了、但服务端又崩溃没落盘，文件还是旧的。必须定一条"唯一真相源"规则。

### 0.5 需要用户拍板的问题

见 §9.4，共 6 个，最重要的三个是：
- **是否同意改宿主 `RconService`**（加单包写 + 哨兵器）？还是插件侧自己实现一份 MC 专用 RCON 传输？
- **`minecraft.yml` 的 `version` 默认值定哪个**（26.4.1 最新 vs 1.21.11 生态最全）？
- **`mcb`（基岩版）/ `vpmc` / `wmc` / `pmc` 这四个重复元数据怎么合并**？

---

## 1. 服务端生态与选型树

### 1.1 全景表：谁是本体，谁是代理

**术语澄清**：Minecraft 的"服务端"分两类 —— **服务端本体（Server）** 承载世界与玩家；**代理（Proxy）** 不承载世界，只做"玩家从哪个入口进 → 转发到哪个后端服"的路由与跨服传送。

| 名称 | 类别 | 谱系（谁 fork 谁） | 插件/Mod 体系 | 配置文件格式 | RCON | Query | 维护状态 |
|---|---|---|---|---|---|---|---|
| **Vanilla（原版）** | 服务端本体 | Mojang 官方 | **无**（只有数据包 datapack） | `server.properties` | ✅ 原生 | ✅ 原生 | ✅ 官方持续维护 `[确认]` |
| **Spigot** | 服务端本体 | CraftBukkit → Spigot（SpigotMC 团队） | Bukkit/Spigot 插件（`plugins/*.jar`） | `.properties` + `.yml` | ✅ | ✅ | ⚠️ 仅老版本免费构建（新版需 BuildTools 自编）`[确认，hub.spigotmc.org/versions 可查]` |
| **Paper** | 服务端本体 | Spigot → Paper（PaperMC 团队） | Bukkit + **Paper 专有 API**（插件仍放 `plugins/`） | `.properties` + `.yml` + **`config/paper-*.yml`** | ✅ | ✅ | ✅ **社区事实标准**，Build 每日更新 `[确认，fill v3 有 26.4.1 build]` |
| **Purpur** | 服务端本体 | Paper → Purpur | 同 Paper（**完全兼容 Paper 插件**） | 同 Paper + `purpur.yml` | ✅ | ✅ | ✅ 活跃，26.3 为当前版本 `[确认，api.purpurmc.org]` |
| **Folia** | 服务端本体 | Paper → Folia（区域化多线程） | Paper 插件需适配（API 不同） | 同 Paper | ✅ | ✅ | ⚠️ 实验性，仅部分版本 `[确认，fill v3 列出 folia]` |
| **Fabric** | 服务端本体（加载器） | FabricMC 社区 | Fabric **Mod**（`mods/*.jar` + `fabric.mod.json`） | 各 mod 自定（`config/*.toml` 居多） | ✅* | ✅* | ✅ 活跃 `[确认，meta.fabricmc.net]` |
| **Forge** | 服务端本体（加载器） | Forge 老牌 | Forge Mod（`mods/*.jar` + `META-INF/mods.toml`） | `config/*.toml` | ✅* | ✅* | ✅ 维护中 `[确认，files.minecraftforge.net promos]` |
| **NeoForge** | 服务端本体（加载器） | Forge 1.20.1 → 分裂独立的 NeoForge | NeoForge Mod（`META-INF/neoforge.mods.toml`） | `config/*.toml` | ✅* | ✅* | ✅ **1.20.2+ 起社区主推** `[确认]` |
| **Quilt** | 服务端本体（加载器） | Fabric → Quilt | Quilt Mod（兼容 Fabric mod） | 同 Fabric | ✅* | ✅* | ⚠️ 活跃度明显低于 Fabric `[确认，meta.quiltmc.org 可查]` |
| **Velocity** | **代理** | PaperMC 团队独立项目 | Velocity 插件（API 与 Bukkit **不兼容**） | `velocity.toml` | ✅ | ✅ | ✅ **Paper 团队唯一推荐代理** `[确认，官方 comparison 文档]` |
| **BungeeCord** | **代理** | SpigotMC 团队 | BungeeCord 插件 | `config.yml` | ✅ | ✅ | ⚠️ 仍在维护，但生态在萎缩 `[确认]` |
| **Waterfall** | **代理** | BungeeCord → Waterfall（PaperMC） | 同 BungeeCord | `config.yml` | ✅ | ✅ | ❌ **已 EOL，不再维护** `[确认，README 明示]` |

> \* Fabric/Forge/NeoForge/Quilt **本身不是独立进程**，它们是"加载器 + 原版服务端"的组合。它们**使用原版的服务端进程**，所以 RCON/Query **只要配置了 `enable-rcon=true` 就一定有**——这一点很重要：**mod 服也能用 RCON**，不需要装额外插件。`[确认，因为 RCON 由原版 `net.minecraft.server.rcon` 包提供，加载器不替换它]`

**关键结论**：
1. **Paper/Purpur/Spigot/Vanilla 都是"服务端本体"且都内建 RCON**，我们的通信路线通吃。
2. **Velocity/BungeeCord/Waterfall 是"代理"，它们不承载世界** —— 代理上`/list`返回的是"代理上的玩家"（即所有后端服之和），且**代理没有 `plugins/`，只有 `plugins/`（Velocity 插件）**，不要和 Bukkit 插件混。
3. **Waterfall 不要在平台里宣传** —— 已 EOL。

### 1.2 选型树（给用户看）

```
你的服是「多服务器组网」（大厅 + 多玩法服互相传送）吗？
├─ 是 ─────────────────────────────────────────────┐
│   用代理。                                      │
│   需要跨服变量/现代 API/安全转发？              │
│   ├─ 是 → Velocity  ✅（Paper 团队唯一推荐）    │
│   └─ 否 → BungeeCord（⚠️ 老生态，建议还是上 Velocity）│
│   后端服配 Paper/Purpur + 安装 Velocity 的    │
│   转发插件（paper-global.yml 里配 forwarding）  │
└─────────────────────────────────────────────────┘
└─ 否（单服）───────────────────────────────────┐
    要装 Bukkit 系插件（EssentialsX/LuckPerms/WorldEdit…）？
    ├─ 要 → 用 Paper（想更多玩法开关 → Purpur）
    │        装了插件还要跑 Fabric mod？
    │        └─ 用 hybrid（Mohist/Arclight，⚠️ 兼容性差，不推荐）
    └─ 不要插件，只要 mod？
        ├─ 要 → 用 Fabric 或 NeoForge
        │        （1.20.2+ 新整合包基本是 NeoForge；
        │          轻量/性能取向是 Fabric）
        │        装了 mod 还要跑 Bukkit 插件？
        │        └─ 用 hybrid（Cardboard/Arclight，⚠️ 不推荐）
        └─ 都不要 → Vanilla（最省心，但没有插件生态）
```

**给 GPM 的落地含义**：

- "服务端类型"应该是 **部署期的一个下拉选项**（`TYPE`），而不是四个不同的 gameCode。GPM 现在有 `minecraft` / `pmc` / `vpmc` / `wmc` / `mcb` **五套元数据**，这是历史遗留的重复，应当收敛成"一个 `minecraft` gameCode + 一个 `type` 枚举"。详见 §1.6。

### 1.3 各实现的配置文件位置与格式

**共同点**：所有 Java 服务端（含 Paper/Purpur/Fabric/Forge/NeoForge）**都以"工作目录"为根**，`server.properties` 就在工作目录下。这是 minecraft.wiki 明确说的：

> "`server.properties` is located in the current working directory of the server software. That means if the server is started from some directory, the file will be also placed in that directory." `[确认]`

| 文件 | 位置 | 格式 | 谁生成 | 能否在线改 | 备注 |
|---|---|---|---|---|---|
| `eula.txt` | 根目录 | `.properties`（仅 `eula=true`） | 首次启动 | ❌ 需重启 | 不设 `true` 服务端**直接退出**。itzg 镜像用 `EULA=TRUE` 环境变量代填 `[确认]` |
| `server.properties` | 根目录 | `.properties`（UTF-8，load 失败回落 ISO-8859-1） | 首次启动 + **每次启动重写** | ❌ **需重启** | 见 §4.5 重要提醒：**服务端启动时会重写此文件**，会覆盖我们的编辑并丢弃注释 `[确认]` |
| `ops.json` | 根目录 | **JSON 数组** | 首个 `op` 命令 | ✅ 但需 `/reload` 或命令 | 字段 `uuid` / `name` / `level`(1-4) / `bypassesPlayerLimit` `[确认]` |
| `whitelist.json` | 根目录 | **JSON 数组** | 首个 `whitelist add` | ✅ 但需 `/whitelist reload` | 字段 `uuid` / `name`；**1.20 前是 `white-list.txt`** `[确认]` |
| `banned-players.json` | 根目录 | JSON 数组 | 首个 `ban` | ✅ 需 reload | 含 `expires`（RFC 时间串）/ `reason` / `source` |
| `banned-ips.json` | 根目录 | JSON 数组 | 首个 `ban-ip` | ✅ 需 reload | 上述两者在 **Paper 文档中明确列在 `world/dimensions/<ns>/<key>/` 段落**，但实际是根目录 `[推测：Paper 文档把"根目录文件"和"world 内文件"混排了，见 §2.1]` |
| `usercache.json` | 根目录 | JSON 数组 | 自动 | ✅ 只读 | `{name, uuid, expiresOn}`，**玩家上线时刷新**，是"名字 ↔ UUID"最便宜的来源 `[确认]` |
| `bukkit.yml` | 根目录 | YAML | Spigot/Paper 首次启动 | ❌ 需重启 | **Vanilla/Fabric 没有此文件** |
| `spigot.yml` | 根目录 | YAML | Spigot/Paper 首次启动 | ❌ 需重启 | 同上 |
| `paper-global.yml` | **`config/paper-global.yml`** | YAML（带 `_version`） | Paper 首次启动 | ❌ 需重启 | Paper 1.19+ 的全局配置；**旧版本在根目录 `paper.yml`** `[确认]` |
| `paper-world-defaults.yml` | **`config/paper-world-defaults.yml`** | YAML（带 `_version`） | Paper 首次启动 | ❌ 需重启 | 世界默认值 |
| `paper-world.yml` | **`world/dimensions/<ns>/<key>/paper-world.yml`** | YAML | 手动创建 | ❌ 需重启 | 单世界覆写 `[确认，Paper 官方文档]` |
| `purpur.yml` | 根目录 | YAML | Purpur 首次启动 | ❌ 需重启 | 仅 Purpur |
| `config/` | 根目录 | 各 mod 自定 | 各 mod | 视 mod | Fabric/NeoForge 生态惯例 |
| `velocity.toml` | 代理工作目录 | **TOML** | Velocity 首次启动 | ❌ 需重启 | `[servers]` / `[advanced]` / `forwarding-secret-file` `[确认]` |
| `config.yml` | 代理工作目录 | YAML | BungeeCord 首次启动 | ❌ 需重启 | BungeeCord/Waterfall |

**给配置编辑器的类型系统建议**（这是 `server.properties` 的坑）：

`server.properties` **所有值在文件里都是字符串**，类型是"由键决定的语义"：

> "All values are strings, but they might be interpreted as integers, booleans, or other types by the software, depending on the key." `[确认]`

所以我们的可视化表单**不能从文件推断类型，必须内置一张键 → 类型的 schema 表**。至少要覆盖 §4.5 列出的核心键。

### 1.4 目录布局（Java 版）

**注意：26.1 做了破坏性重构**。以下是"26.1 之前"与"26.1 及之后"的对照，**两套都要认**：

```
<工作目录>/
├── eula.txt
├── server.properties
├── ops.json / whitelist.json / banned-players.json / banned-ips.json / usercache.json
├── bukkit.yml / spigot.yml            # 仅 Spigot/Paper
├── purpur.yml                          # 仅 Purpur
├── config/                             # Paper 1.19+ 全局配置 + Fabric/NeoForge mod 配置
│   ├── paper-global.yml
│   └── paper-world-defaults.yml
├── plugins/                            # Bukkit 系插件（Paper/Spigot/Purpur）
│   └── <PluginName>/config.yml         # 插件数据
├── mods/                               # Fabric/Forge/NeoForge mod
├── libraries/ , versions/              # Forge/NeoForge 运行库
├── logs/
│   ├── latest.log                      # 当前日志
│   └── <yyyy-MM-dd>-<run-id>.log.gz    # 滚动日志（Paper 默认，见 §3.5）
├── crash-reports/
│   └── crash-<yyyy-MM-dd>_<HH.mm.ss>-server.txt
├── world/                              # ← 「主世界」，名字由 level-name 决定
│   ├── level.dat                       # NBT，全世界元信息（种子/时间/难度/游戏规则）
│   ├── level.dat_old                   # 上一次保存的备份
│   ├── session.lock                    # 锁文件（26.1 前内容随版本变，内含 ☃ U+2603）
│   ├── region/r.<x>.<z>.mca            # ★ 主体存档（Anvil 格式）
│   ├── entities/ , poi/ , data/ , datapacks/ , resourcepacks/
│   └── DIM-1/  (下界，26.1 前)  /  DIM1/  (末地，26.1 前)
│
├── world_nether/                       # ★ 服务端模式下的下界（26.1 前）
│   └── DIM-1/
├── world_the_end/                      # ★ 服务端模式下的末地（26.1 前）
│   └── DIM1/
│
└── [26.1+ 新结构] world/
    ├── dimensions/minecraft/overworld/{region,entities,poi}
    ├── dimensions/minecraft/the_nether/{region,entities,poi}
    ├── dimensions/minecraft/the_end/{region,entities,poi}
    ├── players/data/          # 原 playerdata/
    ├── players/stats/         # 原 stats/
    ├── players/advancements/  # 原 advancements/
    └── data/minecraft/{game_rules.dat, weather.dat, world_gen_settings.dat, ...}
```

**证据**：
- `logs/` / `config/paper-global.yml` / `plugins/` / `world/dimensions/<ns>/<key>/paper-world.yml` / `banned-*.json` / `bukkit.yml` / `spigot.yml` / `usercache.json` / `whitelist.json` 的布局，**逐条来自 PaperMC 官方配置文档的 "Directory" 表** `[确认]`
- 26.1 的世界格式重构（`DIM-1`/`DIM1` → `dimensions/minecraft/the_nether` 等，`playerdata` → `players/data`），来自 minecraft.wiki "Java Edition level format → History → 26.1 snap6" `[确认]`
- `world_nether/` / `world_the_end/` 是**服务端（非单人）模式**下的历史惯例名；单人存档则把维度塞进 `world/DIM-1`、`world/DIM1`。**这个差异是"备份/迁移时最常丢维度"的原因** `[推测：基于 level format 文档中"Deprecated"段落列出 DIM-1/DIM1，并说明服务端用独立目录，未找到单独文档明确"服务端一定用 world_nether"]`

### 1.5 地图插件目录（与 §4.10 呼应）

| 插件 | 配置 | 默认端口 | 证据 |
|---|---|---|---|
| **BlueMap** | `plugins/BlueMap/config/core.conf` + `webserver.conf` | **8100**（可改） | 读源码 `common/src/main/resources/de/bluecolored/bluemap/config/webserver.conf`：`port: 8100`、`enabled: true`、`webroot` `[确认]` |
| **Dynmap** | `plugins/dynmap/configuration.txt` | 8123（默认历史值） | 未在本次读到源码原文，`[推测]`，标注见 §9.3 |
| **squaremap** | `plugins/squaremap/config.yml` | 8080 | 未在本次读到源码原文，`[推测]` |

> BlueMap 有个**必须注意的开关**：`core.conf` 的 `accept-download: false` —— 首次部署必须由用户确认为 `true`（表示接受 Mojang EULA 以允许自动下载客户端资源做纹理），否则地图**渲染出来是纯色**。这是"新装地图插件永远不工作"的头号原因。`[确认，读了 core.conf 注释原文]`

### 1.6 平台现有元数据体检（重要发现）

我读了 `backend/core/src/main/resources/games/` 下的相关文件，结论如下：

#### (1) 五个 gameCode 的真实身份

| 文件 | `name` | 实际是什么 | 问题 |
|---|---|---|---|
| **`minecraft.yml`** | Minecraft Server | **Java 版**（`itzg/minecraft-server` + `TYPE: VANILLA`） | ✅ 正确 |
| **`pmc.yml`** | PaperMC | **Paper = Java 版的一个 TYPE**，不是独立游戏 | ⚠️ 与 `minecraft.yml` 重复；且默认端口写成 `game: 27015 / query: 27016 / rcon: 27017 / steam: 27005` —— **这是 CS/Source 系端口，全错**（Paper 应为 25565/25565/25575，无 steam 端口）`[确认，读文件]` |
| **`vpmc.yml`** | Velocity Proxy MC | **代理**（正确识别） | ⚠️ 端口同样错误（27015/27016/27017/27005）；应为 25565 + 无 Steam 端口 |
| **`wmc.yml`** | WaterfallMC | **代理，且已 EOL** | ❌ 端口错误同上；且**不应再推荐 EOL 项目** |
| **`mcb.yml`** | Minecraft Bedrock | **基岩版**（正确识别） | ❌ 端口 `game: 25565 / query: 25566 / rcon: 25575` **全错**：BDS 用 **UDP 19132**（IPv6 19133），**基岩版没有 RCON、没有 GameSpy Query**（见 §3.6）`[确认]` |

> 任务里提到的 `pcmc`，实际文件名是 **`pmc.yml`**（PaperMC）。

#### (2) `minecraft.yml` 的具体缺陷清单

| # | 位置 | 现状 | 问题 | 建议 |
|---|---|---|---|---|
| 1 | `version: "1.20.1"` | 1.20.1（2023 年） | 落后 20 个大版本 | 改 `"26.4.1"` 或留空走 `VERSION: LATEST` |
| 2 | `dependencies.java: ">=17"` | >=17 | 26.1+ 需 **Java 25** | 改为按 `version` 分档，或直接 `>=25` |
| 3 | `docker.volumes` | `/data` `/config` `/mods` `/plugins` | **`/config` 不存在于 itzg 镜像**（配置在 `/data/config`）；`/mods` `/plugins` 也是 `/data` 子目录 | 只挂 `/data`，其余为镜像内子目录（见 §7.2） |
| 4 | `docker.ports` | `25565:25565` `25575:25575` | **RCON 不应映射到宿主**（明文协议，安全风险）；且缺 `25565/udp`（Query 是 UDP） | 只映射 `25565:25565` + `25565:25565/udp`；RCON 走 docker 网络或 `docker exec` |
| 5 | `docker.env` | 缺 `RCON_PASSWORD` | itzg **默认每次启动随机生成 RCON 密码**，不设则我们永远连不上 | 必须显式设 `RCON_PASSWORD`（或 `RCON_PASSWORD_FILE`） |
| 6 | `configSchema` | 9 键 | 缺 `onlineMode` / `levelSeed` / `levelName` / `levelType` / `gamemode` / `hardcore` / `allowFlight` / `enableCommandBlock` / `simulationDistance` 等 | 见 §4.5 |
| 7 | `customOperations` | 4 项，`type: backup` / `maintenance` 等 | 引用的是**宿主通用操作的命令名**（`backup` / `clean-logs` / `list-players` / `restart`），不是 MC 命令 | 插件接管后应改为走插件自己的 API 或语义化命令 |
| 8 | 缺 `type` 维度 | 只有 `TYPE: VANILLA` | 无法表达 Paper/Fabric/NeoForge | 加 `serverType` 配置项，映射到 itzg 的 `TYPE`（见 §7.1） |

#### (3) LinuxGSM 侧

`linuxgsm.script: mcserver` / `gameCode: mc` —— 与 LinuxGSM 官方服务器列表一致（`mcserver`，短名 `mc`）`[推测：基于任务给的平台现状，未在本次直接抓取 LinuxGSM 仓库；标注见 §9.3]`。

---

## 2. 目录与配置文件布局

（§1.3 / §1.4 已给出全表与树，本节补充"每个文件到底是什么"的细节与易错点。）

### 2.1 根目录 JSON 文件的精确 schema

**`ops.json`** —— 数组，元素：
```json
[
  {
    "uuid": "069a79f4-44e9-4726-a5be-fca90e38aaf5",
    "name": "Notch",
    "level": 4,
    "bypassesPlayerLimit": false
  }
]
```
证据：minecraft.wiki "Server § Operator list" 明确列出 `uuid` / `name` / `level` / `bypassesPlayerLimit` 四字段 `[确认]`。

**`whitelist.json`** —— 数组，元素：
```json
[
  { "uuid": "069a79f4-44e9-4726-a5be-fca90e38aaf5", "name": "Notch" }
]
```
证据：minecraft.wiki "Server § Whitelist"：字段 `uuid` / `name`（BE 版另有 `xuid` / `ignoresPlayerLimit`）`[确认]`。

> ⚠️ **关键规则（来自 wiki 原文）**：`online-mode=false` 的服务器，白名单**按"离线 UUID"校验** —— 由玩家名按 `OfflinePlayer:<name>` 规则算出 `[确认]`。这是"离线服加白名单加不进去"的根因。

**`usercache.json`** —— 数组，元素 `{name, uuid, expiresOn}`。`expiresOn` 是过期时间（约 1 个月）。**玩家上线时刷新**，所以它是"名字 → UUID"最便宜的本地来源，但**只含"曾经上线过的人"**。

**`banned-players.json`** —— 数组，元素含 `uuid` / `name` / `created` / `source` / `expires`（`"forever"` 或 RFC1123 时间串）/ `reason`。
**`banned-ips.json`** —— 数组，元素含 `ip` / `created` / `source` / `expires` / `reason`。

> 这两个文件的字段**没能从 minecraft.wiki 的单页拿到完整 schema**（wiki 的 Server 页面只详述了 whitelist/ops）。**标注 `[推测]`**，实现时应以"读真实文件"为准，不要硬编码字段完整性校验。见 §9.3。

### 2.2 哪些目录不该备份

| 目录/文件 | 要不要备份 | 理由 |
|---|---|---|
| `world*/region/` `world*/entities/` `world*/poi/` `world*/data/` | ✅ **必须** | 存档主体 |
| `world*/level.dat` | ✅ **必须** | 世界元信息 |
| `world*/datapacks/` | ✅ 必须 | 数据包 |
| `plugins/<X>/` 下配置与数据 | ✅ 必须 | 插件数据（权限、经济、地皮） |
| `mods/` | ✅ 建议 | 体积大且可重下，但"某次更新前 mod 组合"值得留 |
| `config/` | ✅ 必须 | Paper 全局配置 + mod 配置 |
| 根目录 `*.json` / `server.properties` / `*.yml` | ✅ 必须 | 权限与配置 |
| **`logs/`** | ❌ **不必** | 纯日志，单文件可到数百 MB；Paper 默认还会 gzip 滚动累积（`ROLLING_LOG_MAX_FILES` 默认 1000）`[确认]` |
| **`crash-reports/`** | ⚠️ 建议单独留最近 N 个 | 排查价值高但体积小 |
| **`cache/`** | ❌ **不必** | Paper/部分插件缓存 |
| **`.paper-remapped/`** | ❌ **不必** | Paper 重映射后的插件 jar，可重建 `[确认，Paper 目录表列出]` |
| **`libraries/` `versions/`** | ❌ 不必（Forge/NeoForge） | 运行库，可重新下载 |
| **`session.lock`** | ❌ **必须排除** | 它不是数据，是锁。备份里带着它，恢复后可能被误判"世界已被占用" `[推测，基于 level format 文档对 session.lock 的描述]` |

**Crafty Controller 的做法**（可参考）：备份配置里 `excluded_dirs` 默认是 `[]`（空），由用户在 UI 里自己加排除项；备份前/后可分别配置"执行前命令 / 执行后命令"（`before` / `after`），并有一个 `shutdown` 开关决定"是否先停服再备份"。`[确认，读了 management_controller.py 的 add_default_backup_config]`

---

## 3. 通信路线

### 3.1 通道对比表

| # | 通道 | 协议/端口 | 能力 | 依赖 | 跨主机 | 实时性 | GPM 可复用度 | 推荐度 |
|---|---|---|---|---|---|---|---|---|
| 1 | **RCON** | TCP，默认 **25575** | 执行**任意**服务端命令（`list`/`say`/`kick`/`ban`/`whitelist`/`time`/`weather`/`save-all`…），拿回文本响应 | `enable-rcon=true` + `rcon.password` | ✅ 直连 TCP | 高 | **宿主 `RconService` 改 3 处** | ⭐⭐⭐⭐⭐ 主通道 |
| 2 | **Query（GameSpy4）** | **UDP**，默认 `query.port`（未设则同 `server-port`=25565） | 只读：`basic`（MOTD/地图/人数/上限/端口/IP）、`full`（KV 明细 + 玩家名单 + 插件列表） | `enable-query=true` | ✅ UDP 直连 | 中（`full` 有 5s 缓存） | 需新写（宿主无此能力） | ⭐⭐⭐⭐ 仪表盘人数 |
| 3 | **Server List Ping** | TCP，同游戏端口 25565 | 只读：MOTD / `version` / `players.online` / `players.max` / `favicon` | **无**（默认开） | ✅ | 高（但有 ping 缓存） | 需新写（轻量） | ⭐⭐⭐⭐ 首选"服务在线"探测 |
| 4 | **stdin 控制台** | 进程 stdin | 同 RCON（因为就是同一个命令解析器） | 需持有进程句柄 / 容器有 stdin | ❌ 仅本机/本容器 | 高 | 宿主有 `docker attach` WS | ⭐⭐ 兜底 |
| 5 | **HTTP / WebSocket API 插件** | TCP | 视插件 | 需装插件 | ✅ | 高 | 需新写 | ⭐⭐ 可选增强 |
| 6 | **日志解析** | 文件/流 | 只读：玩家进出、死亡、聊天、崩溃 | 无 | ✅（SFTP/挂载） | 中（有延迟） | 宿主有日志 WS | ⭐⭐⭐ 补充事件源 |
| 7 | **Server Management Protocol**（26.x 新增） | TCP + TLS | 官方 JSON 管理协议 | `management-server-enabled=true` + keystore | ✅ | 高 | 未评估 | ❓ 见 §9.3 |
| 8 | **基岩版** | **UDP 19132** | 查询用 RakNet ping；控制只有 stdin | 无 | ✅（查询） | 中 | 需新写 | ⭐ 二期 |

### 3.2 ★ 与宿主 `RconService` 的兼容性逐字节分析

这是本次调研最核心的技术判断，逐字节拆开。

#### 3.2.1 包结构：**完全一致**

```
偏移  长度   字段          说明
0     4     Size          int32 LE = 后面剩余字节数 = 4 + 4 + len(payload) + 2
4     4     Request ID    int32 LE = 客户端生成，服务端回显
8     4     Type          int32 LE：3=登录 / 2=执行命令（也是 AUTH_RESPONSE）/ 0=响应
12    N     Payload       ASCII/ISO-8859-1 文本，null 结尾
12+N  2     Padding       两个 0x00
```

- **小端序**：Minecraft 明确是 LE（"Integers are little-endian, in contrast with the Java Edition protocol"）`[确认，wiki RCON]`
- **type 值**：源码常量 `typeResponse=0, typeCommand=2, typeAuthResponse=2, typeAuth=3` `[确认，itzg/rcon-cli 的 `rcon/rcon.go` 顶部常量]`
- **`2` 的双重身份**：`2` 同时是"客户端→服务器的执行命令"和"服务器→客户端的鉴权响应"，**靠方向区分** `[确认，rcon.go 注释 + minecraft.wiki]`
- **填充 2 个 null**：与 Source 完全一致 `[确认]`
- **request id `-1` 表示鉴权失败**：`[确认，wiki："In the event of an auth failure … request ID will be set to -1" + rcon.go `authFailedID int32 = -1`]`

👉 **所以"Source RCON 的包结构"这一层，Minecraft 是逐字节相同的，宿主的序列化代码不用改。**

#### 3.2.2 差异 D1：**必须"整包单次写"**（宿主最可能踩的坑）

**证据（最强的一条）**：itzg 官方 `rcon-cli` 的 `write()` 函数注释原文：

> ```go
> // write sends a packet using a single write to the connection, since
> // the Minecraft server does not cope with a packet arriving in pieces.
> ```

译文：「用**单次 write** 发送一个包，**因为 Minecraft 服务端处理不了被切成多个片段到达的包**。」`[确认，读了 rcon.go 源码]`

**同一份源码在 `Execute()` 里还有第二条相关注释**：

> 「The terminator is deliberately sent **only now that the server has started responding**, rather than along with the command. The Minecraft server **expects each read from the socket to give it exactly one packet and closes the connection otherwise**, which is what two packets written back to back tend to cause.」

译文：「哨兵包**故意在服务器开始响应之后才发**，而不是和命令一起发。Minecraft 服务端**期望每次 socket `read()` 恰好拿到一个包，否则就关闭连接** —— 而两个包背靠背写下去通常就会造成这种情况。」

**这两条注释极其重要**，它们揭示了一个具体的实现约束：

1. `write()` 必须**一次性**把 `Size+ID+Type+Payload+0x00+0x00` 全部写到 socket。
2. **不能把"命令包 + 哨兵包"合并成一次 write**（因为服务端一次 `read()` 只想拿一个包）。
3. 推论：如果宿主用 `DataOutputStream` 包装 `BufferedOutputStream`，而缓冲未 flush，**两个包可能被内核合并成一个 TCP 段**，服务端一次 `read()` 读到 2 个包 → **直接断连**。

**⚠️ 这里有一个需要向宿主侧确认的细节**：上述"每次 read 恰好一个包"的行为，**在 TCP 上严格来说不成立**（TCP 是字节流，没有消息边界）。它之所以被这么多客户端当真，是因为 MC 服务端读包用的是"读满 `size` 长度"的语义；但"多包粘连"确实会破坏它的读取逻辑。itzg 的 `rcon-cli` 用"单次 write + 延迟发哨兵"绕过了它。**我们的实现应照抄这个策略。** `[确认：这是 itzg 官方实现的选择；具体服务端代码本次未逐行读到，标注为"行为已知、机制未逐行验证"]`

#### 3.2.3 差异 D2：**没有"双包结束哨兵"，返回 `Unknown request`**（宿主第二可能踩的坑）

**Source 的标准做法**（Valve SRCDS）：客户端发完命令后，再发一个 **payload 为空的 `SERVERDATA_RESPONSE_VALUE`(type 0)**；SRCDS 会把它**原样回吐一个同 id 的空响应包**。客户端读到这个回显 → 说明前面所有分包都到齐了。`[确认，minecraft.wiki "Fragmentation" 段落 + rcon-cli/rconet 文档描述]`

**Minecraft 的做法**：**不原样回吐**。它会返回一条**文本** `Unknown request 0`（type 0，request id 相同）。`[确认，两个独立来源：rconet-proto 源码注释「Non-SRCDS servers (e.g. vanilla Minecraft echoing "Unknown request 0") emit a single non-empty frame and no trailer」+ python-rcon-mc Issue #1 「Minecraft (1.5.4 FTB) throws "Unknown Request 0"」]`

**wiki 上还写了另一种变体**：客户端可以发一个**非法 type（如 200）**，服务端会回 `Unknown request c8`（200 的十六进制）。`[确认，wiki 原文]`

**为什么这很重要**：长响应会被切成 **4096 字符**一段的多包（注意：**是 UTF-16 字符数，不是字节**；对非 ASCII 文本一个包可能到 12 KiB）。`[确认，来自 Paper 26.3 jar 的 `javap` 逆向报告：`sendCmdResponse` cuts the reply every 4096 UTF-16 characters]`

**判定逻辑**（我们的实现应该这么写）：

```
发送命令包(id=A)
循环: 读包
  若 id == A 且 type == 0 → 累积 payload；若 payload 长度 < 4096 字符 → 很可能结束了，但不可靠
  收到第一个 id==A 的包后，发哨兵包(id=B, type=0, payload="")
  循环: 读包
    若 id == B → 结束（无论 payload 是空还是 "Unknown request 0"）
    若 id == A → 继续累积
  超时兜底：若 N 秒内没等到 B 的响应 → 认定该服务端不回哨兵，之后同连接上改用"首包即止"
```

**注意**：`rcon-cli` 现在的实现是**只读第一个 `id==A` 的包就 break**，然后才发哨兵，之后进入"累积直到收到 B"的循环。这个顺序是刻意的（见 D1 的注释）。`[确认]`

#### 3.2.4 差异 D3：**鉴权无前置空包**（影响较小，取决于宿主怎么写）

**Source（SRCDS）**：鉴权时**先发一个空的 `RESPONSE_VALUE`(type 0)**，再发 `AUTH_RESPONSE`(type 2)。所以 Source 客户端要"跳过非 AUTH_RESPONSE 的包"。
`[确认，rcon-cli 的 `authenticate()` 原文注释：「Source servers send an empty response packet ahead of the actual authentication response」+ 代码 `if p.kind != typeAuthResponse { continue }`]`

**Minecraft**：**直接回 `AUTH_RESPONSE`(type 2, 同 id)**；失败则 id = `-1`。**没有前置空包。** `[确认，minecraft.wiki "3: Login" 段落：「If the server returns a packet with the same request ID, auth was successful (note: packet type is 2, not 3)」—— 只提一个包]`

**影响判定**：
- 若宿主实现是「读到 `type==2` 且 `id==A` 即成功；读到 `id==-1` 即失败；**其他包跳过**」→ ✅ **天然兼容**，不用改。
- 若宿主实现是「读第一个包，判断是否 `type==2`」→ ❌ 也会通过（因为 MC 没前置包）。
- 若宿主实现是「必须先读到一个空包，再读 AUTH_RESPONSE」→ ❌ 会超时，必须改。
- 若宿主实现是「发命令前不检查登录状态」→ MC 会回 `-1`，宿主应把它当"未鉴权"而不是"命令失败"。

#### 3.2.5 D4：**字符集**（易忽略）

Minecraft **主协议**用 UTF-8，但 **RCON 的 payload 是 ASCII 语义**。wiki 明确说：

> "Some servers reply with color codes prefixed by a section sign … The section sign is sent by those servers as byte 0xA7 or 167. This is not part of the US-ASCII charset and will cause errors for clients that strictly use the US-ASCII charset. **Using the ISO-LATIN-1/ISO-8859_1 charset instead of the US-ASCII charset yields much better results**" `[确认]`

**但要注意**：MCP/MCSManager 用 `utf8`（`rcon-srcds` 的 `encoding: "utf8"`）`[确认，读了 MCSManager 源码]`。
**MOTD / 中文玩家名 / 中文 say 消息**必须用 UTF-8 才能正确往返。`[推测：wiki 的建议针对"颜色码兼容"，但现代版本（1.13+）的 RCON 实际是 UTF-8；未找到官方明确声明，标注推测]`

**建议实现**：**发送用 UTF-8，接收用 UTF-8，并对 `0xA7` 做"剥掉或转成 §"的容错**。若遇到解码异常，回退 ISO-8859-1。

#### 3.2.6 兼容性结论表

| 检查项 | Minecraft 实际 | 宿主现状（按 Source 实现） | 是否兼容 | 需改 |
|---|---|---|---|---|
| 包结构（size/id/type/body/2×null） | 标准 | 标准 | ✅ | 否 |
| 整数端序 | LE | LE | ✅ | 否 |
| type 3 = AUTH | ✅ | ✅ | ✅ | 否 |
| type 2 = EXECCOMMAND / AUTH_RESPONSE | ✅ 双身份 | ✅ | ✅ | 否 |
| type 0 = RESPONSE_VALUE | ✅ | ✅ | ✅ | 否 |
| 鉴权失败 id = -1 | ✅ | ✅ | ✅ | 否 |
| **单包单次 write** | **必需** | 未知（可能用缓冲流） | ⚠️ | **大概率要改** |
| **哨兵响应形态** | **`Unknown request 0` 文本，非空包回显** | 按 Source 期待"空包回显" | ❌ | **必改** |
| **鉴权前置空包** | **无** | 按 Source 期待"有" | ⚠️ | 视实现 |
| **多包响应 (4096 UTF-16 字符)** | ✅ 会分片 | 取决于是否实现拼接 | ⚠️ | 要确认 |
| 字符集 | UTF-8（含 § 的 0xA7 兼容问题） | 未知 | ⚠️ | 建议显式 UTF-8 |

**最后一条重要提醒**：服务器**不会**告诉我们"命令不存在"。wiki 原文：

> "Incoming payload is the output of the command, though many commands return nothing, **and there's no way of detecting unknown commands**." `[确认]`

所以**命令执行"成功"的判定不能靠返回值**。`say`、`whitelist add`、`op` 都可能返回**空字符串**。`[确认，mcctl 文档 "Empty Response" 段落]`

### 3.3 Query 协议（GameSpy4 / UT3 风格）

**这是"只读"通道，但拿到的信息比 RCON `list` 丰富得多，且不消耗命令执行队列。**

#### 3.3.1 开启

```properties
enable-query=true
query.port=25565     # 不设则默认等于 server-port；UDP
```

> ⚠️ **Query 是 UDP**。平台 `minecraft.yml` 的 `defaultPorts.query: 25566` 是个约定俗成的"分开"做法，但**不是默认值**（默认 = `server-port`）。`[确认，wiki："The default port is the one established in server-port"]`

#### 3.3.2 握手（必须先拿 token）

| 方向 | 字段 | 值 |
|---|---|---|
| C→S | Magic | `0xFEFD`（**2 字节**，不是 4） |
| C→S | Type | `0x09`（handshake） |
| C→S | Session ID | int32 **大端** |
| C→S | Payload | 空 |
| S→C | Type | `0x09` |
| S→C | Session ID | int32 大端（原样回） |
| S→C | Challenge token | **null 结尾的 ASCII 数字串**，如 `"9513307\0"` |

**token 的使用**：把字符串解析成 int，再**按大端 int32** 打包回送。

**token 的两个致命特性**（wiki 引用 Dinnerbone 原帖）：
1. **绑定到"你的 IP:端口"**（不是 session id）
2. **最长 30 秒就过期** —— 而且是"**所有 token 每 30 秒统一作废**"，所以你可能拿到就过期了
3. 给了错误 token → 服务端**直接不回包**（不是回错误）→ 客户端必须靠**超时**判断

`[确认，wiki 全段引用]`

#### 3.3.3 basic stat（`Type=0x00` + 4 字节 token）

响应（全部**大端**，除 `hostport`）：

| 顺序 | 字段 | 类型 |
|---|---|---|
| 1 | MOTD | null 结尾字符串 |
| 2 | gametype | 固定 `"SMP"` |
| 3 | map | 世界名，如 `"world"` |
| 4 | numplayers | 玩家数（**字符串**） |
| 5 | maxplayers | 上限（**字符串**） |
| 6 | hostport | **小端** int16（← 唯一的 LE 字段！） |
| 7 | hostip | null 结尾字符串 |

`[确认，wiki 有完整 hex dump 佐证]`

#### 3.3.4 full stat（`Type=0x00` + token + **4 字节 0x00 填充**，凑满 8 字节）

响应结构最坑的地方：

```
[1 字节 Type=0x00][4 字节 session][11 字节常量 73 70 6C 69 74 6E 75 6D 00 80 00]
[KV 区: key\0value\0key\0value\0 ... \0]      ← 读到"空 key"即结束
[10 字节常量 01 70 6C 61 79 65 72 5F 00 00]     ← 即 0x01 + "player_\0\0"
[玩家名区: name\0name\0 ... \0]                 ← 读到空名即结束
```

**wiki 给的简化解析法**：跳过前 11 字节，然后按 `\x00\x01player_\x00\x00` 分割，前半是 KV，后半是玩家。`[确认]`

**KV 区包含的 key**（wiki 表格）：
`hostname`（MOTD）/ `gametype`（`SMP`）/ `game_id`（`MINECRAFT`）/ `version`（服务器版本串）/ **`plugins`**（插件列表）/ `map` / `numplayers` / `maxplayers` / `hostport` / `hostip`

**`plugins` 字段是金矿**：格式 `[SERVER_MOD_NAME[: PLUGIN_NAME(; PLUGIN_NAME...)]]`，例如 `"Paper on Bukkit 1.21.4-R0.1-SNAPSHOT: WorldEdit 7.3; EssentialsX 2.21"`。**Vanilla 服务端此字段为空串（但仍 null 结尾）**。这是**不装任何插件就能列出服务端类型和已装插件**的唯一手段。`[确认，wiki K,V section 表格]`

> 注意：`full` 响应**有 5 秒缓存**（wiki："This method is cached every 5 seconds"）。做"实时在线人数"时要接受 5s 粒度。`[确认]`

#### 3.3.5 为什么还要 Server List Ping

Query 需要 `enable-query=true`（默认 **关**）。而 **Server List Ping 默认就是开的**（`enable-status=true`）—— 它就在游戏端口上，发一个标准的握手包就能拿到 `players.online` / `players.max` / `version` / `favicon`。

**建议**：仪表盘的"在线人数"优先用 **SLP**（零配置），Query 作为"要玩家名单/插件列表"时的增强通道。`[推测：SLP 协议本身未在本次逐字核验，但 server.properties 的 enable-status 默认 true 已确认]`

### 3.4 HTTP / WebSocket 通道

#### (1) itzg 镜像自带的 WebSocket 控制台（**非常有价值**）

这是本次调研的意外收获 —— **itzg/minecraft-server 镜像内建了一个 WebSocket 控制台**，不需要装任何 MC 插件：

- 开启：`WEBSOCKET_CONSOLE=true`
- 端点：**`/console`** —— 已**读源码定案**：`mc-server-runner` 的 `websocket_shell_service.go` 第 1 行常量 `const WEBSOCKET_ENDPOINT = "/console"` `[确认，读了源码]`
  - ⚠️ 注意：itzg 镜像文档的 **JavaScript 示例写的是 `/websocket`，这是文档的笔误**（`docs/sending-commands/websocket.md` 第 12 行）。**以 `/console` 为准**。
- 鉴权：**通过 `Sec-WebSocket-Protocol` 头**传两个值：`["mc-server-runner-ws-v1", "<password>"]`
- 密码来源：`WEBSOCKET_PASSWORD`，未设则**复用 `RCON_PASSWORD`**
- 可关鉴权：`WEBSOCKET_DISABLE_AUTHENTICATION`
- 默认监听：`0.0.0.0:80`
- **连上后会先推送最近 50 行日志**（`WEBSOCKET_LOG_BUFFER_SIZE`）

消息 schema（文档原文 TS 定义）：
```ts
// C→S
{ type: "stdin", data: string }
// S→C
{ type: "stdout", data: string }
{ type: "stderr", data: string }
{ type: "logHistory", lines: string[] }
{ type: "authFailure", reason: string }
```
`[确认，读了 docs/sending-commands/websocket.md]`

**评价**：这是一个**"日志流 + 命令注入"二合一**的通道，且 `logHistory` 天然满足"打开控制台先看最近日志"的需求。**但它默认关闭、要映射额外端口（80）、且等价于给服务器最高权限**（文档明确警示 "grants full administrative access"）。

#### (2) 其他游戏内 HTTP 桥

任务里提到的 `WebConsole`、`Cloudburst`、`SocketAPI`、`PlayerServers`、`MCApi` 等 —— **本次未逐一核实这些项目的现状（有些可能已停更）。** 标注 `[未查到可靠来源]`。

**但有一个确定的事实**：**Paper 社区有成熟做法是"装一个 RCON 之外的 HTTP 插件"**，典型是：
- **Dynmap / BlueMap / squaremap**：它们**自带 HTTP 服务**（BlueMap 8100，确认），可以当"只读信息源"（地图 + 有时带玩家列表接口）`[BlueMap 确认，其余推测]`
- **PlaceholderAPI + 一个 Web 插件**：需要两个插件配合，不推荐

**结论**：**不要依赖游戏内 HTTP 桥作为主通道**。它们都需要装插件、版本敏感、生态分散。RCON 已经足够。

#### (3) 26.x 新增的官方 Management Protocol

`server.properties` 出现了这一组新键（26.4.1 的默认文件里都有）：

```properties
management-server-enabled=false
management-server-host=localhost
management-server-port=0
management-server-secret=[Random text]
management-server-tls-enabled=true
management-server-tls-keystore=
management-server-tls-keystore-password=
```

wiki 有独立页面 `Minecraft Server Management Protocol`。**这可能是未来官方替代 RCON 的正路**（JSON + TLS + 官方维护）。`[确认存在，未评估具体协议——见 §9.3 未决项]`

#### (4) itzg 自带的 RCON 命令行

镜像内建 `rcon-cli`（itzg 自己的 Go 实现，就是 §3.2 引用源码的那个项目）：

```bash
docker exec mc rcon-cli list                    # 单条命令
docker exec -i mc rcon-cli                      # 交互模式（需要 -i）
docker exec mc rcon-cli --password xxx list
```
`[确认，itzg docs/sending-commands/commands.md]`

### 3.5 stdin 控制台

#### (1) 三种注入方式与各自的条件

| 方式 | 前提 | 命令 | 坑 |
|---|---|---|---|
| **`docker attach`** | 容器创建时 `tty: true` + `stdin_open: true`（`-it`） | `docker attach <name>` | 退出用 **`Ctrl-P Ctrl-Q`**（`Ctrl-C` 会**杀进程**）；多客户端 attach 会共享同一个 stdin `[确认，itzg 文档明示]` |
| **named pipe**（itzg 提供） | `CREATE_CONSOLE_IN_PIPE=true` | `docker exec --user 1000 mc mc-send-to-console op <player>` | **必须用和容器内 `$UID` 相同的用户执行**，否则报 `Exec needs to be run with user ID` `[确认，读了 scripts/shims/mc-send-to-console]` |
| **tmux send-keys** | 非容器部署，进程跑在 tmux 里 | `tmux send-keys -t mc "say hi" Enter` | 需要 tmux 存在；Windows 无 tmux |

`mc-send-to-console` 的实现极简（读了源码）：
```bash
: "${CONSOLE_IN_NAMED_PIPE:=/tmp/minecraft-console-in}"
if [ ! -p "${CONSOLE_IN_NAMED_PIPE}" ]; then error "Named pipe ... is missing"; exit 1; fi
echo "$@" >"${CONSOLE_IN_NAMED_PIPE}"
```
`[确认]`

#### (2) "容器无 TTY 时 stdin 不可用"的真实含义

- **不加 `-t` / `tty: true`**：`docker attach` 后面会出现 "the input device is not a TTY"，且 JVM 的 `System.in` 读到 EOF → **MC 服务端的控制台读取线程会退出**，之后任何 stdin 写入都没反应。
- **只加 `-i`（`stdin_open: true`）不加 `-t`**：itzg 文档说 "In order to attach and **interact** with the Minecraft server make sure to enable **TTY** and keep stdin open" —— 即**要"交互"必须两个都有** `[确认]`。
- **`docker exec` 注入 stdin**：**不行**。`docker exec -i` 给的是**新进程的 stdin**，不是主进程的。必须走 named pipe 或 `docker attach`。`[推测：基于 Docker 语义，itzg 提供了 named pipe 这个 workaround 本身也佐证了 exec 走不通]`

#### (3) Crafty Controller 的做法（它在用 stdin）

Crafty 是**直接 spawn 子进程**然后写 `process.stdin`：
```python
def send_command(self, command):
    if not self.check_running() and command.lower() != "start":
        logger.warning(f'Server not running, unable to send command "{command}"')
        return False
    ...
    self.process.stdin.write(f"{command}\n".encode("utf-8"))
    self.process.stdin.flush()
    return True
```
`[确认，读了 app/classes/shared/server.py]`

**这条路的问题是**：它要求**父进程自己持有子进程**。GPM 的架构是"宿主管实例、插件管语义"，Docker 部署下插件**拿不到容器主进程的 stdin**（除非走 `docker attach` WS）。所以 **stdin 只适合"非容器 + 同主机"** 场景。

### 3.6 基岩版（Bedrock）

| 维度 | 结论 | 证据 |
|---|---|---|
| 程序 | `bedrock_server`（Linux）/ `bedrock_server.exe`（Windows），**闭源 C++** | minecraft.wiki BDS 页 `[确认]` |
| 传输 | **UDP**（不是 TCP） | "BDS uses UDP, unlike Java Edition which uses TCP" `[确认]` |
| 默认端口 | **IPv4 19132 / IPv6 19133** | `[确认]` |
| 配置文件 | `server.properties`（**与 Java 版同名但不兼容**，"not compatible, but serve a similar purpose"） | wiki server.properties 页开头 `[确认]` |
| **RCON** | ❌ **原生没有 RCON** | 全部文档无 rcon 键；`[确认：server.properties 的 BE 键表里无任何 rcon/query 键]` |
| **Query** | ❌ 无 GameSpy Query。**但有 RakNet Unconnected Ping**（UDP 19132），返回 `;` 分隔串 | MCSManager 源码 `mc_ping_bedrock.ts` 直接发一个 33 字节的 RakNet ping，再 `data.toString().split(";")`，取 `info[0]`=MOTD、`info[3]`=version、`info[4]`=current_players、`info[5]`=max_players `[确认，读了源码]` |
| 控制方式 | **只有 stdin**（启动后是交互式控制台） | `[推测：BDS 文档说明它是控制台程序，未逐字核验]` |
| 权限文件 | `permissions.json`（`xuid` + `permission`：`visitor`/`member`/`operator`） | wiki Server 页 "Permission list" `[确认]` |
| 白名单文件 | **`allowlist.json`**（不是 `whitelist.json`），字段 `xuid` / `name` / `ignoresPlayerLimit` | `[确认]` |
| 世界目录 | `worlds/<level-name>/` | `[确认，wiki 目录树]` |
| 日志 | `Dedicated_Server.txt`（Linux） | `[确认]` |

**平台 `mcb.yml` 的错误**：端口写成 `game:25565 / query:25566 / rcon:25575`（Java 版的值）→ **必须改为 `game:19132/udp`**，并**删掉 query/rcon 端口**（不存在）。

### 3.7 代理（Velocity / BungeeCord）跨服管理要点

| 要点 | 说明 | 证据 |
|---|---|---|
| **代理不承载世界** | 代理上没有 `world/`，只有 `velocity.toml` + `plugins/` | `[确认]` |
| **配置文件是 TOML** | `velocity.toml`，含 `bind` / `motd` / `[servers]` / `try` / `[forced-hosts]` / `[advanced]` | PaperMC Velocity 配置文档 `[确认]` |
| **必须转发密钥** | `forwarding-secret-file`（默认 `forwarding.secret`）+ `player-info-forwarding-mode`。后端 Paper 的 `paper-global.yml` 里对应配 `proxies.velocity.enabled` 和 `secret`，**两边必须一致** | 文档列出这些字段 `[确认字段存在；两边配对的细节未逐字核验，推测]` |
| **`/list` 在代理上是"全网络"** | 代理的 `list` 返回代理所见的玩家（所有后端之和） | `[推测]` |
| **跨服传送** | Velocity 命令 `/server <name>`；BungeeCord `/server <name>` | `[推测，未逐字核验]` |
| **代理也有 RCON/Query** | `enable-rcon` / `enable-query` 同样在 `velocity.toml` 里 | `[推测：Velocity 支持 RCON 是共识，但本次未读到 velocity.toml 的 rcon 键原文]` |
| **插件生态完全不同** | Velocity 插件**不能**用 Bukkit API；BungeeCord 插件也不通用 | Paper 官方 comparison 文档 `[确认]` |

**跨服管理的产品化建议**：代理的"玩家列表"应该是"**按后端服分组**"的视图 —— 但**代理 API 拿不到这个**，只能通过"逐个后端服 RCON `list` + 汇总去重"来实现。`[推测]`

---

## 4. 功能落地清单

> "是否需要重启"列：❌=在线可改，✅=必须重启，⚠️=可分情况。

### 4.1 玩家管理

| 功能 | 通道 | 具体命令 / 文件 | 备注 | 需重启 |
|---|---|---|---|---|
| **在线玩家列表** | RCON | `list` | ⚠️ **输出格式 3 代**（见 §0.2 判断五）。**玩家名可能含颜色码/多段名**。更稳的是 `list uuids`（26.x 支持，返回 `name (uuid)`）`[确认，wiki /list：`/list [uuids]`]` | ❌ |
| 同上（增强） | Query `full` | UDP `full stat` | 返回结构化玩家名数组，**更好解析**；但 5s 缓存 + 需 `enable-query` | ❌ |
| 同上（兜底） | 日志 | `logs/latest.log` 匹配 `joined the game` / `left the game` | 事件流式，适合"玩家进出的实时通知" | ❌ |
| **踢人** | RCON | `kick <player> [reason]` | 玩家名含空格要用引号/选择器；返回空 | ❌ |
| **封禁** | RCON | `ban <player> [reason]` | 写入 `banned-players.json` | ❌ |
| **临时封禁** | RCON | `ban <player> [reason]`（1.20+ 支持时长） | ⚠️ 时长语法版本敏感，`[推测]` | ❌ |
| **解封** | RCON | `pardon <player>` / `pardon-ip <ip>` | | ❌ |
| **IP 封禁** | RCON | `ban-ip <ip\|player> [reason]` | 写 `banned-ips.json` | ❌ |
| **查看封禁列表** | RCON | `banlist` / `banlist ips` | 文本 | ❌ |
| **给 OP** | RCON | `op <player> [level] [bypassesPlayerLimit]` | **会解析 UUID**，写 `ops.json` | ❌ |
| **撤 OP** | RCON | `deop <player>` | | ❌ |
| **白名单开/关** | RCON | `whitelist on` / `whitelist off` | 改 `white-list` 属性（仅内存，**重启后看 server.properties**） | ⚠️ |
| **白名单增删** | RCON | `whitelist add <name>` / `whitelist remove <name>` | 写 `whitelist.json` | ❌ |
| **白名单查看** | RCON | `whitelist list` | | ❌ |
| **白名单重载** | RCON | `whitelist reload` | **手工改文件后必须执行** | ❌ |
| 查权限 | RCON | `permission list`（26.x BE）/ 原版无 | JE 无 `permission` 命令 | — |

**"命令 vs 文件"双写的取舍（重要）**：

| 做法 | 优点 | 缺点 | 结论 |
|---|---|---|---|
| **纯命令**（`whitelist add` 等） | 服务端内存与文件**自动一致**；UUID 由服务端解析，**天然正确** | 需要 RCON 在线；离线服无法操作 | ✅ **在线时首选** |
| **纯文件**（直接写 `whitelist.json`） | 离线也能改 | 必须自己算 UUID；**改完必须 `/whitelist reload`**；并发写可能被服务端覆盖 | ⚠️ 仅离线时用 |
| **双写** | — | 必然不一致 | ❌ 禁止 |

**统一规则建议**：
1. **服务运行中**：**只走 RCON 命令**，命令执行完后再读文件**确认**（不写）。
2. **服务已停止**：**只写文件**，并在下次启动前提示用户"已修改离线文件"。
3. **永远不要**"先写文件再发命令"。

### 4.2 玩家数据查询

| 功能 | 来源 | 说明 |
|---|---|---|
| 名字 → UUID（在线模式） | `usercache.json` | 本地缓存，仅含曾上线者 |
| 名字 → UUID（在线模式，权威） | **Mojang API** `https://api.mojang.com/users/profiles/minecraft/<name>` | 本次未实测，`[推测]` |
| 名字 → UUID（离线模式） | **本地计算** `OfflinePlayer:<name>` 的 MD5 | 见下 |
| UUID → 名字 | `usercache.json` 反查 / Mojang `sessionserver` | `[推测]` |
| 玩家存档 | `world/playerdata/<uuid>.dat`（26.1 前）→ `world/players/data/<uuid>.dat`（26.1+） | **NBT 二进制**，需 NBT 解析器 `[确认，level format 文档]` |
| 玩家统计 | `world/stats/<uuid>.json` → `world/players/stats/`（26.1+） | JSON，可直读 |
| 玩家成就 | `world/advancements/<uuid>.json` → `world/players/advancements/` | JSON |
| 玩家头像 | `https://crafatar.com/avatars/<uuid>` / `https://mc-heads.net/avatar/<uuid>` | 第三方服务，`[推测]` |

**离线模式 UUID 规则**（`OfflinePlayer:<name>`）：
```
uuid = UUID.nameUUIDFromBytes(("OfflinePlayer:" + name).getBytes(StandardCharsets.UTF_8))
```
即 MD5（类型 3 UUID）。**Java 里直接有 API**：`UUID.nameUUIDFromBytes(...)`，**不用自己实现**。`[确认，wiki 提"converted from their usernames"；JDK 的 nameUUIDFromBytes 是 MD5 版本 3，与 MC 规则一致]`

**判断是否需要算离线 UUID**：读 `server.properties` 的 `online-mode`。`false` → 白名单/OP 里要写离线 UUID。

### 4.3 服务器配置编辑

| 配置 | 通道 | 文件 | 类型 | 需重启 |
|---|---|---|---|---|
| 基础参数 | 文件 | `server.properties` | `.properties`（**全字符串**） | ✅ |
| Spigot 参数 | 文件 | `spigot.yml` | YAML | ✅ |
| Paper 全局 | 文件 | `config/paper-global.yml` | YAML（含 `_version`，**必须保留**） | ✅ |
| Paper 世界默认 | 文件 | `config/paper-world-defaults.yml` | YAML（含 `_version`） | ✅ |
| 单世界 | 文件 | `world/dimensions/<ns>/<key>/paper-world.yml` | YAML | ✅ |
| Purpur | 文件 | `purpur.yml` | YAML | ✅ |
| **运行时参数** | **RCON** | — | — | ❌ |

**⚠️ 三个必须知道的坑**：

**坑 1：`server.properties` 会被服务端重写**（wiki 原文，这是最容易造成"用户改了但没保存住"的）：

> "The `server.properties` file is regenerated by the server software on startup: 1. If the file already exists, existing values are copied from it. **Comments are ignored**. 2. Any missing keys or keys with invalid values are set to the defaults. 3. The file is rewritten with UTF-8 encoding … **Some characters such as `:` are escaped in values with `\`**." `[确认]`

含义：
- 我们编辑时**不要试图保留注释**（反正会被丢弃）。
- **写值时要按 Java `Properties` 规则转义**，尤其是 `:`、`=`、`\`、`#`、`!`，以及**开头空格**。例如 `level-type=minecraft\:normal`（默认文件里就是这么写的）`[确认，默认内容里是 `level-type\=minecraft\\:normal`]`。
- **未识别的键会被保留**（因为"existing values are copied"），所以可以安全地放自定义键。但**程序不认的键无效**。
- 服务端**每次启动都会更新时间戳注释** → 如果我们的"文件变更检测"基于 mtime，会**每次启动都误报"配置被外部修改"**。

**坑 2：`Properties.store(Writer)` 的行为**
`Properties.store` 会写 `#Minecraft server properties` 头 + 时间戳 + 按**任意顺序**输出（实际是 `Hashtable` 的迭代顺序）。所以我们**不能用"diff 行序"来判断改动**，必须**解析成 map 比较**。

**坑 3：区服文件不要在线改**
所有 `*.yml` / `*.properties` **只在启动时读一次**。在线改文件对运行中的服务端**无效**，且可能被下次启动覆盖。

**哪些能在线改？（走命令）**

| 项 | 命令 | 说明 |
|---|---|---|
| 难度 | `difficulty <peaceful\|easy\|normal\|hard>` | 立即生效，**但不写回 server.properties** |
| 游戏模式 | `defaultgamemode <mode>` | 改默认（新玩家），不写文件 |
| 时间 | `time set <day\|noon\|night\|midnight\|<ticks>>` | |
| 天气 | `weather <clear\|rain\|thunder> [duration]` | |
| 白名单开关 | `whitelist on/off` | 只改内存 |
| 最大玩家数 | **无命令**，只能改文件 + 重启 | ⚠️ |
| 视距 | **无命令** | ⚠️ |
| MOTD | **无命令** | ⚠️ |
| `online-mode` | **无命令** | ⚠️ 高危项，必须重启 |
| 游戏规则 | `gamerule <rule> <value>` | 立即生效并持久化到 `game_rules.dat` |
| 世界边界 | `worldborder set <diameter>` | |

`[以上命令的存在性，基于 minecraft.wiki Commands 体系；`/list [uuids]` 已确认，其余未逐条核验，标注推测；但"file-only 项需重启"是确定的]`

### 4.4 插件管理（Bukkit 系）

| 功能 | 通道 | 具体做法 | 备注 | 需重启 |
|---|---|---|---|---|
| 列出插件 | **文件** | 扫 `plugins/*.jar` | | ❌ |
| 插件元数据 | **文件** | 读 jar 内 `plugin.yml`（Bukkit）/ `paper-plugin.yml`（Paper 新式） | 含 `name` / `version` / `main` / `api-version` / `depend` / `softdepend` | ❌ |
| **已加载插件 + 版本** | RCON | `plugins` | 输出 `Plugins (3): EssentialsX, LuckPerms, WorldEdit` | ❌ |
| 安装插件 | **文件** | 拷 `x.jar` 到 `plugins/` | | ✅ |
| 删除插件 | **文件** | 删 jar | **必须先停服**，否则 jar 被 JVM 锁住（Windows 会失败） | ✅ |
| 启用/停用（软） | **文件** | 重命名为 `x.jar.disabled` | **Bukkit 不认 `.disabled`**（那是 Spigot/Paper 的特定行为？）→ `[推测]`，见 §9.3 | ✅ |
| 禁用插件（在线） | RCON | `plugins` 无禁用命令；Paper 有 `permission` 等 | **原版/Bukkit 无运行时卸载命令** | — |
| 插件配置 | **文件** | `plugins/<Name>/config.yml`（惯例，非强制） | 各插件自定 | ✅ |
| 插件数据 | **文件** | `plugins/<Name>/*.db` / `*.yml` | | ✅ |
| 更新插件 | 文件 + **Modrinth/Spigot API** | 见 §6 | | ✅ |

**"重命名 `.jar` 来禁用"是不存在官方保证的** —— Bukkit 只加载 `plugins/` 下 `*.jar`，所以 `x.jar.disabled` **确实**因为不匹配 `*.jar` 后缀而不被加载。这是**副作用而非官方特性**。标注 `[推测：行为由后缀匹配决定，逻辑上成立，但没找到官方文档背书]`。

### 4.5 mod 管理（Fabric / Forge / NeoForge）

| 功能 | 通道 | 做法 | 元数据文件 |
|---|---|---|---|
| 列出 mod | 文件 | 扫 `mods/*.jar` | — |
| **读 mod 元数据** | 读 jar 内 | **Fabric/Quilt**：`fabric.mod.json`（`id`/`version`/`name`/`depends.minecraft`/`depends.fabricloader`/`environment`）<br>**Forge**：`META-INF/mods.toml`<br>**NeoForge**：`META-INF/neoforge.mods.toml` | Fabric 的 `fabric.mod.json` 已读源码样例 `[确认]`；Forge/NeoForge 的 toml 路径 `[推测，基于生态惯例]` |
| 安装 mod | 文件 | 拷 jar 到 `mods/` | ✅ 需重启 |
| 删除 mod | 文件 | 删 jar | ✅ |
| 更新 mod | Modrinth/CurseForge API | §6.1 / §6.3 | |

**Fabric `fabric.mod.json` 的真实样例**（读了 FabricMC/fabric-example-mod 的 1.21 分支）：
```json
{
  "schemaVersion": 1,
  "id": "modid",
  "version": "${version}",
  "name": "Example Mod",
  "environment": "*",
  "entrypoints": { "main": ["com.example.ExampleMod"] },
  "depends": {
    "fabricloader": ">=0.20.1",
    "minecraft": "~1.21",
    "java": ">=21",
    "fabric-api": "*"
  }
}
```
`[确认]` —— 注意 `depends.minecraft` 用**语义化范围**（`~1.21`），`[推测]`：26.x 起可能改成 `~26.1` 之类。

**加载器版本 API（实测可用的）**：

| 加载器 | 端点 | 实测结果 |
|---|---|---|
| **Fabric loader** | `https://meta.fabricmc.net/v2/versions/loader` | **200**，最新稳定 `net.fabricmc:fabric-loader:0.20.1` `[实测]` |
| **Fabric game version** | `https://meta.fabricmc.net/v2/versions/game` | **200**，首项 `{"version":"26.4.1","stable":true}` `[实测]` |
| **Forge promos** | `https://files.minecraftforge.net/net/minecraftforge/forge/promotions_slim.json` | **200**，`{"promos":{"1.1-latest":"...",...}}` `[实测]` |
| **Quilt loader** | `https://meta.quiltmc.org/v3/versions/loader` | **200**，最新 `org.quiltmc:quilt-loader:0.31.0-beta.9` `[实测]` |
| **NeoForge** | `https://maven.neoforged.net/api/maven/versions/releases/net/neoforged/neoforge` | ❌ **本机超时**（网络原因，非端点不存在）`[未验证]` |

### 4.6 世界管理

| 功能 | 通道 | 命令 / 文件 | 需重启 |
|---|---|---|---|
| 看当前难度 | RCON | `difficulty` | ❌ |
| 改难度 | RCON | `difficulty <level>` | ❌ |
| 看/改时间 | RCON | `time query daytime` / `time set day` | ❌ |
| 看/改天气 | RCON | `weather clear` | ❌ |
| 游戏规则 | RCON | `gamerule keepInventory true` | ❌ |
| 世界边界 | RCON | `worldborder set 1000` | ❌ |
| 种子 | **文件** | `server.properties` 的 `level-seed` | ✅ ⚠️ **只在"世界首次生成"时生效**，已有世界改它**无效** |
| 世界名 | **文件** | `level-name` | ✅ |
| 世界类型 | **文件** | `level-type`（`minecraft:normal`/`flat`/`large_biomes`/`amplified`…） | ✅ 仅首次生成生效 |
| 生成器参数 | **文件** | `generator-settings`（JSON，平坦世界用） | ✅ |
| **保存世界** | RCON | `save-all`（可加 `flush`） | ❌ |
| **暂停自动保存** | RCON | `save-off` | ❌ ← **备份前必用** |
| 恢复自动保存 | RCON | `save-on` | ❌ |
| 强制保存并 flush | RCON | `save-all flush` | ❌ |
| 世界备份 | 文件 | 见下 | — |
| 切换世界 | 文件 | 改 `level-name` | ✅ |

**世界备份的正确姿势（一致性）**：

```
1. RCON: save-off          # 停止自动保存，防止备份过程中 chunk 被改写
2. RCON: save-all flush    # 强制落盘（前面已 queued 的全部写出）
3. 等待 ~1-2s（让异步写盘完成）
4. 【打包】world*/ , plugins/ , config/ , *.json , *.properties
5. RCON: save-on           # ← 必须在 finally 里，异常也要恢复！
```
`[推测但高置信：save-off/save-all/save-on 是标准做法，命令存在性确定；"等待 1-2s"是经验值]`

**关键**：第 5 步**即使备份失败也必须执行**，否则服务器从此不再自动保存 → **玩家进度全丢**。这是"备份功能把服搞坏"的经典事故。必须用 try/finally。

**注意 `session.lock`**：`world/session.lock` 应**排除**在备份外（见 §2.2）。

**存档与玩家数据是分离的**：玩家 `.dat` 在 `world/playerdata/`（26.1 前），**不在 `plugins/`**。备份 `world/` 就覆盖了玩家数据。但**经济/权限在 `plugins/`**，所以**必须同时备份 `plugins/`**。

### 4.7 日志与崩溃报告

| 项 | 位置 | 格式 |
|---|---|---|
| 当前日志 | `logs/latest.log` | `[HH:mm:ss] [Thread/LEVEL]: message` |
| 滚动日志 | `logs/<yyyy-MM-dd>-<run-id>.log.gz` | 同上，gzip |
| 崩溃报告 | `crash-reports/crash-<yyyy-MM-dd>_<HH.mm.ss>-server.txt` | 见下 |
| JVM 崩溃 | 工作目录 `hs_err_pid<PID>.log` | **不在 crash-reports 里！**`[确认，wiki：JVM 崩溃 "do not generate a crash report in the crash-reports file directly, but rather directly in the .minecraft folder, with the filename hs_err_pid<PID>.log"]` |
| Docker | `docker logs <container>` | 与 `latest.log` 同格式（可用 `LOG_CONSOLE_FORMAT` 改） |

**日志行格式**（itzg 默认 pattern，docs/variables.md）：

```
LOG_FILE_FORMAT   = [%d{HH:mm:ss}] [%t/%level]: %msg%n     # 写 logs/latest.log
LOG_CONSOLE_FORMAT= [%d{HH:mm:ss}] [%t/%level]: %msg%n     # docker logs
LOG_TERMINAL_FORMAT=[%d{HH:mm:ss} %level]: %msg%n          # 交互终端（attach）
```
`[确认]`

**样例**：
```
[12:34:56] [Server thread/INFO]: Starting minecraft server version 26.4.1
[12:34:58] [Server thread/INFO]: Done (2.145s)! For help, type "help"
[12:35:10] [Server thread/INFO]: Steve joined the game
[12:35:20] [Server thread/INFO]: <Steve> hello
[12:36:00] [Server thread/WARN]: Can't keep up! Is the server overloaded?
[12:37:00] [RCON Listener #1/INFO]: Thread RCON Client started
```
`[格式确认；具体行内容为示意]`

**可解析的关键事件**：

| 事件 | 日志模式（正则思路） |
|---|---|
| 玩家加入 | `<player> joined the game` |
| 玩家离开 | `<player> left the game` |
| 聊天 | `<player> <message>` |
| 死亡 | `<player> was slain by ...` 等（多种句式，难穷举） |
| 启动完成 | `Done (X.XXXs)! For help, type "help"` |
| 无法跟上 | `Can't keep up!` |
| 命令执行 | `[RCON]` / `<player> issued server command: /xxx` |

**`crash-reports/*.txt` 的结构**（标准分段）：
```
---- Minecraft Crash Report ----
// <随机的 witty comment，不可用于解析！>

Time: 2026-12-24 12:34:56
Description: <崩溃摘要，如 "Ticking entity" / "Exception in server tick loop">

java.lang.NullPointerException: Cannot invoke ...
	at net.minecraft.server.MinecraftServer.tick(...)
	...
-- System Details --
Details:
	Minecraft Version: 26.4.1
	Server Running: true
	Operating System: Linux (amd64) version 6.1.0
	Java Version: 25, Microsoft
	...
	Memory: 1234567890 bytes (1177 MB) / 2147483648 bytes (2048 MB) up to ...
	...
-- <实体/区块信息，视崩溃类型>
```
`[structure 推测，基于 wiki "Crash" 页对 witty comment 的说明（"Witty comments are phrases shown at the top of crash reports"）：第一行 `---- Minecraft Crash Report ----` 和 `//` witty comment 是确认的；其余字段名为推测]`

**解析要点**：
- **不要解析第一行 witty comment**（随机）。
- 用 `Time:` / `Description:` / `Minecraft Version:` 这几个**稳定标签**做提取。
- `crash-reports/` 里**可能有多份**，按文件名时间倒序取最新。

### 4.8 备份

见 §4.6 的 save-off 流程 + §2.2 的排除清单。

**补充**：
- **离线备份（停服后）**：直接打包，无需 save-off。
- **一致性风险最高的目录**：`world*/region/*.mca`（正在写 chunk）→ 必须 save-off。
- **`plugins/` 下的 SQLite 库**（LuckPerms、EssentialsX 等）：`save-off` **不影响**插件自己的写入。要保插件库一致性，最稳是**停服备份**；在线备份时插件库可能不一致。`[推测，但这是所有面板的已知难题]`
- **备份体积**：`world/` 通常几百 MB ~ 几十 GB；`plugins/` 几十 MB。

**Crafty 的做法（可参考的交互设计）**：备份配置有 `before` / `after` 两个"要执行的命令"字段，默认空；`shutdown` 布尔决定"备份前是否停服"。若 `shutdown=true`，备份完会**自动重启**。`[确认，读了 backup_server()]`

### 4.9 定时重启 / 重启前广播

| 步骤 | 通道 | 命令 |
|---|---|---|
| 5 分钟前 | RCON | `say §c[服务器] §f服务器将在 §e5 分钟 §f后重启` |
| 1 分钟前 | RCON | `say 服务器将在 1 分钟后重启` |
| 30 / 10 / 5 秒 | RCON | 同上 |
| 重启 | RCON | `save-all flush` → `stop` |
| 启动 | 宿主实例 API | 见 §9.4 问题 4 |

**`say` 的颜色码**：`§` + 数字/字母（`§c`=红，`§e`=黄，`§f`=白，`§l`=粗体，`§r`=重置）。RCON 里**可以直接写 `§`**（UTF-8 两字节 `0xC2 0xA7`）。

> ⚠️ **风险**：若我们的 RCON 用 ISO-8859-1 编码，`§` 会变成单字节 `0xA7`，MC 能识别（wiki 说 Bukkit 就这么发），**但中文会乱码**。所以**统一 UTF-8** 更安全。`[见 §3.2.5]`

**`stop` 的响应**：`stop` 执行后**服务端进程退出**，RCON 连接会被**断开**，我们可能读不到响应。客户端必须把"连接被关闭"当作 `stop` 的**正常结果**，而不是错误。`[确认，rcon-cli 源码注释："An error that occurs after the response has started, such as the connection getting closed by a server that was told to stop, is returned along with what was received"]`

**更优雅的做法**：不在"重启"时发 `stop`，而是用宿主的实例停止 API（有 graceful shutdown）。itzg 的 `STOP_SERVER_ANNOUNCE_DELAY` 就是这个思路：设了它，容器停止时会**先广播再等 N 秒**才停。`[确认，读 docs/variables.md]`

### 4.10 地图集成

| 插件 | 集成点 | 做法 |
|---|---|---|
| **BlueMap** | 自带 HTTP（默认 **8100**），`plugins/BlueMap/config/webserver.conf` | ① iframe 嵌入 `http://<host>:8100`；② 读 `webroot` 目录里的 `bluemap/web/maps/<id>/settings.json` 拿地图元数据；③ 插件有 RCON 命令 `bluemap`（`render`/`stop`/`reload`）`[端口/配置确认，命令行推测]` |
| **Dynmap** | 自带 HTTP（历史默认 8123） | iframe / `dynmap` 命令（`dynmap render`/`dynmap reload`）`[推测]` |
| **squaremap** | 自带 HTTP（默认 8080） | iframe / `squaremap` 命令 `[推测]` |

**部署要点**：地图插件的 HTTP 端口**必须映射出来**，且**默认绑定 `0.0.0.0`**（BlueMap 的 `webserver.conf` 里没看到显式 bind，默认应监听所有网卡）→ 安全上建议走宿主反向代理。`[推测]`

**BlueMap 的 EULA 开关**：`core.conf` 的 `accept-download` 必须设 `true`，否则**地图渲染出来是纯色**（见 §1.5）。这是部署向导里应该有的一个勾选框。

---

## 5. 数据与鉴权

### 5.1 鉴权汇总

| 通道 | 鉴权方式 | 密钥来源 | 备注 |
|---|---|---|---|
| **RCON** | 明文密码（`rcon.password`） | `server.properties` 或 itzg 的 `RCON_PASSWORD` | **明文传输，禁止暴露公网** `[确认，wiki 警告]` |
| **Query** | **无鉴权** | — | 任何能发 UDP 的人都能查 |
| **Server List Ping** | **无鉴权** | — | 同上 |
| **itzg WebSocket** | `Sec-WebSocket-Protocol: ["mc-server-runner-ws-v1", "<pwd>"]` | `WEBSOCKET_PASSWORD` ≠> `RCON_PASSWORD` | 可选关闭鉴权 `[确认]` |
| **Mojang API** | 无（限流） | — | `[推测]` |
| **Modrinth API** | 匿名可用；写操作需 PAT（`Authorization: Bearer`） | — | **UA 必填**（见 §6.1） |
| **CurseForge API** | **必需 `x-api-key` 头** | CurseForge for Studios 控制台申请 | 无 key 直接 **403**（实测） |
| **PaperMC fill API** | 无 | — | 实测 200 |

### 5.2 RCON 密码的生成与管理（实操关键）

- **Vanilla**：`rcon.password=` 为空 → 启动时**可能报错或直接用空密码**。**必须设非空**。
- **itzg 镜像**：`RCON_PASSWORD` **默认每次启动随机生成** → **不显式设置，我们就永远连不上**（每次重启密码都变）。`[确认，docs："The default password is randomly generated on each startup"]`
- **推荐**：部署时由平台生成强密码写入 `RCON_PASSWORD`，并存进实例配置。itzg 支持 `RCON_PASSWORD_FILE`（Docker secrets）`[确认]`。
- **端点的坑**：宿主 ADR-0016 规定 RCON 端口只认 `configInfo.rconPort`（**缺省 27015**）。**Minecraft 的默认是 25575**，所以**必须在实例配置里显式写 `rconPort=25575`**，否则会连到 27015 失败。这是一个**跨游戏约定的冲突**，值得在插件初始化时做一次"自动补默认值"。

### 5.3 插件自管数据（ExtensionClient）建议表

| Resource | kind | name 规范 | 用途 |
|---|---|---|---|
| `MinecraftPlayerResource` | `MinecraftPlayerResource` | `{instanceId}-{uuid}` | 玩家档案（UUID/名字/首次/最后上线/累计时长） |
| `MinecraftBanRecord` | `MinecraftBanRecord` | `{instanceId}-{uuid}` | 封禁历史（含原因/操作人/到期） |
| `MinecraftWhitelistEntry` | `MinecraftWhitelistEntry` | `{instanceId}-{uuid}` | 白名单镜像（与文件/命令同步） |
| `MinecraftPluginInfo` | `MinecraftPluginInfo` | `{instanceId}-{jarHash}` | 插件元数据缓存（避免每次解压 jar） |
| `MinecraftModInfo` | `MinecraftModInfo` | `{instanceId}-{jarHash}` | mod 元数据缓存 |
| `MinecraftBackupPlan` | `MinecraftBackupPlan` | `{instanceId}` | 备份计划（排除项/保留数/before-after 命令） |
| `MinecraftWorldProfile` | `MinecraftWorldProfile` | `{instanceId}-{worldName}` | 世界档案（种子/类型/大小/最后备份） |
| `MinecraftRestartPlan` | `MinecraftRestartPlan` | `{instanceId}` | 定时重启计划（警告时间点序列） |

---

## 6. 第三方 API

> 本节所有 `[实测]` 都是本机 PowerShell 直连的真实 HTTP 响应。

### 6.1 Modrinth API v2

| 用途 | 端点 | 实测 |
|---|---|---|
| 搜索 | `GET https://api.modrinth.com/v2/search?query=<q>&limit=<n>&facets=<json>` | **200** `[实测]` |
| 项目详情（含 slug） | `GET https://api.modrinth.com/v2/project/<slug\|id>` | **200** `[实测]` |
| **按版本+加载器筛版本** | `GET https://api.modrinth.com/v2/project/<slug>/version?game_versions=["1.21.4"]&loaders=["fabric"]` | **200** `[实测]` |
| 游戏版本清单 | `GET https://api.modrinth.com/v2/tag/game_version` | **200**，首项 `{"version":"26.4.1","version_type":"release","date":"2026-12-17T14:36:40Z","major":true}` `[实测]` |
| 加载器清单 | `GET https://api.modrinth.com/v2/tag/loader` | `[推测]` |
| 文件下载 | 版本的 `files[].url`，形如 `https://cdn.modrinth.com/data/<projId>/versions/<verId>/<filename>.jar` | `[实测，见响应]` |
| 哈希反查 | `GET https://api.modrinth.com/v2/version_file/<sha512>?algorithm=sha512` | `[推测]` |
| 批量最新 | `POST https://api.modrinth.com/v2/version_files/update` | `[推测]` |

**鉴权与 UA 要求**（**官方文档原文，非常重要**）：

> "To access the Modrinth API, **you must provide a uniquely-identifying User-Agent header**. Providing a user agent that only identifies your HTTP client library (such as "okhttp/4.9.3") increases the likelihood that we will block your traffic."
> 示例：`Bad: okhttp/4.9.3` / `Good: project_name` / `Best: github_username/project_name/1.56.0 (contact@launcher.com)`

**限流**：`300 请求/分钟`，响应头 `X-Ratelimit-Limit` / `-Remaining` / `-Reset`。**有无 token 限流相同**。`[确认，官方文档]`

👉 **实现建议**：`User-Agent: GPM-GamePlatform/1.0 (gpm@example.com)`。

**版本响应的关键字段**（实测见到的结构）：
```json
{
  "game_versions": ["1.21.4"],
  "loaders": ["fabric"],
  "environment": "client_only",        // client_only / server_only / *
  "id": "c3YkZvne",
  "project_id": "AANobbMI",
  "name": "Sodium 0.6.13 for Fabric 1.21.4",
  "version_number": "mc1.21.4-0.6.13-fabric",
  "downloads": 5974899,
  "version_type": "release",           // release / beta / alpha
  "status": "listed",                  // listed / archived / draft ...
  "files": [{
    "url": "https://cdn.modrinth.com/data/.../sodium-fabric-0.6.13+mc1.21.4.jar",
    "filename": "sodium-fabric-0.6.13+mc1.21.4.jar",
    "primary": true,
    "size": 1306799,
    "hashes": { "sha1": "...", "sha512": "..." }
  }],
  "dependencies": []
}
```
`[实测]`

> ⚠️ **重要**：`environment: "client_only"` 的 mod（如 **Sodium 优化 mod**）**装到服务端没用**，甚至会崩。服务端 mod 检索必须过滤 `environment != "client_only"`。

### 6.2 PaperMC API —— **v2 已死，改用 fill v3**

| 用途 | 端点 | 实测 |
|---|---|---|
| ❌ 旧版 | `https://api.papermc.io/v2/projects/paper/versions/1.21.4/builds` | **410 Gone** `[实测]` |
| ❌ 旧版 v3 | `https://api.papermc.io/v3/projects/paper` | **403 Forbidden** `[实测]` |
| ✅ **项目列表 + 版本** | `GET https://fill.papermc.io/v3/projects` | **200** `[实测]` |
| ✅ **单项目版本** | `GET https://fill.papermc.io/v3/projects/paper` | **200** `[实测]` |
| ✅ **某版本构建** | `GET https://fill.papermc.io/v3/projects/paper/versions/<ver>/builds` | **200** `[实测]` |
| ✅ Velocity | `GET https://fill.papermc.io/v3/projects/velocity` | **200** `[实测]` |
| ✅ Folia | `GET https://fill.papermc.io/v3/projects/folia` | **200**（在 projects 列表里）`[实测]` |

**`/v3/projects/paper` 响应结构**（实测）：
```json
{
  "project": { "id": "paper", "name": "Paper" },
  "versions": {
    "26.4": ["26.4.1","26.4","26.4-rc-2","26.4-rc-1"],
    "26.3": ["26.3","26.3-rc-3"],
    "1.21": ["1.21.11","1.21.11-rc3",...,"1.21"]
  }
}
```
👉 注意 `versions` 是 **"主版本 → 该系列所有版本（含 rc/pre）"的 map**，不是平铺数组。

**`/v3/projects/paper/versions/26.3/builds` 响应结构**（实测，数组）：
```json
[{
  "id": 278,
  "time": "2026-12-23T17:38:36Z",
  "channel": "STABLE",                 // STABLE / BETA / ALPHA（推测枚举）
  "commits": [{"sha":"...","time":"...","message":"..."}],
  "downloads": {
    "server:default": {
      "name": "paper-1.21.11-133.jar",
      "checksums": { "sha256": "2b1e11c0..." },
      "size": 54844192,
      "url": "https://fill-data.papermc.io/v1/objects/2b1e11..."
    }
  }
}]
```
`[实测]`

### 6.3 CurseForge API —— **必需 API key，无 key 直接 403**

| 用途 | 端点 | 实测 |
|---|---|---|
| 游戏列表 | `GET https://api.curseforge.com/v1/games` | **403 Forbidden**（无 key）`[实测]` |
| mod 搜索 | `GET https://api.curseforge.com/v1/mods/search?gameId=432&searchFilter=jei` | **403**`[实测]` |

**官方文档原文（鉴权与流程）**：
> "Authentication: **API Key (API_KEY)** — Parameter Name: `x-api-key`, in: header. The API key can be generated in the **CurseForge for Studios developer console**."

> "Base URL: `https://api.curseforge.com`；Pagination: 最大 50/页，总量上限 10000（`index + pageSize <= 10,000`）"
`[确认，读了 docs.curseforge.com/rest-api/]`

**申请流程（`[推测]`，基于文档措辞与业界常规）**：
1. 注册 Overwolf 账号 → 打开 **CurseForge for Studios** 控制台
2. 填写项目信息（应用名、用途、是否商用）→ 提交
3. 审核（通常数天）→ 拿 key
4. 用 `x-api-key` 头调用

👉 **结论**：**一期不要依赖 CurseForge**。它需要申请+审核，且审核可能拒。用 **Modrinth 覆盖（开源插件/mod 覆盖率高）**，CurseForge 作为"用户自填 key 后的可选增强"。

`gameId=432` 是 Minecraft 的 CurseForge game id —— `[推测，业界共识，未在本次实测（因无 key）]`。

### 6.4 Mojang / 版本清单

| 用途 | 端点 | 实测 |
|---|---|---|
| **版本清单** | `GET https://launchermeta.mojang.com/mc/game/version_manifest.json` | **200** `[实测]` |
| 某版本详情 | 清单里 `versions[].url`，形如 `https://piston-meta.mojang.com/v1/packages/<sha>/<ver>.json` | `[实测，见响应]` |
| 服务端 jar 下载 | 版本详情 → `downloads.server.url` | `[推测]` |
| 名字→UUID | `GET https://api.mojang.com/users/profiles/minecraft/<name>` | `[未实测]` |

**`version_manifest.json` 响应头部**（实测）：
```json
{
  "latest": { "release": "26.4.1", "snapshot": "26.4.1" },
  "versions": [
    { "id": "26.4.1", "type": "release",
      "url": "https://piston-meta.mojang.com/v1/packages/2e78ccd2.../26.4.1.json",
      "time": "2026-12-17T14:42:22+00:00",
      "releaseTime": "2026-12-17T14:36:40+00:00" }
  ]
}
```
`[实测]`

### 6.5 其他加载器元数据 API（汇总，实测）

| 加载器 | 端点 | 最新值 |
|---|---|---|
| Fabric loader | `https://meta.fabricmc.net/v2/versions/loader` | `0.20.1`（stable）`[实测]` |
| Fabric game | `https://meta.fabricmc.net/v2/versions/game` | `26.4.1`（stable）`[实测]` |
| Fabric **installer** | `https://meta.fabricmc.net/v2/versions/installer` | `[推测]` |
| Forge promos | `https://files.minecraftforge.net/net/minecraftforge/forge/promotions_slim.json` | 见 `promos` map `[实测]` |
| Quilt loader | `https://meta.quiltmc.org/v3/versions/loader` | `0.31.0-beta.9` `[实测]` |
| NeoForge | `https://maven.neoforged.net/api/maven/versions/releases/net/neoforged/neoforge` | 本机超时 `[未验证]` |
| Purpur | `https://api.purpurmc.org/v2/purpur` / `/v2/purpur/<ver>` / `/v2/purpur/<ver>/latest/download` | **200**，`{"metadata":{"current":"26.3"},...}` `[实测]` |
| Spigot 版本 | `https://hub.spigotmc.org/versions/<ver>.json` | **200**，含 `refs` / `hashes` / `javaVersions` `[实测]` |
| Spiget（SpigotMC 资源） | `https://api.spiget.org/v2/resources/<id>` | **200** `[实测]`；注意很多资源是 `external: true`（下载指向外部站点，不能直接拿到 jar） |

---

## 7. 部署形态与 itzg 环境变量

### 7.1 `TYPE` 取值（直接决定模板怎么写）

`TYPE` 默认 **`VANILLA`**。`[确认，docs/types-and-platforms/index.md]`

| 类别 | 典型取值 | 说明 |
|---|---|---|
| 原版 | `VANILLA` | Mojang 官方 server.jar |
| Bukkit 系 | `SPIGOT` / `PAPER` / `PURPUR` / `FOLIA` / `BUKKIT` / `LEAVES` / `PUFFERFISH` / `MOHIST` / `ARCLIGHT` / `CARDBOARD` | `PAPER_BUILD` / `PURPUR_BUILD` 等子变量可指定构建号 `[推测具体变量名]` |
| Mod 加载器 | `FABRIC` / `FORGE` / `NEOFORGE` / `QUILT` | 各有 `*_VERSION` 子变量 |
| 代理 | `VELOCITY` / `BUNGEECORD` / `WATERFALL` | ⚠️ Waterfall EOL |
| 其他 | `SPONGEVANILLA` / `LIMBO` / `NANOLIMBO` / `POSEIDON` / `CRUCIBLE` / `CUSTOM` / `PUMPKIN` | 见 others.md `[确认]` |
| 整合包平台 | `MODRINTH` / `AUTO_CURSEFORGE` / `CURSEFORGE` / `FTB` / `GTNH` / `PACKWIZ` | 用 `MOD_PLATFORM` 或 `TYPE` 选 `[确认]` |

### 7.2 部署模板（修正版）—— **把平台现有 `minecraft.yml` 的 5 个错误全修掉**

```yaml
services:
  minecraft:
    image: itzg/minecraft-server:java25          # 26.1+ 必须 Java 25；1.21.x 用 java21
    container_name: ${CONTAINER_NAME:-mc}
    tty: true                                     # 交互控制台必需
    stdin_open: true                              # 交互控制台必需
    restart: unless-stopped
    environment:
      EULA: "TRUE"                                # 必需
      TYPE: "${TYPE:-PAPER}"
      VERSION: "${VERSION:-26.4.1}"
      MEMORY: "${MEMORY:-2G}"
      INIT_MEMORY: "${MEMORY:-2G}"
      MAX_MEMORY: "${MEMORY:-2G}"
      RCON_PASSWORD: "${RCON_PASSWORD}"           # ★ 必须显式设，否则每次启动随机
      RCON_PORT: "25575"
      ENABLE_RCON: "true"
      ENABLE_QUERY: "true"                        # 需要玩家名单/插件列表时才开
      QUERY_PORT: "25565"                         # UDP
      MOTD: "${MOTD:-A Minecraft Server}"
      DIFFICULTY: "${DIFFICULTY:-normal}"
      MAX_PLAYERS: "${MAX_PLAYERS:-20}"
      PVP: "${PVP:-true}"
      ONLINE_MODE: "${ONLINE_MODE:-true}"
      ENABLE_WHITELIST: "${WHITELIST:-false}"
      ENFORCE_WHITELIST: "true"                   # 白名单变更立即踢人
      VIEW_DISTANCE: "${VIEW_DISTANCE:-10}"
      SIMULATION_DISTANCE: "10"
      SPAWN_PROTECTION: "16"
      LEVEL: "${LEVEL:-world}"
      TZ: "${TZ:-Asia/Shanghai}"
      USE_AIKAR_FLAGS: "true"                     # 生产服强烈建议
      # MODRINTH_PROJECTS: |                      # 见 §7.6
      #   fabric-api
      #   lithium
    ports:
      - "${GAME_PORT:-25565}:25565/tcp"
      - "${GAME_PORT:-25565}:25565/udp"           # ★ Query 是 UDP！
      # ★ 不映射 25575：RCON 不暴露到宿主
    volumes:
      - ${DATA_DIR:-./data}:/data                 # ★ 只挂 /data
    healthcheck:
      test: mc-health                             # ★ 镜像自带的健康检查
      interval: 30s
      timeout: 10s
      retries: 5
      start_period: 120s                          # 首次生成世界可能很久
```

**对平台现状的 5 处修正**：

| # | 现状 | 修正 | 依据 |
|---|---|---|---|
| 1 | `volumes: /data /config /mods /plugins` | **只挂 `/data`** | itzg 文档把所有东西都放 `/data` 下（"Everything the container manages is located under the container's `/data` path"）`[确认]` |
| 2 | `ports: 25575:25575` | **删掉**（或绑定 `127.0.0.1:25575:25575`） | RCON 明文；itzg 文档反复警告 `[确认]` |
| 3 | 缺 `25565/udp` | **加** | Query 是 UDP `[确认]` |
| 4 | 缺 `RCON_PASSWORD` | **加** | 否则随机密码 `[确认]` |
| 5 | 缺 `tty`/`stdin_open` | **加** | 否则 `docker attach` 控制台不可用 `[确认]` |

### 7.3 核心环境变量（已核实的）

| 变量 | 默认 | 必需 | 说明 | 来源 |
|---|---|---|---|---|
| `EULA` | — | ✅ | 必须 `TRUE` | `[确认]` |
| `TYPE` | `VANILLA` | | 服务端类型 | `[确认]` |
| `VERSION` | `LATEST` | | MC 版本 | `[确认]` |
| `MEMORY` / `INIT_MEMORY` / `MAX_MEMORY` | `1G` | | JVM 堆 | `[确认]` |
| `TZ` | `UTC` | | 时区 | `[确认]` |
| `UID` / `GID` | `1000` | | 运行用户 | `[确认]` |
| `MOTD` | 自动生成 | | 服务器描述；支持 `§` 颜色码和多行 `\n` | `[确认]` |
| `DIFFICULTY` | `easy` | | 难度 | `[确认]` |
| `LEVEL` | `world` | | 世界目录名（= `level-name`） | `[确认]` |
| `SEED` | 空 | | 世界种子（负数要加引号） | `[确认]` |
| `MODE` | — | | 游戏模式 | `[确认]` |
| `LEVEL_TYPE` | — | | 世界类型 | `[确认]` |
| `GENERATOR_SETTINGS` | — | | 平坦世界 JSON | `[确认]` |
| `ICON` | — | | 服务器图标 URL 或容器路径 | `[确认]` |
| `OVERRIDE_ICON` | `FALSE` | | | `[确认]` |
| `RESOURCE_PACK` / `RESOURCE_PACK_SHA1` / `RESOURCE_PACK_ENFORCE` | — | | 资源包 | `[确认]` |
| **`ENABLE_RCON`** | **`true`** | | **默认就是开的！** | `[确认]` |
| **`RCON_PASSWORD`** | **随机生成** | ✅ | 必须显式设 | `[确认]` |
| `RCON_PASSWORD_FILE` | — | | 优先于 `RCON_PASSWORD` | `[确认]` |
| `RCON_PORT` | `25575` | | **不要改** | `[确认]` |
| **`ENABLE_QUERY`** | `false` | | 开 GameSpy Query | `[确认]` |
| **`QUERY_PORT`** | `25565` | | UDP | `[确认]` |
| `BROADCAST_RCON_TO_OPS` | `false` | | 镜像默认**关**（服务端默认 `true`） | `[确认]` |
| `STOP_DURATION` | `60` | | 停止时等优雅退出的秒数 | `[确认]` |
| `STOP_SERVER_ANNOUNCE_DELAY` | 空 | | 停服前广播并等待的秒数 | `[确认]` |
| `STOP_SERVER_DELAY_COMMAND` | 空 | | 替代默认广播的命令 | `[确认]` |
| `SETUP_ONLY` | `false` | | 只装文件不启动（用于预生成） | `[确认]` |
| `PRE_START_SCRIPT` | 空 | | 启动前脚本 | `[确认]` |
| `USE_AIKAR_FLAGS` | `false` | | Aikar GC 优化 | `[确认]` |
| `OVERRIDE_SERVER_PROPERTIES` | `true` | | 设 `false` 则完全手工管 `server.properties` | `[确认]` |
| `SKIP_SERVER_PROPERTIES` | `false` | | 完全不生成 | `[确认]` |
| `DUMP_SERVER_PROPERTIES` | `false` | | 打印最终 `server.properties` | `[确认]` |
| `CUSTOM_SERVER_PROPERTIES` | — | | 自定义键（换行分隔 `k=v`） | `[确认]` |
| `WHITELIST` / `WHITELIST_FILE` | — | | 逗号或换行分隔的名字/UUID | `[确认]` |
| `ENABLE_WHITELIST` | — | | 设 `white-list` 属性 | `[确认]` |
| `ENFORCE_WHITELIST` | — | | 设 `enforce-whitelist` | `[确认]` |
| `EXISTING_WHITELIST_FILE` | `SYNC_FILE_MERGE_LIST` | | `SKIP`/`SYNCHRONIZE`/`MERGE`/`SYNC_FILE_MERGE_LIST` | `[确认]` |
| `OPS` / `OPS_FILE` / `EXISTING_OPS_FILE` | — | | 同上 | `[确认]` |
| `USER_API_PROVIDER` | `playerdb` | | 名字→UUID 的解析源（`playerdb` 或 `mojang`） | `[确认]` ⚠️ **重要** |
| `LOG_FILE_FORMAT` / `LOG_CONSOLE_FORMAT` / `LOG_TERMINAL_FORMAT` | `[%d{HH:mm:ss}] [%t/%level]: %msg%n` | | 日志格式 | `[确认]` |
| `ENABLE_ROLLING_LOGS` / `ROLLING_LOG_MAX_FILES` | 默认开 / `1000` | | 滚动日志 | `[确认]` |
| `CREATE_CONSOLE_IN_PIPE` | `false` | | 开 named pipe（配 `mc-send-to-console`） | `[确认]` |
| `CONSOLE` / `GUI` | `TRUE` | | 老版本兼容 | `[确认]` |
| `WEBHOOK_URL` / `WEBHOOK_SERVER_INFO` | — | | 生命周期回调（启停/失败） | `[确认]` ⭐ |
| `WEBSOCKET_CONSOLE` / `WEBSOCKET_PASSWORD` / `WEBSOCKET_ADDRESS` / `WEBSOCKET_ALLOWED_ORIGINS` / `WEBSOCKET_LOG_BUFFER_SIZE` | `false` / 同 RCON / `0.0.0.0:80` / 空 / `50` | | WS 控制台 | `[确认]` |
| `RCON_CMDS_STARTUP` / `_ON_CONNECT` / `_FIRST_CONNECT` / `_ON_DISCONNECT` / `_LAST_DISCONNECT` | — | | 自动执行命令 | `[确认]` |
| `MODRINTH_PROJECTS` / `MODRINTH_DOWNLOAD_DEPENDENCIES` / `MODRINTH_PROJECTS_DEFAULT_VERSION_TYPE` / `MODRINTH_LOADER` / `VERSION_FROM_MODRINTH_PROJECTS` / `IGNORE_FAILED_UPGRADES` | — / `none` / `release` / — / `false` / `false` | | mod/插件自动管理 | `[确认]` |
| `USE_AIKAR_FLAGS` / `USE_FLARE_FLAGS` / `USE_SIMD_FLAGS` | 各 `false` | | JVM 调优 | `[确认]` |
| **`WEBHOOK_URL`** | — | | ⭐ **服务器 start/stop/fail 时 POST 一个 JSON** —— 这是"实例状态第三方通知"的现成通道 | `[确认]` |

> ⭐ **`WEBHOOK_URL` 是个被低估的能力**：itzg 在服务器**启动/停止/失败**时 POST 一个 JSON payload。可以配 `WEBHOOK_SERVER_INFO: "TYPE,VERSION,MOTD"` 带上服务端信息。**这可以直接接到宿主的状态同步或通知系统**，比轮询 RCON 探测更准。`[确认，docs/variables.md Server 段]`

### 7.4 `server.properties` 环境变量映射（可直接用于生成表单）

itzg 把**几乎所有** `server.properties` 键都映射成了环境变量，命名规律是**大写下划线**（`max-players` → `MAX_PLAYERS`）。已核实的完整映射表（来自 `docs/configuration/server-properties.md`）：

`ACCEPTS_TRANSFERS` `ALLOW_FLIGHT` `ALLOW_NETHER` `ALLOWED_CONNECTION_IDS` `ANNOUNCE_PLAYER_ACHIEVEMENTS` `BROADCAST_CONSOLE_TO_OPS` `BROADCAST_RCON_TO_OPS` `BUG_REPORT_LINK` `ENABLE_COMMAND_BLOCK` `ENABLE_LEGACY_STATUS` `ENABLE_STATUS` `ENFORCE_SECURE_PROFILE` `ENTITY_BROADCAST_RANGE_PERCENTAGE` `FORCE_GAMEMODE` `FUNCTION_PERMISSION_LEVEL` `GENERATE_STRUCTURES` `GENERATOR_SETTINGS` `HARDCORE` `HIDE_ONLINE_PLAYERS` `KEY_ROTATION_PERIOD_SECONDS` `LOG_IPS` `MANAGEMENT_SERVER_*`（10 个） `MAX_BUILD_HEIGHT` `MAX_COMMAND_CHAIN_LENGTH` `MAX_ENTITY_CRAMMING` `MAX_ENTITY_COLLISION_RADIUS` `MAX_FUNCTION_CHAIN_DEPTH` `MAX_NEIGHBORS` `MAX_CHAINED_NEIGHBOR_UPDATES` `MAX_PLAYERS` `MAX_TICK_TIME` `MAX_WORLD_SIZE` `NETWORK_COMPRESSION_THRESHOLD` `ONLINE_MODE` `OP_PERMISSION_LEVEL` `PAUSE_WHEN_EMPTY_SECONDS` `PLAYER_IDLE_TIMEOUT` `PREVENT_PROXY_CONNECTIONS` `PVP` `RATE_LIMIT` `REGION_FILE_COMPRESSION` `RESOURCE_PACK_ID` `RESOURCE_PACK_PROMPT` `SERVER_NAME` `SIMULATION_DISTANCE` `SNOOPER_ENABLED` `SPAWN_ANIMALS` `SPAWN_MONSTERS` `SPAWN_NPCS` `SPAWN_PROTECTION` `STATUS_CONTACT_DETAILS` `STATUS_HEARTBEAT_INTERVAL` `SYNC_CHUNK_WRITES` `USE_NATIVE_TRANSPORT` `VIEW_DISTANCE`
`[确认，全部来自官方映射表]`

**关键机制**：
- 设成**空字符串** = 清除该属性（`-e RESOURCE_PACK=""`）；**不设** = 保留原值 `[确认]`
- 支持**占位符** `%VAR%` / `%env:VAR%` / `%date:FMT%`（DOS 风格，避免被 Docker 展开）`[确认]`
- 设 `DUMP_SERVER_PROPERTIES=true` 可以在启动时打印最终 `server.properties`（**调试神器**）`[确认]`

### 7.5 自动下载 mod / 插件（`MODRINTH_PROJECTS`）语法

```
Project
Project : Version
Project : ReleaseType            # release / beta / alpha
Prefix : Project                 # datapack / fabric / forge / paper
Prefix : Project : Version
@ ListingFile                    # @/path/to/list.txt
Project?                          # ★ 可选项目：找不到兼容版本就跳过并警告，不阻塞启动
```
`[确认，读了 docs/mods-and-plugins/modrinth.md]`

**行为要点**：
- **从列表里移除的项目会被自动删除**（"Entries that are removed from `MODRINTH_PROJECTS` will be automatically removed from the `mods` or `plugins` directory"）`[确认]`
- **空列表会删光所有 mod/插件**！`[确认]` ⚠️ 这是极度危险的行为，平台 UI 必须警告
- `?` 后缀让项目"可选"（地图/性能优化/管理插件这类经常跟不上版本的适用）`[确认]`

### 7.6 部署方式对比

| 方式 | 适用 | RCON | stdin | 优点 | 缺点 |
|---|---|---|---|---|---|
| **docker（`itzg/minecraft-server`）** | 首选 | ✅ 内建 | ✅（`-it` + attach） | `TYPE` 一把梭；自动下载 mod；健康检查；`WEBHOOK_URL` | 镜像 400MB+；首次启动慢 |
| **docker-compose** | 首选 | ✅ | ✅ | 同上 + 多服务（MC + BlueMap + 代理） | 同 docker |
| **linuxgsm（`mcserver`）** | 裸机 | ✅ 需自己开 | ✅ tmux | 轻量、好排查 | 无自动 mod 管理；需 Java 环境 |
| **linuxgsm-docker** | 折中 | ✅ | ✅ | LinuxGSM 脚本 + 容器隔离 | 镜像更新不如 itzg 频繁 |

---

## 8. 第三方面板参考

### 8.1 MCSManager（Node.js + Vue，**开源**）

**通信方式**：**RCON 为主 + 两种 UDP ping 为辅**

- RCON：`daemon/src/entity/commands/steam/rcon_command.ts` 用 **`rcon-srcds`** npm 库，**每条命令新建连接 → 执行 → 立即 `disconnect()`**：
  ```ts
  const rconServer = new Rcon({ port: instance.config.rconPort, host: targetIp,
                                encoding: "utf8", timeout: 1000 * 6 });
  await rconServer.authenticate(instance.config.rconPassword);
  rconServer.execute(command).then(res => { ... rconServer.disconnect(); });
  // 另有一个 10s 的兜底 setTimeout，超时就 disconnect 并 resolve("")
  ```
  `[确认，读了源码]`
- Java 版 ping：`mc_ping.ts` 用 `MCServerStatus` 类（**Server List Ping**），拿 `current_players` / `max_players` / `version` / `latency`
- 基岩版 ping：`mc_ping_bedrock.ts` 手搓一个 33 字节 RakNet Unconnected Ping，按 `;` 切分
  `[确认，读了源码]`

**值得抄的东西**：

| 亮点 | 说明 |
|---|---|
| **"服务端类型"是一个层级字符串** | `minecraft/java/paper`、`minecraft/java/forge`、`minecraft/bedrock/bds` —— 一条 `TYPE_MINECRAFT_*` 常量覆盖 20+ 种服务端，比 GPM 现在"5 个 gameCode"干净得多 `[确认，读了 useInstance.ts]` |
| **每个类型声明自己的配置文件清单** | `getInstanceConfigByType(type).map(v => v.path)` → 前端据此渲染"配置"页；后端只返回这些文件的当前值 `[确认，读了 useServerConfig.ts]` |
| **`server.properties` 保存时按类型特殊处理** | `ServerConfigFile.vue` 里：`if (configPath == "server.properties" && type.startsWith("minecraft/java")) { config_[key] = toUnicode(value) }` —— **在保存前把中文转成 `\uXXXX`**，避免编码问题 `[确认，读了源码]` |
| **RCON 设置是"实例级配置"** | 有独立的 `RconSettings.vue` 对话框：`enableRcon` / `rconIp` / `rconPort` / `rconPassword` 四项，存进实例 config `[确认]` |
| **命令助手** | `CmdAssistantDialog/MinecraftJavaForm.vue` —— 带表单的命令构造器（不是纯命令行） `[确认，存在]` |

> ⚠️ **MCSManager 的 `toUnicode` 有个坑**：它把**所有字符串值**都转成 `\uXXXX`，包括 `motd`。但 `server.properties` 是 Java `Properties` 格式，`\uXXXX` **会被正确解析回中文**。**所以这是对的**（而且规避了"用 ISO-8859-1 读写时中文变问号"的经典问题）。`[推测：Java Properties.load 确实解码 \\u，高置信]`

### 8.2 Crafty Controller（Python，GitLab，**开源**）

**通信方式**：**stdin 管道**（不是 RCON！）

```python
# app/classes/shared/server.py
def send_command(self, command):
    if not self.check_running() and command.lower() != "start":
        logger.warning(f'Server not running, unable to send command "{command}"')
        return False
    ...
    self.process.stdin.write(f"{command}\n".encode("utf-8"))
    self.process.stdin.flush()
    return True
```
`[确认，读了源码]`

**架构**：所有命令进一个 `queue.Queue`（`management_controller.queue_command`），由一个**独立的命令消费者线程**串行执行。`[确认，读了 management_controller.py 的 send_command → queue_command]`

**值得抄的东西**：

| 亮点 | 说明 |
|---|---|
| **命令队列化** | 所有控制命令（启停/命令/备份）进同一个队列串行执行 —— **天然避免并发冲突**（这正好解决 RCON 并发串包问题） `[确认]` |
| **审计日志** | `add_to_audit_log(user_id, f"issued command {command} for server {server_name}", server_id, remote_ip)` —— **每条命令都记"谁、在哪个 IP、对哪个服、发了什么"** `[确认]` |
| **备份的 before/after 钩子** | 备份配置有 `before` / `after` 命令字段 + `shutdown` 开关；若 `shutdown=true` 则停服备份后自动重启 `[确认]` |
| **崩溃检测 + 自动重启** | `crash_detected()` 有独立的 `crash_detection` 开关 `[确认]` |
| **按服务器的定时任务（APScheduler）** | `self.server_scheduler` 每个服一个 scheduler，`stats_<id>` / `save_stats_<id>` / `c_<id>` 三类 job `[确认，见 crash_detected 里的 remove_job]` |
| **Webhook** | 有 `create_webhook` / `get_webhooks_by_server` —— 每个服可配多个 webhook `[确认]` |

> ⚠️ **Crafty 这条路我们走不通**：stdin 要求**父进程持有子进程**。GPM 是"宿主管实例"，Docker 部署下插件拿不到主进程 stdin。**但"命令队列化 + 审计日志"这两个设计必须抄。**

### 8.3 Pterodactyl（PHP，egg 体系）

**通信方式**：**Wings daemon 在容器内跑一个 stdin/stdout 代理**，面板通过 WebSocket 与 Wings 通信。

**egg 体系的价值**：egg 是一个 YAML，声明：
- docker 镜像 + 启动命令
- **可以有多个"配置文件的解析器"**（`config.files`）—— 支持 properties / yaml / json / ini / xml / file 多种格式，每种格式有对应的"启动变量映射"
- 环境变量定义（`variables`，带 `rules` 正则校验）
- 安装脚本（install script）

`[推测：Pterodactyl 的 egg 细节未在本次逐字核验，基于业界共识]`

**值得抄的**：**"声明式配置解析器"这个抽象**。MC 的配置文件格式太多（properties / yaml / json / toml），如果插件里内建一个"文件格式解析器注册表"，就能用同一套 UI 渲染 `server.properties` / `spigot.yml` / `paper-global.yml` / `velocity.toml`。

### 8.4 itzg/mc-router

**通信方式**：**监听 25565，解析 Minecraft 握手包里的 hostname，按 hostname 路由到不同后端**。

**核心机制**：Minecraft 客户端连服务器时，握手包（Handshake）里有 `server address` 字段 —— 是玩家在客户端里填的**完整域名**。mc-router 就读这个，做**应用层 SNI**。

**值得抄的**：
- **零配置服务发现**：Docker 容器加 label `mc-router.host` 就自动注册；K8s 用 annotation `externalServerName` `[确认，README]`
- **按需唤醒**：可以把 0 副本的服拉起来（`auto-scale`）`[确认]`
- **玩家连接/断开 webhook** `[确认]`
- **Prometheus/InfluxDB 指标** `[确认]`

👉 **对 GPM 的意义**：如果未来要做"一个公网 IP 跑多个 MC 服"，mc-router 是现成方案；它的 **handshake 解析逻辑**（读 varint 长度 + packet id + protocol version + address）也可以复用，用于"从游戏端口直接判断服务端类型和版本" —— 这比 SLP 更底层。

### 8.5 AMP（Application Management Panel，闭源商业）

**没有源码可读**，只列已知特点：多游戏统一管理、实例模板、基于 .NET、有独立 API。`[未查到可靠源码来源，不细述]`

### 8.6 mc-server-runner

**itzg 镜像的进程包装器**（Go）。

**作用**：作为容器的 PID 1，负责：
1. 启动 Java 服务端作为子进程
2. **捕获 `SIGTERM` → 转发 `stop` 命令到服务端 stdin → 等进程优雅退出 → 超时才 `SIGKILL`**（对应 `STOP_DURATION` 默认 60s）
3. 提供 WebSocket 控制台（§3.4），端点常量 `/console`
4. 端口就绪检测（`mc-health`）

**CLI 参数实测**（读 README 的 `-h` 帮助输出）：
`-bootstrap` / `-debug` / `-detach-stdin` / `-named-pipe` / `-remote-console`（**SSH 远程控制台**）/ `-server-host` / `-server-port` / `-shell` / `-stop-command`（默认 `"stop"`）/ `-stop-duration` / `-stop-server-announce-delay` / **`-stop-server-skip-delay-when-empty`**（空服时跳过等待广播 —— 很好用）/ `-webhook-url` / `-webhook-server-info` / `-websocket-*` `[确认，读了 README]`

`[确认：已读 `websocket_shell_service.go` 源码确认 `/console` 端点；进程包装/信号处理逻辑为文档级确认]`

**对 GPM 的意义**：**"优雅停止"这件事 itzg 已经做好了**。我们发 `docker stop` 就会触发优雅停服，**不需要自己发 `stop` 命令**。这比 RCON `stop` 更安全（因为信号路径不依赖 RCON 可用）。

---

## 9. 风险与未决问题

### 9.1 技术风险（按严重度排序）

| # | 风险 | 影响 | 触发条件 | 缓解 | 等级 |
|---|---|---|---|---|---|
| **R1** | **RCON 整包单次写** | 命令偶发"假死"/连接重置，**极难复现** | 宿主用缓冲流或分片写；或"命令+哨兵"合并写 | 改 `RconService`：显式 `flush()` 且**每包一次 write**；命令与哨兵**分两次写且中间有读** | 🔴 高 |
| **R2** | **哨兵语义不同（`Unknown request`）** | 长输出被截断（`list` 百人服、`help`、`plugins`） | 宿主按 Source 期待空包回显 | 见到 `id==哨兵id` 任何响应即视为结束 | 🔴 高 |
| **R3** | **26.1 世界格式重构** | 读玩家 NBT / 备份白名单 / 世界大小统计全部错位 | 目标版本 ≥ 26.1 且代码硬编码 `playerdata`/`DIM-1` | 版本探测 + 双路径兼容（`playerdata` || `players/data`） | 🟠 中 |
| **R4** | **`server.properties` 被服务端重写** | 用户改了配置"没保存住"；mtime 变化导致误报 | 在线编辑 + 服务端重启 | 编辑时提示"需重启生效"；变更检测基于**内容 hash** 而非 mtime；遵守 `Properties` 转义 | 🟠 中 |
| **R5** | **`list` 输出 3 代格式** | 在线人数永远是 0（已发生过多起真实事故） | 只写了一个正则 | 多正则 fallback；或改用 Query `full` / SLP | 🟠 中 |
| **R6** | **`save-off` 后异常没 `save-on`** | **服务器从此不再自动保存，玩家进度全丢** | 备份过程中抛异常/超时/用户取消 | `try/finally` 保证 `save-on`；并做"save-off 超时自动恢复"的兜底 | 🔴 高 |
| **R7** | **`MODRINTH_PROJECTS` 空列表删光 mod** | 用户清空配置 → 所有 mod 被删 → 服起不来 | 平台 UI 允许清空 | UI 强警告 + 后端拒绝空值 | 🟠 中 |
| **R8** | **RCON 端口默认值冲突** | 连不上（宿主缺省 27015，MC 是 25575） | 实例配置没显式写 `rconPort` | 插件初始化时若检测到 gameCode=minecraft 且 rconPort=27015，自动改 25575 并提示 | 🟠 中 |
| **R9** | **PaperMC API v2 下线** | 版本/构建查询全挂 | 照抄旧教程 | 用 `fill.papermc.io/v3` | 🟢 低（已明确） |
| **R10** | **CurseForge 需申请审核** | mod 检索覆盖不全 | 一期就想接 CF | 一期只接 Modrinth；CF 做成"用户填 key 可选开启" | 🟢 低 |
| **R11** | **客户端 mod 被装到服务端** | 服务端启动崩溃 | 没过滤 `environment: client_only` | Modrinth 结果必须过滤 `environment != client_only` | 🟠 中 |
| **R12** | **基岩版无 RCON** | `mcb.yml` 的整条通信假设不成立 | 一期就想支持 BDS | 基岩版单列，走 UDP ping + stdin；或推迟 | 🟠 中 |
| **R13** | **多实例共享一个 RCON 密码** | 实例间串权限 | 平台用全局 RCON 密码模板 | 每实例生成独立密码 | 🟢 低 |
| **R14** | **世界备份体积暴涨** | 磁盘打满 → 服务端崩溃 | 没排除 `logs/`、没做保留策略 | 默认排除清单 + 保留 N 份 + 体积预估 | 🟠 中 |
| **R15** | **在线改 `online-mode`** | 玩家全掉线 / 离线服被绕过认证 | 误操作 | `online-mode` 标记为"高危键"，需二次确认 | 🔴 高（安全） |

### 9.2 平台现状需要修的地方（汇总）

1. `minecraft.yml`：8 个问题（§1.6）
2. `pmc.yml` / `vpmc.yml` / `wmc.yml` / `mcb.yml`：端口全错（§1.6）
3. `wmc.yml`：Waterfall 已 EOL，建议下线或标注"不推荐"
4. `docs/plugins.md` 需要新增 `plugin-minecraft` 条目与通信路线说明

### 9.3 未查到可靠来源 / 需二次核验的项

| 项 | 状态 | 建议 |
|---|---|---|
| `banned-players.json` / `banned-ips.json` 的**完整字段 schema** | 未找到单页权威文档 | 实现时以"读真实文件 + 宽容解析"为准，不做强校验 |
| **"服务端模式下必然用 `world_nether`/`world_the_end`"** | 未找到明文声明 | 实现时**同时探测** `world_nether/` 和 `world/DIM-1/` |
| **Server List Ping 协议字段细节** | 未逐字核验 | 若要用，需读 minecraft.wiki `Java_Edition_protocol/Server_List_Ping` |
| **Minecraft Server Management Protocol（26.x）** | 只确认了 `server.properties` 键与文档页存在 | **值得单独评估**：若它成熟，可能是比 RCON 更靠谱的未来通道 |
| **Meta 的 `plugins` 字段实际格式** | wiki 给了格式串，但 Paper 实际填什么未验证 | 实测一个 Paper 服的 full stat |
| **`velocity.toml` 的 RCON/Query 键名** | 读了配置文档但未覆盖全部字段 | 读 Velocity 源码 `default-velocity.toml` |
| **Forge/NeoForge 的 mod 元数据文件路径** | `META-INF/mods.toml` 是惯例，未读源码验证 | 解压一个 Forge mod jar 看 |
| **`plugins/x.jar.disabled` 是否官方支持禁用** | 逻辑上成立（后缀不匹配），无官方文档 | 在 Paper 上实测 |
| **LinuxGSM `mcserver` 的配置文件名** | 基于任务给的现状 | 抓 LinuxGSM 仓库 `lgsm/config-default/config-lgsm/mcserver/_default.cfg` |
| **Dynmap / squaremap 默认端口** | 未读到源码 | 抓各自 `configuration.txt` / `config.yml` |
| **PlayerDB / Mojang 名字→UUID 服务** | 未实测 | 实测 `api.mojang.com/users/profiles/minecraft/<name>` |
| **`MCServerStatus`（MCSManager 的 SLP 实现）** | 只看到调用 | 读 `mcsmanager-common` 的 SLS 实现 |
| **Pterodactyl egg 配置解析器细节** | 未读 | 抓一个官方 egg（如 `egg-paper.json`） |

### 9.4 需要用户拍板的问题

**问题 1（最重要）：宿主 `RconService` 改还是插件自实现？**

- **方案 A**：改宿主 `RconService`，加"单包写 + 哨兵器 + UTF-8"三个开关（**推荐**）
  - 优点：一处修复，未来其他游戏也能受益；符合 ADR-0016"传输层归 core"
  - 缺点：要动主应用 core，需回归测试 l4d2（Source RCON 不受影响？**需要验证** —— 加"哨兵模式"开关后 Source 走原路径即可）
- **方案 B**：插件侧自己实现一个 `MinecraftRconTransport`，不复用宿主
  - 优点：不动 core；完全自由
  - 缺点：**违反 ADR-0016 精神**（传输层应在 core）；日后重复维护

**问题 2：`minecraft.yml` 的默认 `version` 定哪个？**

- **26.4.1**（最新，但生态插件/服务端 mod 可能还没跟上）
- **1.21.11**（1.21 末版，生态最全）
- **留空 + `VERSION: LATEST`**（总是最新，但**升级不可控**，插件可能因版本跳跃与现有世界不兼容）
- 我倾向：**默认 `1.21.11`（生态稳）+ 允许用户改**，并在 UI 里提示"最新版是 26.4.1"。

**问题 3：`mcb` / `vpmc` / `wmc` / `pmc` 四个元数据怎么处理？**

- **方案 A**：保留 5 个 gameCode，插件只钩 `minecraft`（其他仍无插件）→ 用户选 `pmc` 就享受不到插件能力
- **方案 B**：收敛成 1 个 `minecraft` gameCode + `serverType` 枚举，旧的 4 个标记 `deprecated` 并隐藏（**推荐**）
- **方案 C**：插件同时钩 5 个 gameCode（技术上可行，但元数据里的端口错误必须全部修）

**问题 4：定时重启的"重启"是走 RCON `stop` 还是宿主停止 API？**

- **RCON `stop`**：简单，但会**断开 RCON 连接**（读不到响应），且不触发宿主的实例状态机
- **宿主停止 API**：状态机正确、有优雅停止，但插件要调实例 API（需确认 `InstanceQueryService` 之外是否有 stop 权限）
- **推荐**：**宿主 API 停止** + 停前用 RCON 广播。需要确认宿主的实例控制 API 是否对插件开放。

**问题 5：基岩版什么时候做？**

- 一期不做（推荐），原因：无 RCON、`mcb.yml` 端口错、需要独立的 UDP ping 实现 + stdin 控制
- 若要做，需要先修 `mcb.yml`，并接受"基岩版功能是 Java 版的子集"

**问题 6：地图插件是"检测并嵌入"还是"安装并配置"？**

- **只检测**：发现 `plugins/BlueMap` 存在 → 显示"打开地图"按钮（iframe 到 `:8100`）。**成本低，推荐一期**
- **能安装**：通过 Modrinth 装 BlueMap + 写 `core.conf` 的 `accept-download: true` + 映射端口。**成本高（含 EULA 合规问题）**

**问题 7：`WEBHOOK_URL` 要不要用？**

itzg 支持服务器 start/stop/fail 时 POST webhook。这可能比"轮询 RCON 探活"更准、更省。但需要宿主提供一个接收入口。**需要确认宿主是否愿意开这样一个 webhook 端点。**

---

## 10. 参考链接

> 全部访问日期：**2026-12-24**

### 10.1 官方 Wiki / 文档

| 主题 | 链接 |
|---|---|
| server.properties（Java + Bedrock 全键表） | https://minecraft.wiki/w/Server.properties |
| RCON 协议（包结构/分包/实现列表） | https://minecraft.wiki/w/RCON |
| Query 协议（GameSpy4，含 hex dump） | https://minecraft.wiki/w/Query |
| Java Edition level format（26.1 重构） | https://minecraft.wiki/w/Java_Edition_level_format |
| Server（whitelist/ops/permission 的 JSON schema） | https://minecraft.wiki/w/Server |
| Bedrock Dedicated Server（目录/UDP/无 RCON） | https://minecraft.wiki/w/Bedrock_Dedicated_Server |
| Crash（witty comment / `hs_err_pid` 位置） | https://minecraft.wiki/w/Crash |
| Paper 配置文件与目录总表 | https://docs.papermc.io/paper/reference/configuration/ |
| Velocity 配置（velocity.toml 全字段） | https://docs.papermc.io/velocity/configuration/ |
| Velocity vs BungeeCord vs Waterfall 对比 | https://github.com/papermc/docs/blob/main/src/content/docs/velocity/admin/reference/comparison.md |
| Waterfall EOL 公告（仓库 README） | https://github.com/PaperMC/Waterfall |

### 10.2 源码（读了具体文件）

| 项目 | 文件 | 用途 |
|---|---|---|
| **itzg/rcon-cli** | `rcon/rcon.go` | ★ **RCON 三个差异的直接证据**（单次 write / 哨兵 / 鉴权前置包） |
| **itzg/docker-minecraft-server** | `docs/variables.md` | 全部环境变量默认值 |
| 同上 | `docs/configuration/server-properties.md` | `server.properties` ↔ env 映射表、RCON/Query 说明、whitelist/ops 行为 |
| 同上 | `docs/types-and-platforms/index.md` | `TYPE` 默认 VANILLA |
| 同上 | `docs/mods-and-plugins/modrinth.md` | `MODRINTH_PROJECTS` 完整语法 |
| 同上 | `docs/sending-commands/commands.md` / `websocket.md` | `rcon-cli` 用法、named pipe、WS 控制台 schema |
| 同上 | `docs/data-directory.md` | `/data` 唯一挂载点 |
| 同上 | `scripts/shims/mc-send-to-console` | named pipe 注入实现 |
| **itzg/mc-server-runner** | `websocket_shell_service.go` | ★ WS 端点常量 `/console`（定案文档笔误）+ 进程包装/优雅停止 |
| **MCSManager** | `daemon/src/entity/commands/steam/rcon_command.ts` | RCON 每命令新建连接 |
| 同上 | `daemon/src/entity/commands/minecraft/mc_ping.ts` / `mc_ping_bedrock.ts` | Java SLP / Bedrock RakNet ping |
| 同上 | `frontend/src/hooks/useInstance.ts` | 服务端类型层级（20+ 种） |
| 同上 | `frontend/src/widgets/instance/ServerConfigFile.vue` | `server.properties` 保存时转 `\uXXXX` |
| 同上 | `frontend/src/widgets/instance/dialogs/RconSettings.vue` | RCON 实例级配置 UI |
| **Crafty Controller** | `app/classes/shared/server.py` | ★ **`send_command` 用 stdin 写**；`backup_server` 的 before/after/shutdown |
| 同上 | `app/classes/controllers/management_controller.py` | 命令队列 + 审计日志 + 备份配置默认值 |
| **BlueMap** | `common/src/main/resources/de/bluecolored/bluemap/config/webserver.conf` | 默认端口 **8100** |
| 同上 | `common/src/main/resources/de/bluecolored/bluemap/config/core.conf` | `accept-download` EULA 开关 |
| **Fabric** | `FabricMC/fabric-example-mod` 的 `src/main/resources/fabric.mod.json` | `fabric.mod.json` 真实结构 |
| **Mojang** | `launchermeta.mojang.com/mc/game/version_manifest.json` | 版本清单（实测） |

### 10.3 API 文档

| API | 链接 |
|---|---|
| Modrinth API（UA 要求 / 限流 300/min） | https://docs.modrinth.com/api/ |
| CurseForge REST API（`x-api-key` / 10000 上限） | https://docs.curseforge.com/rest-api/ |
| PaperMC fill v3（替代已下线的 api.papermc.io/v2） | https://fill.papermc.io/v3/projects |
| NeoForge 版本体系说明（CalVer 官方解释） | https://docs.neoforged.net/docs/gettingstarted/versioning |
| Mojang 26.1 Snapshot 1（CalVer 起始 + Java 25） | https://www.minecraft.net/en-us/article/minecraft-26-1-snapshot-1 |

### 10.4 本次实测（本机 PowerShell 直连）记录

| 端点 | 结果 |
|---|---|
| `https://api.papermc.io/v2/projects/paper/versions/1.21.4/builds` | **410 Gone** |
| `https://api.papermc.io/v3/projects/paper` | **403 Forbidden** |
| `https://fill.papermc.io/v3/projects` | **200** |
| `https://fill.papermc.io/v3/projects/paper` | **200**（含 `versions` map） |
| `https://fill.papermc.io/v3/projects/paper/versions/26.3/builds` | **200**（含 download url + sha256） |
| `https://fill.papermc.io/v3/projects/velocity` | **200** |
| `https://api.modrinth.com/v2/search?query=sodium&limit=1` | **200** |
| `https://api.modrinth.com/v2/project/sodium` | **200** |
| `https://api.modrinth.com/v2/project/sodium/version?game_versions=["1.21.4"]&loaders=["fabric"]` | **200** |
| `https://api.modrinth.com/v2/tag/game_version` | **200**（首项 26.4.1） |
| `https://api.curseforge.com/v1/games` | **403 Forbidden**（无 key） |
| `https://api.curseforge.com/v1/mods/search?gameId=432&searchFilter=jei` | **403 Forbidden** |
| `https://launchermeta.mojang.com/mc/game/version_manifest.json` | **200**（latest.release = 26.4.1） |
| `https://api.purpurmc.org/v2/purpur` | **200**（current 26.3） |
| `https://api.purpurmc.org/v2/purpur/1.21.11` | **200**（latest build 2568） |
| `https://hub.spigotmc.org/versions/1.21.4.json` | **200**（含 javaVersions [65,68]） |
| `https://api.spiget.org/v2/resources/9089` | **200**（`external: true`） |
| `https://meta.fabricmc.net/v2/versions/loader` | **200**（0.20.1） |
| `https://meta.fabricmc.net/v2/versions/game` | **200**（26.4.1） |
| `https://files.minecraftforge.net/net/minecraftforge/forge/promotions_slim.json` | **200** |
| `https://meta.quiltmc.org/v3/versions/loader` | **200**（0.31.0-beta.9） |
| `https://maven.neoforged.net/api/maven/versions/releases/net/neoforged/neoforge` | **超时**（网络原因，非端点不存在） |

### 10.5 平台内相关文件

| 文件 | 说明 |
|---|---|
| `backend/core/src/main/resources/games/minecraft.yml` | Java 版元数据（需按 §1.6 修 8 处） |
| `backend/core/src/main/resources/games/mcb.yml` | 基岩版（端口全错） |
| `backend/core/src/main/resources/games/pmc.yml` | PaperMC（与 minecraft 重复） |
| `backend/core/src/main/resources/games/vpmc.yml` | Velocity（端口错） |
| `backend/core/src/main/resources/games/wmc.yml` | Waterfall（EOL） |
| `docs/design/adr/0016-rcon-host-capability.md` | RCON 上提的主应用 ADR（本次改动需先读它） |
| `docs/design/adr/0017-instance-info-provider.md` | `InstanceInfoProvider`（在线人数上报） |

---

## 附录 A：RCON 实现伪代码（给开发直接用）

```java
// ── 包序列化：必须单次写出 ──────────────────────────
void writePacket(OutputStream out, int id, int type, String payload) throws IOException {
    byte[] body = payload.getBytes(StandardCharsets.UTF_8);
    int size = 4 + 4 + body.length + 2;
    ByteBuffer buf = ByteBuffer.allocate(4 + size).order(ByteOrder.LITTLE_ENDIAN);
    buf.putInt(size); buf.putInt(id); buf.putInt(type);
    buf.put(body); buf.put((byte) 0x00); buf.put((byte) 0x00);
    out.write(buf.array());       // ★ 一次 write，整包
    out.flush();                  // ★ 立即 flush，禁止缓冲合并
}

// ── 鉴权 ──────────────────────────────────────────
boolean auth(int id, String password) throws IOException {
    writePacket(out, id, 3, password);
    while (true) {
        Packet p = readPacket(in);
        if (p.type != 2) continue;              // 跳过其他类型（兼容 Source 的前置空包）
        if (p.id == -1) return false;           // ★ 鉴权失败
        if (p.id == id) return true;            // ★ MC 无前置包，直接到这一步
    }
}

// ── 执行命令（带哨兵）──────────────────────────────
String exec(int id, String command) throws IOException {
    writePacket(out, id, 2, command);

    // 1) 先拿到第一个响应包（确保服务端已经在响应，见 D1 注释）
    StringBuilder sb = new StringBuilder();
    Packet first = readPacketMatching(id);
    sb.append(first.payload);
    if (first.payload.length() < 4096) {
        // 可能已结束，但仍要确认（长度 < 4096 不可靠）
    }

    // 2) 发哨兵：空 payload 的 RESPONSE_VALUE(0)
    int sentinelId = nextId();
    writePacket(out, sentinelId, 0, "");

    // 3) 累积直到收到哨兵响应（MC 回 "Unknown request 0"，Source 回空包 —— 两者都认）
    while (true) {
        Packet p;
        try {
            p = readPacket(in);         // 带 read timeout
        } catch (SocketTimeoutException e) {
            terminatorUnsupported = true;    // 该服务端不回哨兵，本连接后续降级为首包即止
            return sb.toString();
        }
        if (p.id == sentinelId) return sb.toString();
        if (p.id == id)         sb.append(p.payload);
        // 其他 id 的包丢弃（历史残留）
    }
}
```

**关键注释（来自 itzg `rcon-cli` 源码，直接翻译）**：
- `writePacket` 必须单次 `write` —— "the Minecraft server does not cope with a packet arriving in pieces"
- 哨兵**必须在收到第一个响应后**才发 —— "The terminator is deliberately sent only now that the server has started responding"
- 命令 + 哨兵**不能合并写** —— 否则 "two packets written back to back" 会让服务端断开

---

## 附录 B：`list` 命令解析器（应对 3 代格式）

```java
private static final Pattern[] LIST_PATTERNS = {
    // 第 2 代（1.20.3 ~ 26.1）：There are 2 of a max of 20 players online: a, b
    Pattern.compile("There are (\\d+) of a max of (\\d+) players online:?(.*)"),
    // 第 3 代（Paper 26.2+）：There are 2 out of maximum 20 players online.
    Pattern.compile("There are (\\d+) out of maximum (\\d+) players online\\.?\\s*(.*)"),
    // 第 1 代（< 1.20.3）：There are 2/20 players online: a, b
    Pattern.compile("There are (\\d+)/(\\d+) players online:?(.*)"),
};

static PlayerList parse(String raw) {
    String clean = raw.replaceAll("\u00A7.", "");      // 剥掉 §x 颜色码
    for (Pattern p : LIST_PATTERNS) {
        Matcher m = p.matcher(clean);
        if (m.find()) {
            int online = Integer.parseInt(m.group(1));
            int max    = Integer.parseInt(m.group(2));
            String rest = m.group(3).trim();
            List<String> names = rest.isEmpty() ? List.of()
                : Arrays.stream(rest.split(",\\s*")).filter(s -> !s.isBlank()).toList();
            return new PlayerList(online, max, names);
        }
    }
    return null;    // ★ 解析失败要返回 null，让上层降级到 Query/SLP，不要返回 0
}
```

**要点**：
1. **多正则顺序匹配** —— 新格式在前（因为 26.x 是最新）
2. **剥颜色码** `\u00A7.`（`§` + 一个字符）
3. **解析失败返回 null，而不是 0** —— 否则仪表盘会一直显示"0 人在线"（这是真实事故）
4. **审计**：一旦发现"所有正则都匹配不上"，应该**在日志里打一条 WARN + 原始响应**，方便快速发现新格式
