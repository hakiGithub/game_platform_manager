# 新游戏扩展 SOP + 龙之谷方案（选项一：docker-compose 包起来）

> 定稿日期：2026-12-25
> 前置决策：GPM 平台化边界 = **部署方式固定为 docker-compose**，扩展性来自「游戏元数据 + 插件」，部署引擎不做通用化。
> 龙之谷决策：**选项一**——不新增部署方式，用 compose 包住，平台层零改动。

---

## 第一部分：新游戏扩展 SOP

### 1. 三层边界（唯一判断依据）

| 层 | 位置 | 放什么 | 绝不放什么 |
|---|---|---|---|
| **平台** | `backend/core` | 主机纳管、Docker/compose 执行、容器生命周期、文件通道、任务中心、定时任务、实例状态机、审计 | 任何单个游戏的编排细节 |
| **游戏元数据** | `games/{code}.yml` | `code` / `name` / `icon` / `deployTypes`(仅 `docker-compose`) / `defaultPorts` | **composeTemplate、镜像、卷、环境变量** |
| **插件** | `plugin-{code}` 独立仓库 | 编排模板、通信客户端、业务能力、独有页面、长任务、定时器 | 平台级通用能力 |

### 2. 判断规则（四条，按序问）

1. **能写成 compose 里的一行 YAML？** → 插件的 `DeployConfigDeclaration.composeTemplate`
2. **能写成「调哪个命令 / 哪个接口 / 哪张表」？** → 插件里的 Service
3. **只是「这游戏叫什么、图标、默认端口」？** → `games/{code}.yml`
4. **所有游戏都需要的？** → 才进 `backend/core`

### 3. 反例（现存技术债，做插件时顺带修）

| 文件 | 问题 | 正确做法 |
|---|---|---|
| `games/minecraft.yml` | 含完整 `docker.image/env/volumes/healthCheck` + `linuxgsm` 节 | 迁进 `plugin-minecraft` 的 compose 模板；yml 只留元数据 |
| `games/mcb.yml` | 同上，且端口全错（基岩版是 UDP 19132、无 RCON） | 同上，或直接下线（一期不做基岩版） |
| `plugin-stardew` | ✅ **正确范式**：全在 `StardewDeployConfig`（187 行） | 新插件照抄 |

### 4. 标准交付清单（每款新游戏）

- [ ] `games/{code}.yml`：仅元数据 + 端口
- [ ] `plugin.properties`：`plugin.id` / `plugin.class` / `plugin.version` / `plugin.gameCode` / `plugin.basePackage`
- [ ] `{Game}Plugin`（PF4J 入口，仅生命周期日志）
- [ ] `{Game}Extension`：`getGameCode` / `getMenus` / `getDeployConfigs`
- [ ] `{Game}DeployConfig`：composeTemplate + variables
- [ ] 通信客户端 Service（按游戏选 RCON / tmux / HTTP / JDBC）
- [ ] Controller，路径前缀 `/api/plugin/{gameCode}/`
- [ ] `@ExtensionModel` 持久化（需要时）
- [ ] `frontend/` Wujie 子应用，路由 path 与 `getMenus()` **严格对齐**
- [ ] 主仓库 `frontend/e2e/plugins/{gameCode}/` E2E 用例包
- [ ] `docs/plugins.md` + `docs/plugins-capability-matrix.md` 登记

---

## 第二部分：龙之谷选项一落地方案

### 5. 前提已具备（实测）

`F:\game\dn\50\wine-docker\` 下**已有一套可运行的 compose 栈**，这是本方案的基础：

| 组成 | 事实 |
|---|---|
| `docker-compose.yml` | 4 个服务：`db`(MSSQL 2019)、`world-lower`(一次性降版任务)、`dndb`(Wine 运行 7 服 + smex 面板) |
| 镜像 | `dndb` 是**自构建镜像**（`Dockerfile.runtime-msodbc`），非公共镜像 |
| 端口 | 玩家侧 `14300` / `14302` / `14400` / `14500` + UDP `15100-15104`；管理面板 `18650` 仅 loopback |
| 健康检查 | `db` 检查 5 个 DN 库 ONLINE；`dndb` 检查 `26000` 监听 |
| 变量 | `.env` 4 个：`SA_PASSWORD` / `DN_DB_USER` / `DN_DB_PASSWORD` / `SMEX_MEM_LIMIT` |
| 数据 | `database/*.bak` 5 个库备份（共约 88 MB）作为初始化输入 |
| 服务端文件 | `server/`（Config/System/Info + 二进制）作为只读输入 |
| 内存口径 | `mem_limit 4608m` / `memswap_limit 10240m` / `cpus 4`（已在真机验证） |

### 6. 与平台模型的映射

| 平台概念 | 龙之谷对应 | 说明 |
|---|---|---|
| `deployType` | `docker-compose` | **零改动** |
| `composeTemplate` | 上述 `docker-compose.yml` 参数化 | 由插件声明 |
| `variables` | `SA_PASSWORD` / `DN_DB_USER` / `DN_DB_PASSWORD` / `SMEX_MEM_LIMIT` + 镜像 tag | 向导表单直接生成 |
| `defaultPorts` | `game:14300` / `village:14400` / `gameUdp:15100` / `panel:18650` | `games/dn.yml` |
| 实例启停 | 平台内置 compose 适配器 | `docker compose up -d` / `down` |
| 实例日志 | `InstanceFileService` 读 `world-case-logs` 卷 / `docker logs` | 平台能力 |
| DB 连接档案 | 插件自管 `DbProfileSpec`（复刻 dnf-tw） | `dbHost=db`, `dbPort=1433`（**容器内网**，不是 33578） |
| 在线人数 | `InstanceInfoProvider` | 从 smex 面板 `/api/state` 或 `GMServerState` |

### 7. 关键差异（照抄 dnf-tw 会踩的坑）

| # | 坑 | 正确做法 |
|---|---|---|
| D1 | dnf-tw 的 `dbHost` 默认 `127.0.0.1` / `dbPort` 默认 `3306` | 龙之谷：`dbHost=db`（**compose 服务名**）、`dbPort=1433`（**容器内网端口**，33578/33579 是宿主机映射，插件跑在宿主侧连 33579） |
| D2 | MySQL 分页语法 | MSSQL 用 `OFFSET..FETCH`，驱动换 `mssql-jdbc` |
| D3 | 直改库绕过业务逻辑 | 只用存储过程（`__NX__CreateAccount` / `P_ModCashBalance` / `P_SendDOLISMail` / `P_AddRestraint`），禁止直接 INSERT/UPDATE 业务表 |
| D4 | 外部卷（`external: true`） | 平台生成的 compose 不能依赖预建 external volume，需改成**命名卷**或绑定挂载，由平台首次部署时创建 |
| D5 | 自构建镜像 | `dndb` 镜像需**预先构建并推送到可达仓库**，或平台支持「构建上下文随插件分发」 |
| D6 | 数据初始化 | `db-init.sh` 依赖 `database/*.bak`（约 88 MB），需随插件资源下发或从云盘拉取 |

### 8. D4 / D5 / D6 是真正的难点（必须在开发前定）

这三个决定了「龙之谷插件能不能一键部署」，也是它与 stardew（纯公共镜像）的本质区别：

| 项 | 选项 A | 选项 B | 推荐 |
|---|---|---|---|
| **自建镜像** | 平台支持「随插件打包 Dockerfile + 构建上下文」 | 预先推送到私有仓库，模板只引用 tag | **B**（平台零改动，符合「部署方式固定」的定位） |
| **大数据初始化** | 随插件 JAR 分发（88 MB 偏大） | `CloudDriveService` 从云盘拉取 | **B**（已有 ADR-0024 能力） |
| **external 卷** | 改用命名卷（`dn-mssql` 等），平台首次部署自动创建 | 保持 external，部署前手工 `docker volume create` | **A**（去掉手工步骤，否则不算一键部署） |

> 若三项都选推荐项：**平台层零改动的目标成立**，代价是首次部署需要联网拉约 88 MB 数据库备份 + 一个预构建镜像。

---

## 第三部分：四款游戏的执行顺序（更新）

| 顺序 | 插件 | 平台改动 | 理由 |
|---|---|---|---|
| 1 | **我的世界** | 修 `minecraft.yml`/`mcb.yml` 技术债 | 唯一能吃宿主 RCON；生态最成熟；最快验证 SOP |
| 2 | **FreeKill** | 无 | compose + `tty/stdin_open` + UDP 端口；复用 DST 的 tmux 思路 |
| 3 | **FiveM** | 无 | compose 用 `spritsail/fivem`（必须 `tty: true`）；控制通道要自建 bridge resource |
| 4 | **龙之谷** | 无（前提：§8 三项按推荐解决） | 最重：自建镜像 + 88 MB 数据 + MSSQL 存储过程族 |

---

## 第四部分：待办与风险

### 9. 立即可做的

1. 写「新增游戏 SOP」为正式文档（`docs/plugin-development/`），把三层边界固化下来
2. 打开工程：我的世界插件骨架 + `minecraft.yml` 技术债迁移

### 10. 未决风险

| # | 风险 | 影响 |
|---|---|---|
| R1 | 龙之谷 `dndb` 自建镜像的构建可复现性 | 若换主机失败，一键部署不成立 |
| R2 | 88 MB 数据库备份的分发渠道 | 云盘账号依赖 |
| R3 | 龙之谷「在线/踢人」通道仍未确认（前调研 R1） | 该功能可能只能降级为「封禁 + 下次登录拦截」 |
| R4 | MSSQL SA 口令在 `.env` 明文 | 需走平台敏感字段加密 |

---

## 附：证据索引

| 文件 | 内容 |
|---|---|
| `F:\game\dn\50\wine-docker\docker-compose.yml` | 4 服务编排、端口、健康检查、资源限制 |
| `F:\game\dn\50\wine-docker\.env` | 4 个变量键 |
| `F:\game\dn\50\wine-docker\database\*.bak` | 5 个库备份，约 88 MB |
| `F:\game\dn\50\wine-docker\server\` | 服务端文件（Config/System/Info） |
| `plugin-stardew/.../deploy/StardewDeployConfig.java` | 插件声明 compose 模板的正确范式 |
| `plugin-dnf-tw/.../extension/DbProfileSpec.java` | 可复刻的 DB 连接档案模型 |