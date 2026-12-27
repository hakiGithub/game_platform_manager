# 冒险岛（MapleStory）服务端生态调研

> 调研日期：2026-12-25 ｜ 用途：判断 GPM 是否对接、对接哪个服务端、走哪条通信路线
> 证据分级：`[确认]` = GitHub 源码/API 实测可验证；`[推测]` = 基于已确认事实的推断；`[未查到]` = 无可靠来源
> 说明：本次由 lead 直接调研（原调研子智能体在收尾阶段崩溃，零产出）。结论均在 `P0nk/Cosmic` master 分支上实测。

---

## 0. 结论摘要

**推荐对接 Cosmic（`P0nk/Cosmic`），走「直连 MySQL + 文件/配置」路线，不做协议客户端。**

三条依据：

1. **HeavenMS 已死，Cosmic 是唯一活跃分支。** `[确认]` 实测 GitHub API：`ronancpl/HeavenMS` 1211 star 但 **archived=true**、最后推送 **2019-12-28**；`P0nk/Cosmic` 850 star、最后推送 **2026-02-03**、AGPL-3.0。
2. **Cosmic 官方自带 Docker + docker-compose。** `[确认]` 仓库根目录同时有 Dockerfile 与 docker-compose.yml，已把「游戏服 + MySQL 8.4」编排好——**与 GPM 的部署方式统一 docker-compose 直接对齐，平台层零改动**。
3. **accounts 表天生运维友好。** `[确认]` `001-account.sql` 里直接有 loggedin / banned / banreason / tempban / webadmin / mute 六个运维字段。在线判定、封禁、禁言、GM 权限全部是现成列。

**没有的东西（决定插件不能走协议）**：Cosmic **没有 RCON、没有内建 HTTP/REST、服务端不读 stdin**。

---

## 1. 服务端项目盘点

| 项目 | 定位 | Star | 最后推送 | 归档 | License | 运行时 |
|---|---|---:|---|---|---|---|
| **`P0nk/Cosmic`** | **GMS v83，活跃主力** | **850** | **2026-02-03** | 否 | AGPL-3.0 | Java 21 |
| `ronancpl/HeavenMS` | v83 经典分支（Cosmic 上游） | 1211 | 2019-12-28 | **是** | AGPL-3.0 | Java 8 |
| `P0nk/Cosmic-client` | 配套客户端 | 124 | 2025-06-26 | 否 | 无 | — |
| `JacobElliott08/HeavenMS` 等 fork | 二次修改 | 0~1 | 2025-11 | 否 | 同上游 | 部分已升 Java 21 |
| `OriLevy/Cosmic` | Docker 部署增强 fork | — | 2025-09 | 否 | 同上游 | Java |

### 1.1 谱系

```
OdinMS (2008) -> ... -> MapleSolaxia -> HeavenMS (2019, 已归档)
                                        -> Cosmic (2021 起, 活跃, Java 21)
```

`[确认]` Cosmic README：launched on March 2021, based on code from a long line of server emulators spanning over a decade - starting with OdinMS (2008) and ending with HeavenMS (2019).

### 1.2 版本覆盖

`[确认]` Cosmic 明确是 **GMS v83**。**不支持高版本**（v176/v186 之类）。

> 国内私服圈若要高版本，通常走闭源商业端，不在开源生态内，无法作为 GPM 插件基础。**需与用户确认：能接受 v83 吗。**

---

## 2. 通信路线

### 2.1 通道总表

| # | 通道 | 存在吗 | 能力 | 成本 | 推荐度 |
|---|---|---|---|---|---|
| 1 | **直连 MySQL** | 是 `[确认]` | 账号、角色、封禁、禁言、GM 权限、物品 | 低（JDBC） | 主通道 |
| 2 | 控制台 / stdin | **否** `[确认]` 不读 stdin | — | — | 不可用 |
| 3 | RCON | **否** `[确认]` | — | — | 不存在 |
| 4 | 内建 HTTP/REST | **否** `[确认]` | — | — | 不存在 |
| 5 | 后台 GM 命令 | 是，174 个命令类 | 踢人、给物品、传送 | 高（需模拟客户端发 GM 包） | 不划算 |
| 6 | 配置文件 + 日志 | 是 `[确认]` | 倍率、世界、开关 | 极低 | 补充 |
| 7 | 自建 HTTP 桥 | 可行但要 fork | 全量 | 高（维护 fork） | 非必要 |

### 2.2 关键判定：为什么只能走数据库

**`[确认]` 无 HTTP 接口。** 在 Cosmic 完整文件树里搜 web|http|rest|api|endpoint|admin 的 .java 文件，命中**全部是误报**：MapId / MapItem / MapInfoRetriever / AdminChatHandler（游戏内聊天包处理器）/ AdminCommandHandler（游戏内命令包处理器）/ AdminLogHandler。**没有一个 Web 服务端**。

**`[确认]` 无 RCON。** 服务端是自己实现的 Java NIO 协议 + MySQL，没有 RCON 监听。

**`[确认]` 服务端不读 stdin。** config.yaml 里有一堆 USE_DEBUG_SHOW_* 的“打印到 cmd”开关（说明 stdout 有输出），但 Server.java 中搜 Scanner|System.in 无命中。→ **不能用 docker exec 写 stdin 下发命令**（这正是 FiveM/FreeKill 能用的手段）。

**`[确认]` GM 命令是游戏内触发的。** scripts/npc/commands.js 原文定义：普通玩家命令前缀 `@`，GM 命令前缀 `!`，GM 等级 7 档（Common/Donator/JrGM/GM/SuperGM/Developer/Admin）。

共 **174 个命令类**（`src/main/java/client/command/commands/gm*/`），含 DcCommand（踢下线）、BanCommand、ItemCommand、LevelCommand、JailCommand 等。

> 但**下发的唯一途径是玩家客户端发命令包**。插件要在服务端侧调用同一套 CommandsExecutor，必须 fork 服务端加接口 —— 成本远高于直连数据库。`[推测]`

### 2.3 与 GPM 的通道映射

| GPM 能力 | 冒险岛怎么落地 |
|---|---|
| InstanceInfoProvider（在线人数） | `SELECT COUNT(*) FROM accounts WHERE loggedin = 1` `[确认]` 字段存在 |
| 踢人 | 改 loggedin=0 **不行**（不会断开在线会话）。真正踢人要靠 DcCommand。`[推测]` **这是本插件最大的能力缺口** |
| 封禁/解封 | 写 banned=1 + banreason + tempban `[确认]` 字段存在，登录时校验 |
| 禁言 | mute 列 `[确认]` 存在，语义 `[推测]` |
| GM 权限 | webadmin 列 `[确认]` 存在；游戏内 GM 等级来自角色表，需核实 |
| 物品/金币发放 | 直接写 inventory 表风险高（绕过库存校验），建议降级为只读展示 |
| 倍率配置 | 改 config.yaml 的 exp_rate / meso_rate / drop_rate，**需重启** `[确认]` |
| 日志 | USE_ENABLE_CHAT_LOG / USE_AUTOBAN_LOG 等开关；日志落在容器 stdout |
| 备份 | database/docker-db-data 卷 + config.yaml + scripts + wz（wz 体积大，需单独策略） |

---

## 3. 数据模型（已确认）

### 3.1 accounts 表（001-account.sql 全文实测）

| 列 | 类型 | 运维含义 |
|---|---|---|
| id | INT AUTO_INCREMENT | 账号 ID |
| name | VARCHAR(13) UNIQUE | 账号名（最长 13） |
| password | VARCHAR(128) | 密码哈希（BCRYPT_MIGRATION: true，从 SHA-1/SHA-512 迁移到 bcrypt） |
| pin / pic | VARCHAR(10) / VARCHAR(26) | 二级密码 |
| **loggedin** | TINYINT default 0 | **在线标记** |
| lastlogin | TIMESTAMP | 最后登录 |
| **banned** | TINYINT default 0 | **封禁标记** |
| **banreason** | TEXT | **封禁原因** |
| **tempban** | TIMESTAMP | **临时封禁到期**（默认 2005-05-11 表示未封） |
| **webadmin** | INT default 0 | **GM 等级**（7 档） |
| **mute** | INT default 0 | 禁言（语义待核实） |
| nxCredit / maplePoint / nxPrepaid | INT | 三种点数 |
| characterslots | TINYINT default 3 | 角色槽位 |
| hwid | VARCHAR(12) | 机器码 |

### 3.2 其它表

`src/main/resources/db/tables/` 下至少 16 个 DDL：account / character / inventory / skill / pet / quest / guild / keymap / drop / storage / shop / character-state / cashshop / gift / marriage / monsterbook。

`[确认]` 数据库名 **cosmic**，MySQL 8.4.0。

---

## 4. 部署形态（Cosmic 官方 compose 实测）

### 4.1 官方 docker-compose.yml 要点

```yaml
services:
  maplestory:
    build: .
    depends_on: [db]
    ports:
      - "8484:8484"            # 登录服
      - "7575-7577:7575-7577"  # 世界1 频道1-3
    volumes:
      - ./config.yaml:/opt/server/config.yaml
      - ./scripts:/opt/server/scripts
      - ./wz:/opt/server/wz
    environment:
      DB_HOST: "db"
  db:
    image: mysql:8.4.0
    environment:
      MYSQL_DATABASE: "cosmic"
      MYSQL_ROOT_PASSWORD: ""
      MYSQL_ALLOW_EMPTY_PASSWORD: yes
    ports:
      - "3307:3306"
    volumes:
      - ./database/docker-db-data:/var/lib/mysql
```

### 4.2 端口规则（重要，容易配错）

`[确认]` 源码注释：Format WWCC, where WW is 75 plus the world number and CC is 75 plus the channel number (both zero indexed).

→ 登录服固定 **8484**；频道端口 = 75+世界号 与 75+频道号 拼接的 4 位数。世界 1 频道 1-3 → 7575/7576/7577。

> **部署模板里的端口不能写死**，要跟 config.yaml 里 worlds[].channels 联动。这是与其它游戏插件不同的特殊点。

### 4.3 Dockerfile

`[确认]` 两阶段：maven:3.9.6-amazoncorretto-21 构建 JAR → amazoncorretto:21 运行。运行目录 /opt/server，挂载 /opt/server/{config.yaml,scripts,wz}。

### 4.4 体积与资源

| 项 | 量级 | 来源 |
|---|---|---|
| wz/ 客户端数据 | **大**（通常 GB 级） | `[确认]` Dockerfile 注释：Copy the wizet files first since they are so big and wont change often |
| MySQL 数据 | 中 | 随玩家数增长 |
| 内存 | `[未查到]` 官方无基准 | 需实测 |

---

## 5. 与 GPM 的对接建议

### 5.1 推荐方案

| 层 | 落地方式 |
|---|---|
| 部署 | 插件 MaplestoryDeployConfig 声明 compose 模板（基于官方 compose，加变量：世界数、频道数、倍率） |
| 通信 | **直连 MySQL**（复刻 dnf-tw 的 DbProfileSpec，默认 dbHost=db / dbPort=3306 / dbUser=root / dbPassword=空 / database=cosmic） |
| 在线人数 | SELECT COUNT(*) FROM accounts WHERE loggedin=1 |
| 账号/封禁/禁言/GM | 直接读写 accounts 对应列 |
| 踢人 | **一期不做**（无 DB 通道，需 GM 命令）。UI 标注同龙之谷的“待实测确认” |
| 物品/金币 | **一期只读展示**，不做写入（绕过库存校验风险太高） |
| 倍率配置 | 编辑 config.yaml，标注需重启 |
| 日志 | 读容器 stdout / 挂载日志 |

### 5.2 与已有插件对比

| 维度 | plugin-dnf-tw | **plugin-maplestory（拟）** |
|---|---|---|
| 数据库 | MySQL 5 库（taiwan_*） | **MySQL 1 库（cosmic）** |
| 连接档案 | DbProfileSpec | 可**几乎直接复用** |
| 部署 | compose | compose（官方自带） |
| 踢人通道 | 有（DB） | **无** |
| 特殊点 | SSH 隧道 | **端口 WWCC 规则联动** |

---

## 6. 风险与未决问题

| # | 风险 | 等级 | 说明 |
|---|---|---|---|
| **R1** | **只能做 v83** | 中 | Cosmic 仅支持 GMS v83。要高版本，开源生态无解 |
| **R2** | **踢人无通道** | 高 | 改 loggedin=0 不会断开会话。真正踢人需 GM DcCommand |
| **R3** | **写物品/金币风险** | 高 | 直接改 inventory 表绕过库存校验，可能损坏角色数据 |
| **R4** | **wz/ 体积大** | 中 | 影响部署时长与备份策略 |
| **R5** | **端口规则特殊（WWCC）** | 中 | 部署模板必须与 channels 配置联动 |
| **R6** | AGPL-3.0 | 低 | 只对接不改代码则无影响 |
| **R7** | mute 列语义未核实 | 低 | 时间戳还是布尔，需实测 |

### 未决问题（需用户拍板）

1. **能接受 GMS v83 吗？** 这是 Cosmic 的上限，要高版本开源生态无解。
2. **踢人降级为“封禁 + 下次登录拦截”可接受吗？**（与龙之谷同样的取舍）
3. **物品/金币发放只读展示，还是要做写入？** 写入需要额外安全设计。
4. **wz/ 资源从哪来？** 版权敏感，GPM 不该分发。

---

## 7. 参考链接（2026-12-25 访问）

| 内容 | 链接 |
|---|---|
| Cosmic 服务端仓库 | https://github.com/P0nk/Cosmic |
| Cosmic 客户端仓库 | https://github.com/P0nk/Cosmic-client |
| HeavenMS 原仓库（已归档） | https://github.com/ronancpl/HeavenMS |
| 官方 docker-compose | https://raw.githubusercontent.com/P0nk/Cosmic/master/docker-compose.yml |
| 官方 Dockerfile | https://raw.githubusercontent.com/P0nk/Cosmic/master/Dockerfile |
| accounts 表 DDL | https://raw.githubusercontent.com/P0nk/Cosmic/master/src/main/resources/db/tables/001-account.sql |
| 服务端配置 | https://raw.githubusercontent.com/P0nk/Cosmic/master/config.yaml |
| 游戏内命令前缀定义 | https://raw.githubusercontent.com/P0nk/Cosmic/master/scripts/npc/commands.js |
| GitHub API 元信息 | https://api.github.com/repos/P0nk/Cosmic |

---

## 8. 客户端：Cosmic-client（补充，2026-12-26 实测）

**有。** `P0nk/Cosmic-client` —— 124 star、最后推送 2025-06-26、仓库仅 6 KB（大文件走 Git LFS）、**无 License**。README 自述：`Client files for Cosmic (MapleStory v83 server)`。

### 8.1 仓库里有什么（Git LFS 实测体积）

| 文件 | 体积 | 说明 |
|---|---:|---|
| `MapleGlobal-v83-setup.exe` | **1.76 GB** | 当年官网的 v83 原版安装包（含原版 wz、`HShield` 等） |
| `HeavenMS-localhost-WINDOW.exe` | **9.9 MB** | **改过的客户端主程序**（窗口模式、解除移速上限、指向本机） |
| `cosmic-wz/*.wz` × 12 | **1.46 GB** | 自定义 wz（Character 197MB / Map 609MB / Mob 458MB / Npc 51MB / Reactor 52MB / Skill 73MB …） |

合计约 **3.2 GB**，全部是 Git LFS 对象；**GitHub Releases 的 v0.14.0 附件数为 0**（只有 tag），要拿文件得 `git lfs clone` 或逐个下 raw。

### 8.2 使用流程（README 原文要点）

1. 装 `MapleGlobal-v83-setup.exe`（默认 `C:\Nexon\MapleStory`）
2. **删掉**安装目录里的 `HShield/` 整个目录、`ASPLnchr.exe`、`MapleStory.exe`、`Patcher.exe`
3. 把 `cosmic-wz/` 的 12 个 wz **覆盖**进安装目录
4. 把 `HeavenMS-localhost-WINDOW.exe` 拷进安装目录，双击运行

### 8.3 对插件的意义（运维要点）

| # | 要点 | 影响 |
|---|---|---|
| C1 | **只支持 Windows** | 客户端是 Windows exe；GPM 插件不做客户端分发，只做服务端管理 |
| C2 | **默认连 `127.0.0.1`** | README：要用 HxD 十六进制编辑器把 exe 里**三处** `127.0.0.1` 改成服务器 IP。玩家拿到的客户端需预先改好（或另配登录器） |
| C3 | **客户端被 Windows Defender 报毒** | README 明说会被自动删除，需把下载目录加排除项；对玩家体验是硬伤 |
| C4 | **服务端也要 wz** | Cosmic compose 把 `./wz:/opt/server/wz` 挂进容器 → 部署模板必须要求用户提供这 1.46 GB 的 wz（版权敏感，平台不能内置） |
| C5 | **版本要匹配** | README：客户端 release tag 对应服务端 tag，建议都用最新 |
| C6 | **README 提到客户端启动不稳** | 偶尔要“狂点几次”才能起来；属客户端已知问题 |

### 8.4 结论

- **有客户端**：`Cosmic-client` 就是一个完整可用的 v83 客户端包（原版安装包 + 改过的 exe + 自定义 wz）。
- 但它是 **Windows 桌面客户端**，不是 Web 客户端；GPM 插件只做服务端侧管理，不负责分发客户端。
- 对插件的直接影响：部署 Cosmic 时需要 **1.46 GB 的 wz** 作为服务端运行依赖 → 这是与 `wz/` 体积相关的 R4 风险的具体数字。

参考：https://github.com/P0nk/Cosmic-client 、https://raw.githubusercontent.com/P0nk/Cosmic-client/main/README.md