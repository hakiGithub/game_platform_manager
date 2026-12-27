# FourM / FiveM（GTA V 多人私服）游戏侧调研

> 调研对象：`plugin-fivem` 插件的前置事实核查
> 访问日期：**2026-12-24**
> 证据分级：`[确认]` = 有官方文档或 GitHub 源码可直接验证；`[推测]` = 基于已确认事实的合理推断，未获直接证据；`[未查到]` = 找不到可靠来源。
> 源码引用均指向 `citizenfx/fivem`（FXServer 本体）与 `citizenfx/txAdmin`（官方面板）的 `master` 分支。

---

## 0. 结论摘要

**一句话结论：FiveM 不能复用宿主的 `RconService`；推荐以「外部 txAdmin HTTP/WebSocket 会话」为主通道 + 「自建 bridge resource 的 `SetHttpHandler` REST」为控制通道 + 「`/dynamic.json` 公开端点」为轻量仪表盘数据源。**

必须立刻纠正的三个前提：

1. **RCON 不可用（确定结论）。** FXServer 的 RCON **不是** Source RCON。官方文档明写 *"FXServer RCon uses UDP"*；源码中它是一个 **Quake3/GoldSrc "out-of-band" UDP 包处理器**：报文 = `0xFFFFFFFF` + 处理器键名 `rcon` + 空格 + `密码 命令`，无鉴权握手、无请求 ID、无应答帧封装。这与宿主 `RconService` 实现的 Source RCON（TCP + 4 字节 size/id/type 包头 + 两个 null 字节）**在传输层（UDP vs TCP）和报文格式上都不兼容**。→ 直接复用 = 不可行，需在插件里另写 UDP 客户端。`[确认]`
2. **LinuxGSM 实际上支持 FiveM。** 任务书说「LinuxGSM 没有 FiveM 支持」，但 LinuxGSM 主库 `lgsm/data/serverlist.csv` 中存在 `fivem,fivemserver,FiveM,ubuntu-26.04` 一行，`config-lgsm/fivemserver/_default.cfg` 也完整存在（`startparameters="+exec ${servercfg}"`）。所以 `linuxgsm` / `linuxgsm-docker` 部署方式**可能可用**，需要重新评估。`[确认]`
3. **txAdmin 没有官方 REST API。** 它只有 `POST /auth/password`（换 **session cookie + CSRF token**，不是 JWT）+ 一组内部 `/api` 风格路由；**唯一的 token 化官方端点**是 `/host/status`（供应商用，走 `TXHOST_API_TOKEN` + `x-txadmin-envtoken` 头），且**只返回状态**，不能执行命令。`[确认]`

推荐的分层通道：

| 层 | 通道 | 用途 |
|---|---|---|
| L0 只读仪表盘 | 游戏端口 TCP `GET /dynamic.json`、`/info.json` | 在线人数、hostname、已启动 resource 列表。**无需鉴权、无需改动服务器**，`InstanceInfoProvider` 就用它 |
| L1 控制台 | 自建 bridge resource 的 `SetHttpHandler` REST（Bearer/共享密钥） | 执行任意控制台命令、踢人、资源启停、读日志尾部、在线玩家 |
| L2 管理台镜像 | txAdmin 会话（`/auth/password` → cookie + CSRF → `/fxserver/commands`、`/player/*`、`/history/*`、socket.io） | 复用 txAdmin 已有的封禁库、历史、调度、玩家库（`playersDB.json`） |
| L3 文件层 | 宿主 `InstanceFileService` | `server.cfg`、`resources/`、`txData/`、日志、备份 |

**明确不做的事**：不要在插件里实现 UDP RCON 作为主通道（明文密码走公网 UDP、无审计、无账号、等同于 console 最高权限）；如需兼容「无 txAdmin、无自建 resource」的老服务器，可作为**降级兜底**实现。

**三个最大技术风险**：① RCON 完全不兼容，宿主的控制台能力（审计、连接池、端点解析）一分复用不了；② txAdmin 无稳定公开 API，其内部路由/socket.io 随时可能变（版本升级即 breaking）；③ `sv_playersToken` 的引入说明官方在**主动收紧** HTTP 端点的玩家标识符暴露，`/players.json` 已默认脱敏为假数据。

---

## 1. 部署形态

### 1.1 官方支持的部署方式

| 方式 | 说明 | 可维护性 | 证据 |
|---|---|---|---|
| **FXServer 原生二进制（Windows）** | 下载 `server.7z` 解压；`FXServer.exe +exec server.cfg`。二进制约 100MB+ | 官方**首选**，官方明写 Linux 版只是"courtesy port" | [docs: Setting up a Vanilla FXServer](https://docs.fivem.net/docs/server-manual/setting-up-a-server-vanilla/) `[确认]` |
| **FXServer 原生二进制（Linux）** | 下载 `fx.tar.xz`，`tar xf`；`bash run.sh +exec server.cfg`；需 `xz`/`xz-utils` | 官方注：*"the Linux version of FXServer is only provided as a courtesy port"*，问题修复优先级低 | 同上 `[确认]` |
| **txAdmin（推荐给所有人）** | FXServer build > 2524 内置 txAdmin。**不带 `+exec` 参数启动**即进入 monitor 模式，txAdmin 成为父进程、拉子进程 FXServer | 官方推荐路径。但 **txAdmin 会接管生命周期**，外部只能通过 stdin/HTTP 间接控制（见 §2.3） | [docs: txAdmin](https://docs.fivem.net/docs/resources/txAdmin/) `[确认]` |
| **cfx-server-data 模板** | `git clone https://github.com/citizenfx/cfx-server-data`，提供默认 `server.cfg` 与 `resources/` | 官方基线模板 | [cfx-server-data](https://github.com/citizenfx/cfx-server-data) `[确认]` |
| **Docker：`spritsail/fivem`** | 社区最流行镜像（179 star）。`/config` 挂配置，`/txData` 挂 txAdmin 数据；环境变量 `LICENSE_KEY` / `RCON_PASSWORD` / `ENABLE_TXADMIN` / `NO_DEFAULT_CONFIG` / `NO_LICENSE_KEY` | 活跃维护（最后推送 2026-12-10）。**必须 `-t` 伪 TTY，否则启动即崩**。无 `latest-recommended` 标签，只有 `latest` 与具体 build 号 | [spritsail/fivem](https://github.com/spritsail/fivem) `[确认]` |
| **Docker：`itsxScrubz/fivem-docker`** | Alpine 基底、非 root、runtime-only；全部持久化数据在 `/data`；默认 server base = `/data/txData/server`；支持 bind mount 或 git 拉取 | 较新、设计更干净；生态小 | [itsxScrubz/fivem-docker](https://github.com/itsxScrubz/fivem-docker) `[确认]` |
| **LinuxGSM `fivemserver`** | 存在于 LinuxGSM 主库；`startparameters="+exec ${servercfg}"`；`serverlist.csv` 标注 `ubuntu-26.04` | 与平台现有 `linuxgsm` 部署器天然契合（若部署器按 games/*.yml 驱动则需补 yml） | [LinuxGSM serverlist.csv](https://github.com/GameServerManagers/LinuxGSM/blob/master/lgsm/data/serverlist.csv)、[fivemserver/_default.cfg](https://github.com/GameServerManagers/LinuxGSM/blob/master/lgsm/config-default/config-lgsm/fivemserver/_default.cfg) `[确认]` |
| **GSP 托管（ZapHosting 等）** | txAdmin 以 host-config 模式运行，`TXHOST_*` 环境变量注入配置，数据目录常为 `/home/container` | 平台无权限，只能"外部登记 + 连 txAdmin" | [txAdmin env-config](https://github.com/citizenfx/txAdmin/blob/master/docs/env-config.md) `[确认]` |

**对 GPM 的适配建议**：

- `docker` / `docker-compose` → 用 `spritsail/fivem` 或 `itsxScrubz/fivem-docker`（需支持 `tty: true`）。
- `linuxgsm` / `linuxgsm-docker` → **值得重新评估**（`[推测]` 以 `games/fivem.yml` 补元数据后可能直接复用现有部署器）。
- 「外部已存在服务器 + 手动登记」→ 必做。因为大量真实 FiveM 服是 GSP 托管的、或用 txAdmin 手动装的，平台无法纳管其进程。

### 1.2 目录结构

FXServer 把 **二进制（artifact）** 和 **数据（server-data）** 明确分开放置，这是它和 LinuxGSM/DST 类单目录结构最大的不同。

```
FXServer/                          # artifact 目录（二进制、可整体替换升级）
├── FXServer.exe | run.sh
├── citizen/
└── alpine/                        # Linux 版自带运行时

../txData/                         # txAdmin 数据（默认在 artifact 的父/上上级，见下）
├── admins.json                    # txAdmin 管理员账号 + 权限
└── default/                       # profile（默认名 default）
    ├── config.json                # txAdmin 自身设置（重启器、Discord bot、logger 配置…）
    ├── data/
    │   ├── playersDB.json         # ★ 玩家库：玩家、封禁、警告、白名单
    │   └── playersDB.backup.json
    └── logs/                      # txAdmin / fxserver / server 三类日志

server-data/                       # ★ 服务器数据目录（= txAdmin 的 "server data path"）
├── server.cfg                     # 主配置
├── resources/                     # ★ 资源目录，启动时扫描
│   ├── [system]/                  # 官方系统资源（chat、sessionmanager、mapmanager…）
│   ├── [local]/                   # 用户资源（按 [] 分类，仅命名约定）
│   └── <my_resource>/
│       └── fxmanifest.lua         # ★ 资源清单
├── cache/                         # 下载/构建缓存（可删）
└── logs/                          # FXServer 自身日志（若启用 logfile）
```

`[确认]` 依据：

- `txData` 默认路径：**Windows** `<fxserver_root>/../txData`；**Linux** `<fxserver_root>/../../../txData`（即 `run.sh` 所在目录的上一级）。变量 `TXHOST_DATA_PATH` 覆盖。见 [env-config.md#TXHOST_DATA_PATH](https://github.com/citizenfx/txAdmin/blob/master/docs/env-config.md) `[确认]`
- `playersDB.json` 路径在源码里写死为模板字符串：`this.dbPath = \`${txEnv.profilePath}/data/playersDB.json\``，备份路径 `${txEnv.profilePath}/data/playersDB.backup.json`。见 [core/modules/Database/instance.ts](https://github.com/citizenfx/txAdmin/blob/master/core/modules/Database/instance.ts) `[确认]`
- 日志：`txData/<profile>/logs/`，分 `admin` / `fxserver` / `server` 三类。见 [docs/logs.md](https://github.com/citizenfx/txAdmin/blob/master/docs/logs.md) `[确认]`
- `resources/` 由 `refresh` 命令重扫，"Rescans the _resources_ folder and loads all resource manifests"。见 [Server Commands #refresh](https://docs.fivem.net/docs/server-manual/server-commands/) `[确认]`

**玩家数据 / 资源清单分别落在哪**：

| 数据 | 位置 | 来源 |
|---|---|---|
| txAdmin 玩家库（玩家、封禁、警告、白名单、playtime） | `txData/<profile>/data/playersDB.json`（JSON 文件，**不是 MySQL**） | `[确认]` 源码 + [docs/logs.md](https://github.com/citizenfx/txAdmin/blob/master/docs/logs.md) 注 *"player warn/ban/whitelist actions are not just stored in the Admin Logs, but also on the players database"* |
| txAdmin 管理员与权限 | `txData/admins.json` | `[确认]` [docs/permissions.md](https://github.com/citizenfx/txAdmin/blob/master/docs/permissions.md) |
| 资源清单（有哪些资源） | 磁盘 `resources/*/fxmanifest.lua`；运行时由 `refresh` 扫描进内存 | `[确认]` |
| 已启动资源列表（运行时） | 无持久文件；`info.json` 的 `resources[]` 或 `txaReportResources` | `[确认]` 源码 |
| 游戏框架数据（ESX/QBCore） | **MySQL**，与 txData 无关 | `[确认]` 见 §4 |
| FXServer KVP 存储 | `serverdata:/` 下的 KVP 文件，名字由 `sv_kvsName` 定（默认 `default`） | `[确认]` [Server Commands #sv_kvsName](https://docs.fivem.net/docs/server-manual/server-commands/) |

### 1.3 官方 HTTP 接口 / 第三方可管理性

分两个独立的 web 服务，**不要混淆**：

| 服务 | 端口 | 用途 | 协议 |
|---|---|---|---|
| **FXServer 游戏 HTTP**（`HttpServerManager`） | 与游戏端口相同，默认 **30120**（TCP） | `/info.json`、`/dynamic.json`、`/players.json`、`/profileData.json`、各 resource 的 `SetHttpHandler` 路由 | 明文 HTTP，无 TLS（需前置反代） |
| **txAdmin 面板** | 默认 **40120**（TCP），`TXHOST_TXA_PORT` 可改，**不允许设为 30120** | 完整管理面板 web UI + 内部 API + socket.io | HTTP（可前置反代做 TLS） |

`[确认]` 依据：[env-config.md#TXHOST_TXA_PORT](https://github.com/citizenfx/txAdmin/blob/master/docs/env-config.md) 明写默认 `40120` 且 *"This variable cannot be `30120` to prevent user confusion"*。

> **txAdmin 是否有 REST API**：**没有正式的、面向第三方的 REST API**。详见 §2.3。

---

## 2. 通信路线

### 2.1 RCON —— 【确定结论：不是 Source RCON，无法复用宿主 `RconService`】

#### 2.1.1 官方文档

[Server Commands](https://docs.fivem.net/docs/server-manual/server-commands/) 的 `rcon_password` 条目原文只有一句：

> `rcon_password [password]` — Sets the RCon password, if unset then RCon will be disabled. **FXServer RCon uses UDP.**

`[确认]`

#### 2.1.2 源码：一个 UDP out-of-band 处理器

关键文件 [`code/components/citizen-server-impl/include/outofbandhandlers/RconOutOfBand.h`](https://github.com/citizenfx/fivem/blob/master/code/components/citizen-server-impl/include/outofbandhandlers/RconOutOfBand.h)：

```cpp
const int spacePos = dataView.find_first_of(" \n");
if (spacePos == 0 || spacePos == std::string::npos || spacePos + 1 >= dataView.size()) {
    // ignore packets that doesn't contain a command or password
    return;
}
const std::string_view passwordView = dataView.substr(0, spacePos);
const std::string_view commandView  = dataView.substr(spacePos);   // ← 注意带前导空格

if (server->GetRconPassword().empty()) { ... "print The server must set rcon_password ..." }
if (passwordView != server->GetRconPassword()) { ... "print Invalid password." }
...
se::ScopedPrincipal principalScope(se::Principal{"system.console"});
ctx->AddToBuffer(command);
ctx->ExecuteBuffer();
```

要点 `[确认]`：

- **无鉴权握手、无 session、无 request/response id**。密码**每个包内联发送**，格式 `密码 + 空格 + 命令`。
- 命令在 **`system.console` 主体**下执行 → **等同于服务器控制台最高权限**，绕过 ACE 权限。
- 应答是纯文本 `print <所有控制台输出拼接>`，**不是** Source RCON 的 `type=0` 响应体。
- 有速率限制：`RateLimiterDefaults{0.2, 5.0}`，鉴权成功后 `limiter->Reset(from)`。
- 源码把自己的日志通道标为 `rcon`（`console::Printf("rcon", "Rcon from %s\n%s\n", ...)`）。

#### 2.1.3 源码：传输层是 UDP，包前缀 `0xFFFFFFFF`

[`WithOutOfBand.h`](https://github.com/citizenfx/fivem/blob/master/code/components/citizen-server-impl/include/decorators/WithOutOfBand.h) 通过 `UdpInterceptor` / `AddRawInterceptor` 处理原始 UDP 数据：

```cpp
if (receivedDataLength >= 4 && *reinterpret_cast<const int*>(receivedData) == -1)
{
    const unsigned char* begin = receivedData + 4;      // 跳过 0xFFFFFFFF
    ...
    size_t keyEnd = sv.find_first_of(" \n");
    auto key  = HashRageString(sv.substr(0, keyEnd));   // 处理器名："rcon" / "getinfo" / "getstatus"
    auto data = sv.substr(std::min(keyEnd + 1, len));   // 键名之后的载荷
    ...
}
```

因此完整的一个 RCON 请求包是：

```
FF FF FF FF  "rcon"  <空格>  <密码> <空格> <命令>
```

（键名 `rcon` 之后用空格或 `\n` 分隔，载荷即 `密码 命令`——正好对上 `RconOutOfBand` 里 `find_first_of(" ")` 的解析。）

同一机制还承载 `getinfo`（见 [`GetInfoOutOfBand.h`](https://github.com/citizenfx/fivem/blob/master/code/components/citizen-server-impl/include/outofbandhandlers/GetInfoOutOfBand.h)，返回 `infoResponse\n\sv_maxclients\...\clients\...\challenge\...`）与 `getstatus`。

#### 2.1.4 与宿主 `RconService` 的兼容性判定

| 维度 | Source RCON（宿主 `RconService` 实现） | FXServer RCON |
|---|---|---|
| 传输层 | **TCP** | **UDP** |
| 包头 | 4B size + 4B id + 4B type + body + 2×0x00 | `FF FF FF FF` + `"rcon"` + `空格` + payload |
| 鉴权 | 先发 `type=3` 认证包，服务器回 `type=2` 挑战 | 密码内联在每个命令里，**无握手** |
| 请求 ID 关联 | 有（并发命令靠 id 配对） | **无** |
| 响应封装 | `type=0` RESPONSE_VALUE 帧 | 裸文本 `print ...` |
| 是否可复用 | — | **否** |

**结论 `[确认]`：宿主的 `RconService`（Source RCON / TCP）无法用于 FiveM，一行都不能复用。** 若一定要支持 RCON，必须在插件里写一个 UDP + 0xFFFFFFFF + `rcon` 键名的独立客户端（约 100~200 行）。

#### 2.1.5 参考客户端与可用性

- 社区标准 CLI 客户端是 **Icecon**，自述为 *"a Q3-compatible RCON client ... RCON over a Q3-compatible network protocol (UDP)"* —— 从侧面印证协议族为 Quake3 而非 Source。见 [icedream/icecon](https://github.com/icedream/icecon) `[确认]`
- 配置写法：`set rcon_password "xxx"`（**必须显式 `set`/`setr` 前缀**，直接写 `rcon_password xxx` 会被当成只读变量读取）。见 [Cfx 论坛讨论](https://forum.cfx.re/t/rcon/5306188) `[确认]`
- 端口 = **游戏端口（默认 30120/UDP）**，**不是独立 RCON 端口**。`[确认]`（源码里 RCon 无独立监听器，走 `UdpInterceptor`）

**安全评价 `[确认]`**：RCON 无账号、无权限范围、无审计，密码明文走公网 UDP；一条 `add_principal` 即可留下永久后门。多个安全指南建议在非自动化场景直接关闭。见 [FiveSecured: FiveM RCON](https://fivesecured.com/guides/fivem-rcon)、[SSDNodes 指南](https://www.ssdnodes.com/learn/lang/zh-hant/run-a-fivem-server-on-a-vps)。

### 2.2 FXServer 自带 HTTP 端点

全部挂在**游戏端口**（默认 30120 TCP），由 [`InfoHttpHandler.cpp`](https://github.com/citizenfx/fivem/blob/master/code/components/citizen-server-impl/src/InfoHttpHandler.cpp) 注册。`[确认]`

| 端点 | 鉴权 | 返回 | 备注 |
|---|---|---|---|
| `GET /info.json` | 无 | `{ server, enhancedHostSupport, resources: [已启动资源名], vars: {...}, enforceSteamAuth, version }` | 含所有 `ConVar_ServerInfo` 标记的变量。**有速率限制** `RateLimiterDefaults{4.0, 10.0}` |
| `GET /dynamic.json` | 无 | `{ hostname, gametype, mapname, clients, iv, sv_maxclients }` | ★ **最适合做仪表盘/在线人数的端点**。无速率限制（源码中未加 limiter） |
| `GET /players.json` | ⚠️ **实测默认脱敏** | 未带 token：`[{endpoint:"127.0.0.1", id:0, identifiers:[], name:"Player", ping:0}]`（每人在线一条假数据）；带正确 token：真实 `{endpoint, id, identifiers[], name, ping}` | ★ **重大变更**：`sv_exposePlayerIdentifiersInHttpEndpoint` 已废弃，改为 `sv_playersToken`。鉴权方式二选一：请求头 `X-Players-Token: <token>` 或 `?token=<token>`。无 token 时只脱敏、不报错 |
| `GET /profileData.json` | `?token=`（若配置了 `sv_profileDataToken`，否则放行） | 上次 profiler 采样 JSON | 附带 `Access-Control-Allow-Origin: *` |
| `GET /<resource>/<path>` | 由 resource 自定 | 由 resource 自定 | 各 resource 通过 `SetHttpHandler` 注册 |

关键源码（`/players.json`，InfoHttpHandler.cpp L382–406）：

```cpp
bool authorizedRequest = false;
if (const auto playersToken = request->GetHeader("X-Players-Token", "");
    !playersToken.empty() && server->GetPlayersToken() == playersToken) {
    authorizedRequest = true;
}
// 也支持 ?token=
if (auto token = searchParameters.get("token"); ... server->GetPlayersToken() == token.value()) {
    authorizedRequest = true;
}
if (authorizedRequest) { response->End(playerBlob); }
else                   { response->End(publicPlayerBlob); }   // ← 脱敏假数据
```

脱敏载荷构造（L439–446）：

```cpp
// Anonymized payload: served to every unauthenticated consumer
publicData.push_back(json::object({
    { "endpoint", "127.0.0.1" }, { "id", 0 },
    { "identifiers", json::array() }, { "name", "Player" }, { "ping", 0 }
}));
```

另外 `sv_requestParanoia`（0–3）可让所有 JSON 端点对浏览器类请求返回 `"Nope."`，level ≥2 会拦截带 `Upgrade-Insecure-Requests` 头的请求即所有浏览器访问。`[确认]`

> **未查到**：官方文档没有专门的端点参考页；以上字段全部由源码 `InfoHttpHandler.cpp` 得出（源码即事实来源），并可由 [Server Commands #sv_requestParanoia](https://docs.fivem.net/docs/server-manual/server-commands/) 中对该文件的行号引用交叉验证。

### 2.3 txAdmin 内部 API

#### 2.3.1 鉴权：session cookie + CSRF，**不是 JWT**

[`core/modules/WebServer/authLogic.ts`](https://github.com/citizenfx/txAdmin/blob/master/core/modules/WebServer/authLogic.ts) 显示会话结构：

```ts
const validPassSessAuthSchema = z.object({
    type: z.literal('password'),
    username: z.string(),
    csrfToken: z.string(),
    expiresAt: z.literal(false),
    password_hash: z.string(),
});
```

鉴权流程 `[确认]`：

1. `POST /auth/password`（body 含用户名/密码；**带强速率限制** `authLimiter`，按 IP 计数，超限锁 `limiterMinutes` 分钟）→ 服务端建立 **session**，返回 auth 数据（含 `csrfToken`）。
2. 后续请求靠 **session cookie** + `csrfToken` 鉴权；`apiAuthMw` / `webAuthMw` / `intercomAuthMw` / `hostAuthMw` 四种中间件。
3. 另有 **Cfx.re OAuth** 登录（`/auth/cfxre/redirect` → `/auth/cfxre/callback`）。
4. **没有** `Authorization: Bearer <jwt>` 这条路。`[确认]`——搜索全仓无 JWT 签发/校验逻辑。

> ⚠️ 这意味着插件若要自动化登录 txAdmin，必须模拟 cookie jar + 提取 CSRF token，**不是** 干净的 API 集成。第三方工具（如社区 `txadmin-mcp`）也是这么做的：*"This speaks the panel's own web API, the same one the React frontend uses: POST /auth/password ... returns a session c..."*。

#### 2.3.2 完整路由表（源码 `router.ts`）

来源：[`core/modules/WebServer/router.ts`](https://github.com/citizenfx/txAdmin/blob/master/core/modules/WebServer/router.ts) `[确认]`

| 路径 | 方法 | 中间件 | 能力 |
|---|---|---|---|
| `/auth/self` | GET | apiAuth | 当前登录态 |
| `/auth/password` | POST | authLimiter | 登录 |
| `/auth/logout` | POST | authLimiter | 登出 |
| `/auth/cfxre/redirect`、`/auth/cfxre/callback` | GET/POST | authLimiter | Cfx.re OAuth |
| **`/fxserver/controls`** | POST | apiAuth | ★ `action`: `start` / `stop` / `restart`（需 `control.server` 权限） |
| **`/fxserver/commands`** | POST | apiAuth | ★ `action`: `start_res` / `stop_res` / `restart_res` / `ensure_res` / `refresh_res` / `kick_all` / `admin_broadcast` |
| `/fxserver/schedule` | POST | apiAuth | 定时任务 |
| `/fxserver/downloadLog` | GET | webAuth | 下载日志 |
| **`/player/search`** | GET | apiAuth | ★ 玩家搜索 |
| **`/player/:action`** | POST | apiAuth | ★ `warn` / `ban` / `whitelist` / `kick` / `message` / `save_note` / `removeIds` |
| `/player/stats`、`/player`（modal） | GET | apiAuth | 玩家档案 |
| `/whitelist/:table`、`/whitelist/:table/:action` | GET/POST | apiAuth | 白名单 |
| `/history/stats`、`/history/search`、`/history/:action` | GET/POST | apiAuth | 操作历史 / 回滚 |
| **`/cfgEditor/save`** | POST | apiAuth | ★ 结构化保存 `server.cfg` |
| `/serverLog/partial` | GET | apiAuth | 服务器事件日志分页 |
| `/systemLog/:scope` | GET | apiAuth | 系统日志 |
| `/perfChartData/:thread` | GET | apiAuth | 性能图表 |
| `/advanced/run` | POST | apiAuth | ★ 高级命令（危险） |
| `/diagnostics/*`、`/masterActions/*`、`/settings/*`、`/deployer/*`、`/adminManager/*` | — | apiAuth/webAuth | 设置、部署器、管理员管理 |
| **`/host/status`** | GET | hostAuth | ★ **唯一 token 化端点**，见 §2.3.4 |
| `/intercom/:scope` | POST | intercomAuth | 服务器内 Lua resource ←→ txAdmin 内部通信（**非**第三方接口） |

#### 2.3.3 WebSocket（socket.io）

来源：[`core/modules/WebServer/webSocket.ts`](https://github.com/citizenfx/txAdmin/blob/master/core/modules/WebServer/webSocket.ts) `[确认]`

- 房间白名单：`const VALID_ROOMS = ['status', 'dashboard', 'liveconsole', 'serverlog', 'playerlist'] as const;`
- 连接方式：`?rooms=room1,room2` 查询参数；鉴权同 HTTP（session）。
- 事件与权限：

| 房间 | eventName | 权限 | 说明 |
|---|---|---|---|
| `liveconsole` | `consoleData` | `console.view`（写需 `console.write`） | ★ 控制台输出流 + 发命令（`commands.consoleCommand`） |
| `playerlist` | `playerlist` | 所有人 | 在线玩家实时列表 |
| `serverlog` | `logData` | `server.log.view` | 服务器事件日志流 |
| `status` | `status` | 所有人 | txAdmin + FXServer 状态 |
| `dashboard` | — | — | 仪表盘数据 |

- **重要限制 `[确认]`**：社区实现指出 txAdmin 的 socket.io **只支持 long-polling，不处理 websocket upgrade**——*"O txAdmin socket.io só responde por long-polling: o servidor HTTP ... roteia /socket.io para engine.handleRequest, e não trata upgrade de websocket."* 需要客户端强制 `transports: ['polling']`。这会使控制台串流的实时性/开销变差。

#### 2.3.4 `/host/status`（唯一的官方 token 端点）

[env-config.md#TXHOST_API_TOKEN](https://github.com/citizenfx/txAdmin/blob/master/docs/env-config.md) `[确认]`：

> `TXHOST_API_TOKEN` — Default: undefined. Options: `disabled` or `/^[A-Za-z0-9_-]{16,48}$/`. The token to be able to access the `/host/status` endpoint via the `x-txadmin-envtoken` HTTP header, or the `?envtoken=` URL parameter. If token is undefined: endpoint disabled & unavailable.

处理函数极简（[`core/routes/hostStatus.ts`](https://github.com/citizenfx/txAdmin/blob/master/core/routes/hostStatus.ts)）：

```ts
export default async function HostStatus(ctx: InitializedCtx) {
    return ctx.send(txManager.hostStatus);   // ← 只返回状态对象
};
```

**限定**：只能读状态，**不能执行命令**。`[确认]`

#### 2.3.5 txAdmin 如何真正驱动 FXServer（架构关键）

这点决定了"挂了 txAdmin 就绕不开它"：

```ts
// core/modules/FxRunner/index.ts
public sendRawCommand(command: string, author: string | typeof SYM_SYSTEM_AUTHOR) {
    ...
    const success = this.proc.stdin?.write(command + '\n');   // ★ 写子进程 stdin
    ...
}
```

`[确认]`：txAdmin 是 FXServer 的**父进程 monitor**，所有命令通过**子进程 stdin** 注入（`command + '\n'`）。它**完全不用 RCON**。

同一文件里 `delete this.proc.stdin.write('quit "host shutting down"\n')` 也证实了 stdin 通道。

### 2.4 自建 resource + HTTP/WebSocket 桥

这是**最可控**的路线。`[确认]` 依据 [`ext/native-decls/SetHttpHandler.md`](https://github.com/citizenfx/fivem/blob/master/ext/native-decls/SetHttpHandler.md)：

```
Sets the handler for HTTP requests made to the executing resource.
Example request URL: http://localhost:30120/http-test/ping
  → this request will be sent to the `http-test` resource with the `/ping` path.
```

请求对象 `{ address, headers, method, path, setDataHandler(), setCancelHandler() }`，响应对象 `{ writeHead(code, headers), write(data), send(data) }`。

配套原生：

| 原生 | 作用 | 证据 |
|---|---|---|
| `SetHttpHandler(handler)` | 暴露**入站** HTTP（挂在游戏端口 `/<resource>/...`） | [SetHttpHandler.md](https://github.com/citizenfx/fivem/blob/master/ext/native-decls/SetHttpHandler.md) `[确认]` |
| `PerformHttpRequest(url, cb, method, data, headers)` | **出站** HTTP（可推送事件到平台 webhook） | [docs: Lua server functions](https://docs.fivem.net/docs/scripting-reference/runtimes/lua/server-functions/) `[确认]` |
| `RegisterCommand(name, handler, restricted)` | 注册自定义控制台命令 | [Server Commands 首段](https://docs.fivem.net/docs/server-manual/server-commands/) `[确认]` |
| `ExecuteCommand(str)` | resource 内执行控制台命令（受 ACE 约束：需 `add_ace resource.<name> command.<cmd> allow`） | [ExecuteCommand.md](https://github.com/citizenfx/fivem/blob/master/ext/native-decls/ExecuteCommand.md) `[确认]` |
| `DropPlayer(src, reason)` | 踢人 | [DropPlayer.md](https://github.com/citizenfx/fivem/blob/master/ext/native-decls/DropPlayer.md) `[确认]` |
| `PrintStructuredTrace(json)` | 向 stdout 打印结构化 JSON，**可被父进程解析**（txAdmin 就用它传心跳） | `resource/sv_main.lua` L73-76 `[确认]` |
| `PerformHttpRequest` + `json.encode` | 见上 | `resource/sv_main.lua` L128-133 `[确认]` |

**txAdmin 自己就是这么做的**，可直接照抄其模式（[`resource/sv_main.lua`](https://github.com/citizenfx/txAdmin/blob/master/resource/sv_main.lua)）：

```lua
local function txaReportResources(source, args)
    local resources = {}
    local max = GetNumResources() - 1
    for i = 0, max do
        local resName = GetResourceByFindIndex(i)
        resources[#resources+1] = {
            name = resName,
            status = GetResourceState(resName),
            author = GetResourceMetadata(resName, 'author'),
            version = GetResourceMetadata(resName, 'version'),
            description = GetResourceMetadata(resName, 'description'),
            path = GetResourcePath(resName)
        }
    end
    PerformHttpRequest("http://"..TX_LUACOMHOST.."/intercom/resources", cb,
        'POST', json.encode({ txAdminToken = TX_LUACOMTOKEN, resources = resources }),
        {['Content-Type']='application/json'})
end
RegisterCommand("txaReportResources", txaReportResources, true)
```

以及资源生命周期事件上报（[`resource/sv_resources.lua`](https://github.com/citizenfx/txAdmin/blob/master/resource/sv_resources.lua)）：

```lua
local function reportResourceEvent(event, resource)
    PrintStructuredTrace(json.encode({ type='txAdminResourceEvent', event=event, resource=resource }))
end
AddEventHandler('onResourceStarting', function(r) reportResourceEvent('onResourceStarting', r) end)
AddEventHandler('onResourceStart',    function(r) reportResourceEvent('onResourceStart', r) end)
AddEventHandler('onResourceStop',     function(r) reportResourceEvent('onResourceStop', r) end)
```

**成本与风险评估 `[推测]`（基于上述确认事实）**：

| 项 | 评估 |
|---|---|
| 开发成本 | **低~中**。一个 `bridge` resource ≈ 300~600 行 Lua：`SetHttpHandler` 路由 + 共享密钥校验 + 命令白名单 + `GetPlayers()`/`GetPlayerIdentifiers()` + 日志尾部读取 |
| 部署成本 | **需要往服务器塞一个 resource 并 `ensure`** —— 这是唯一的"侵入"。可通过宿主的 `InstanceFileService` 自动写入 `resources/[gpm]/bridge/` 并在 `server.cfg` 追加 `ensure gpm_bridge` |
| 主要风险 | ① **`SetHttpHandler` 暴露在游戏公网端口上**，必须自建密钥鉴权（放 `set` 而非 `setr`，否则会复制到所有客户端 F8 控制台）；② 与服务器上已有资源的**路径冲突/命令名冲突**；③ 服务器的 `resource_advisories` 安全公告机制可能阻止启动（高危/严重漏洞 7~30 天后禁启）；④ 服务器所有者可能拒绝装载第三方 resource |
| 值得借鉴的现成资源 | `screenshot-basic`（截图）、`fivem-sockets`（Socket.IO 桥）、各类 `monitor` 资源 —— **未逐一核验其维护状态** `[未查到]` |

> **安全红线 `[确认]`**：`SetHttpHandler` 的 handler 自带 `request.address`，**但不能把 `address` 当鉴权依据**；共享密钥必须用 `set`（服务端专属）而非 `setr`（会复制到客户端）。见 [Secure-by-Default Checklist](https://cdn.jsdelivr.net/npm/fivem-resource-builder@1.1.1/templates/security.md)、[FiveSecured: SetHttpHandler 指南](https://fivesecured.com/guides/fivem-sethttphandler)。

### 2.5 stdin / 控制台串流（tmux 方案）

**可行，且是 DST 插件方案的原样移植。** `[确认]`

证据链：
1. FXServer 的控制台就是**标准输入/输出**：官方文档说命令可以"直接从服务器控制台界面"执行；启动方式就是 `FXServer.exe +exec server.cfg`（前台进程）。`[确认]`
2. **txAdmin 自己就是靠 stdin 驱动服务器**的（§2.3.5，`proc.stdin.write(command + '\n')`）。这直接证明 stdin 是**一等公民**的命令通道，不是 hack。`[确认]`
3. txAdmin 的 FXServer 控制台日志记录 *"everything that happens in the fxserver console (stdin, stdout, stderr). Any live console input is prefixed with `> `"* —— 明确 stdin 是命令入口。见 [docs/logs.md](https://github.com/citizenfx/txAdmin/blob/master/docs/logs.md) `[确认]`

**落地方式（两条）**：

| 场景 | 做法 | 备注 |
|---|---|---|
| 进程由 GPM 的 docker 部署器托管 | `docker attach` / `docker exec -i` 写 stdin（宿主已有 `/ws/docker/{hostId}/containers/{containerId}/attach` 与 `/exec` WebSocket） | ★ 平台已有能力，**零新增通道** |
| linuxgsm 部署 / 手动装的服务器 | tmux `send-keys` + `pipe-pane` 捕获输出（DST 插件同款） | 需服务器上有 tmux；linuxgsm 默认就带 tmux 支持 |

⚠️ **冲突警告 `[确认]`**：若服务器由 **txAdmin 托管**，服务器进程的 stdin 属于 **txAdmin**，不是你的 tmux/docker shell。此时往 tmux 里 `send-keys` **无效果**（没有前台 FXServer 进程）。→ 必须先探测"是不是 txAdmin 模式"，二选一。

`spritsail/fivem` 镜像强制 `-t` 伪 TTY（*"It is important that you use the pseudo-tty option otherwise the container will crash on startup"*），意味着容器 stdin 是 TTY，`docker attach` 可行。`[确认]`

### 2.6 通道对比表

| 通道 | 传输 / 协议 | 鉴权 | 能力覆盖 | 实现成本 | 复用宿主 `RconService`？ |
|---|---|---|---|---|---|
| **RCON** | **UDP**，`FF FF FF FF` + `rcon` + `密码 命令` | 单一口令，明文内联 | 全控制台（最高权限），但**无结构化应答** | 低（~200 行 UDP 客户端） | ❌ **完全不兼容** |
| **FXServer HTTP** `/dynamic.json` `/info.json` | TCP HTTP（游戏端口 30120） | 无（公开） | 只读：人数、hostname、已启动资源 | **极低** | ❌ 无关 |
| **FXServer HTTP** `/players.json` | 同上 | `X-Players-Token` / `?token=`，否则**脱敏** | 只读：在线玩家 + identifiers | 极低 | ❌ 无关 |
| **txAdmin HTTP API** | TCP HTTP（40120） | **session cookie + CSRF**（`/auth/password`） | 启停/重启、资源操作、踢全体、玩家 ban/warn/whitelist/kick、历史、cfg 编辑、日志 | **中~高**（要模拟登录、CSRF、cookie jar） | ❌ 无关 |
| **txAdmin `/host/status`** | TCP HTTP | `TXHOST_API_TOKEN` + `x-txadmin-envtoken` | **仅状态**，不能执行命令 | 极低 | ❌ 无关 |
| **txAdmin socket.io** | HTTP long-polling（**不支持 ws upgrade**） | session | 实时控制台流、玩家列表流、日志流 | 中 | ❌ 无关 |
| **txAdmin stdin** | 子进程管道（txAdmin 内部） | 无（进程内） | 全控制台 + `txaEvent` 结构化事件 | 平台**不可用**（只能通过 txAdmin API 间接） | ❌ 无关 |
| **自建 bridge resource `SetHttpHandler`** | TCP HTTP（游戏端口 30120） | **自建共享密钥**（`set` + 常数时间比较） | ★ 全部：命令、踢人、资源、玩家、日志 | **中**（bridge resource + 插件客户端） | ❌ 无关（但**能力对齐度最高**） |
| **自建 bridge resource 出站 `PerformHttpRequest`** | 出站 TCP HTTP | 自建（平台签发 webhook 密钥） | 事件推送到平台（玩家进/出、资源启停、控制台行） | 中 | ❌ 无关 |
| **stdin / tmux / docker attach** | 管道 | 无（主机权限即权限） | 全控制台 + 原始输出流 | **低**（平台已有 docker attach/exec WS） | ❌ 无关 |

**综合推荐（给插件的通道分层）**：

1. **`InstanceInfoProvider`（在线人数）** → `GET http://<host>:30120/dynamic.json` 的 `clients` 字段。零侵入、零鉴权，`[确认]` 可行。
2. **主控制台通道** → **自建 bridge resource 的 `SetHttpHandler`**。它能覆盖 §3 全部功能，且响应可结构化（自己定义 JSON）。规避 txAdmin API 的不稳定性。
3. **txAdmin 数据镜像（可选增强）** → 读 `txData/<profile>/data/playersDB.json`（经 `InstanceFileService`）。**只读**，用于展示 txAdmin 的封禁/历史，避免自己维护一套。
4. **降级兜底** → 若服务器既无 txAdmin 也无 bridge resource，则用 docker attach/stdin 或（老服）UDP RCON。

---

## 3. 功能落地清单

| 功能 | 通道 | 具体命令 / 接口 | 备注 |
|---|---|---|---|
| **在线玩家列表（人数）** | FXServer HTTP | `GET /dynamic.json` → `.clients` | 最简单，无需鉴权 `[确认]` |
| **在线玩家列表（含 identifiers）** | bridge resource **或** txAdmin | bridge: 自定义 `GET /<res>/players`，内部 `GetPlayers()` + `GetPlayerIdentifiers(src)`<br>txAdmin: `GET /player/search`、socket.io `playerlist` 房间 | `/players.json` 需 `sv_playersToken`，否则脱敏 `[确认]` |
| **玩家 identifier 类型** | — | `license:` / `steam:` / `discord:` / `fivem:` / `xbl:` / `live:` / `ip:` | `license:` 是主键。`steam:` 需 `set sv_enforceSteamAuth true`（2026-11 起 `steam_webApiKey` 已失效） `[确认]` |
| **踢人** | bridge / RCON / txAdmin | 原生 `DropPlayer(src, reason)`<br>控制台 `clientkick <id> <reason>`（需 **rconlog** resource）<br>txAdmin `POST /player/kick`、`POST /fxserver/commands` `kick_all` | `clientkick` 明确标注 "provided by the **rconlog** resource" `[确认]` |
| **封禁（原生）** | — | ⚠️ **FXServer 原生没有 `ban` 命令**。官方 Server Commands 页面**不存在** `ban`/`unban` 条目（已逐条核对全部 `### ` 标题） | `[确认]` 不存在。原生只能"踢"，封禁靠框架或 txAdmin |
| **封禁（txAdmin）** | txAdmin API | `POST /player/ban`（body 含 identifiers、reason、duration）→ 写入 `playersDB.json` 并通过 stdin `txaEvent` 让服务器踢出 | 封禁持久化在 `txData/<profile>/data/playersDB.json` `[确认]` |
| **封禁（QBCore）** | MySQL | `bans` 表：`name, license, discord, ip, reason, expire, bannedby` | `[确认]` 见 §4.1 |
| **封禁（ESX）** | MySQL / 资源 | ESX 官方 schema **无 bans 表**；需第三方 ban 资源 | `[确认]` es_extended.sql 只有 users/items/job_grades/jobs |
| **封禁持久化落点** | 文件 or MySQL | txAdmin → `playersDB.json`（JSON 文件，非 MySQL）<br>QBCore → `bans` 表 | `[确认]` |
| **重启 / 启停服务器** | txAdmin API（唯一途径） | `POST /fxserver/controls` `{action: "start"\|"stop"\|"restart"}` | ⚠️ 仅 txAdmin 托管时可做。docker 部署可直接 `docker restart` `[确认]` |
| **执行任意控制台命令** | bridge / stdin / RCON / txAdmin | bridge: 自定义 `POST /<res>/exec {cmd}`（白名单）<br>stdin: `echo "cmd" \| docker attach`<br>RCON: UDP 包<br>txAdmin: socket.io `liveconsole` → `consoleCommand`；或 `POST /advanced/run` | RCON 与 txAdmin 都是 `system.console` 最高权限 `[确认]` |
| **资源列表** | bridge / txAdmin / info.json | 原生 `GetNumResources()` + `GetResourceByFindIndex(i)` + `GetResourceState(name)`<br>txAdmin: 发 `txaReportResources` 命令，资源经 `POST /intercom/resources` 回报<br>`/info.json` → `.resources[]`（**仅已启动**） | txAdmin 的列表**不是 REST**，是"发命令 + 收回调" `[确认]` |
| **资源启动 / 停止 / 重启 / 刷新** | 控制台命令 | `start <name>`、`stop <name>`、`restart <name>`、`ensure <name>`（未启动则启动，已启动则重启）、`refresh`（重扫 `resources/`） | 均支持**分类名**如 `start [cars]`。txAdmin 对应 `/fxserver/commands` 的 `start_res`/`stop_res`/`restart_res`/`ensure_res`/`refresh_res` `[确认]` |
| **资源依赖声明** | `fxmanifest.lua` | `dependencies { 'ox_lib', 'oxmysql' }`（硬依赖）、`provide`、`client_script`/`server_script` | `[确认]` [Resource Manifest](https://docs.fivem.net/docs/scripting-reference/resource-manifest/) |
| **读 / 编辑 `server.cfg`** | 宿主 `InstanceFileService` 或 txAdmin | 文件读写：`server-data/server.cfg`<br>txAdmin: `POST /cfgEditor/save` | 注意 `set` / `setr` / `sets` 三种前缀语义不同：`setr` **会复制到所有客户端**，敏感项（`rcon_password`、`sv_licenseKey`）**必须用 `set`** `[确认]` |
| **敏感项识别** | — | `sv_licenseKey`、`rcon_password`、`sv_tebexSecret`、`steam_webApiKey`(已废弃) | 前端需脱敏展示 `[确认]` |
| **日志（控制台）** | 文件 / stdin 流 | `txData/<profile>/logs/` — `fxserver` 类（stdin+stdout+stderr，live input 前缀 `> `）；轮转 1d / maxFiles 7 / maxSize 5G | `[确认]` [docs/logs.md](https://github.com/citizenfx/txAdmin/blob/master/docs/logs.md) |
| **日志（服务器事件）** | 文件 | `txData/<profile>/logs/` — `server` 类：玩家进出、聊天、死亡、爆炸、菜单事件、命令；玩家格式 `[mutex#id] name`；轮转 1d / 7 / 10G | `[确认]` 同上 |
| **日志（管理员操作）** | 文件 | `txData/<profile>/logs/` — `admin` 类；7d 轮转，不限制大小/数量 | `[确认]` 同上 |
| **日志（无 txAdmin 时）** | 文件 | FXServer 自身 `logfile` 指令 / stdout 重定向；linuxgsm 脚本自带日志 | linuxgsm 的 `fivemserver` 有日志文件名约定 `[推测]`（未核验具体文件名） |
| **备份：必须包含** | 宿主 `InstanceArchiveImportService` | ① `txData/`（★ 含 `admins.json`、`playersDB.json`、`config.json`、`logs/`）<br>② `server-data/server.cfg`<br>③ `server-data/resources/`（体积最大）<br>④ MySQL 业务库（ESX/QBCore，**不在文件系统里**） | ⚠️ **txAdmin 自带的 "Master Actions → Backup Database" 只导出 `playersDB.json`，不含 `resources/`、`server.cfg`、MySQL** `[确认]` |
| **备份：可跳过** | — | `server-data/cache/`（可重建）、`txData/<profile>/logs/`（可选）、artifact 二进制（可重新下载） | `[推测]` cache 可删属常识性判断 |
| **玩家经济 / 物品** | MySQL（经 `SshTunnelService`） | ESX: `users.accounts`（JSON）<br>QBCore: `players.money`（JSON `{cash,bank}`）、`players.inventory`（JSON） | `[确认]` 见 §4 |
| **定时重启** | txAdmin `/fxserver/schedule` 或 ddos | 平台侧用 `ScheduledTaskHandler` + 控制台通道 | txAdmin 自带 scheduler 可复用展示 `[确认]` |

---

## 4. 数据与鉴权

### 4.1 默认玩家数据存储

**两套完全独立的玩家数据，不要混淆**：

| 数据 | 存储 | 结构 | 证据 |
|---|---|---|---|
| **txAdmin 玩家库**（txAdmin 自己的：玩家历史、封禁、警告、白名单、playtime） | `txData/<profile>/data/playersDB.json` — **JSON 文件，不是 MySQL** | 由 `core/modules/Database/databaseTypes.ts` 定义 | `[确认]` 源码 `instance.ts: this.dbPath = \`${txEnv.profilePath}/data/playersDB.json\`` |
| **游戏框架玩家数据**（角色、钱、物品、job） | **MySQL**（ESX / QBCore） | 见下 | `[确认]` |

> 官方 README 卖点明写：*"Self-contained player database with backup tool (**no MySQL required!**)"*。`[确认]`

### 4.2 ESX Legacy 表结构

来源：[esx_core `[core]/es_extended/es_extended.sql`](https://github.com/esx-framework/esx_core/blob/main/%5Bcore%5D/es_extended/es_extended.sql) `[确认]`

```sql
CREATE TABLE `users` (
    `identifier`  VARCHAR(60) NOT NULL,     -- PK, 形如 "char1:license:xxxx"
    `ssn`         VARCHAR(11) NOT NULL,     -- 唯一
    `accounts`    LONGTEXT NULL,            -- ★ JSON: {"money":1234,"bank":5678,"black_money":0}
    `group`       VARCHAR(50) NULL DEFAULT 'user',
    `inventory`   LONGTEXT NULL,            -- ★ JSON: [{"name":"bread","count":1},...]
    `job`         VARCHAR(20) NULL DEFAULT 'unemployed',
    `job_grade`   INT NULL DEFAULT 0,
    `loadout`     LONGTEXT NULL,
    `metadata`    LONGTEXT NULL,
    `position`    LONGTEXT NULL,
    PRIMARY KEY (`identifier`),
    UNIQUE KEY `unique_ssn` (`ssn`)
);

CREATE TABLE `items` ( `name` VARCHAR(50) PK, `label`, `weight`, `rare`, `can_remove` );
CREATE TABLE `jobs`  ( `name` VARCHAR(50) PK, `label` );
CREATE TABLE `job_grades` ( `id` AI PK, `job_name`, `grade`, `name`, `label`, `salary`, `skin_male`, `skin_female` );
```

要点 `[确认]`：
- **没有 `bans` 表**，封禁靠插件资源或 txAdmin。
- 钱在 `accounts` JSON 里，**不是独立列** → 改钱要读-改-写整个 JSON，**必须开事务且注意并发**。
- 物品在 `inventory` JSON 里（ESX Legacy 1.9+ 默认），部分服改用 `ox_inventory` 的外部表。
- **`ox_inventory` 会覆盖存储**：其 `shared.framework == 'esx'` 时用 `users` 表的 `identifier` 列 + 自己的 `ox_inventory` 表。`[确认]` 见 [ox_inventory modules/mysql/server.lua](https://github.com/communityox/ox_inventory/blob/main/modules/mysql/server.lua)

### 4.3 QBCore 表结构

来源：[qb-core `qbcore.sql`](https://github.com/qbcore-framework/qb-core/blob/main/qbcore.sql) `[确认]`

```sql
CREATE TABLE `players` (
  `id`          INT NOT NULL AUTO_INCREMENT,
  `citizenid`   VARCHAR(50) NOT NULL,   -- PK，形如 "ABC12345"
  `cid`         INT DEFAULT NULL,       -- 角色槽位号
  `license`     VARCHAR(255) NOT NULL,  -- ★ 关联 FiveM license
  `name`        VARCHAR(255) NOT NULL,
  `money`       TEXT NOT NULL,          -- ★ JSON: {"cash":0,"bank":0,"crypto":0}
  `charinfo`    TEXT DEFAULT NULL,      -- JSON: firstname/lastname/birthdate/gender/nationality
  `job`         TEXT NOT NULL,          -- JSON: {name,label,payment,onduty,grade:{...}}
  `gang`        TEXT DEFAULT NULL,
  `position`    TEXT NOT NULL,
  `metadata`    TEXT NOT NULL,
  `inventory`   LONGTEXT DEFAULT NULL,  -- ★ JSON
  `last_updated` TIMESTAMP ...,
  PRIMARY KEY (`citizenid`),
  KEY `license` (`license`)
);

CREATE TABLE `bans` (
  `id` INT AI PK, `name` VARCHAR(50), `license` VARCHAR(50), `discord` VARCHAR(50),
  `ip` VARCHAR(50), `reason` TEXT, `expire` INT, `bannedby` VARCHAR(255) DEFAULT 'LeBanhammer'
);

CREATE TABLE `player_contacts` ( `id`, `citizenid`, `name`, `number`, `iban` );
```

要点 `[确认]`：
- **有原生 `bans` 表**（与 ESX 不同）。`expire` 是 int（时间戳或时长，`[未查到]` 精确语义）。
- 钱/物品/工作**全是 JSON 文本列**，同上注意读-改-写并发。
- `citizenid` 是角色主键；`license` 是玩家主键（一个玩家可有多个角色）。**踢/封要按 `license` 关联，钱包要按 `citizenid` 操作**。

### 4.4 `sv_licenseKey` 的作用与泄露风险

**作用 `[确认]`**（[Server Commands #sv_licenseKey](https://docs.fivem.net/docs/server-manual/server-commands/)）：

> `sv_licenseKey [key]` — A string variable that sets the license key for this server. Get one at [portal.cfx.re](https://portal.cfx.re/login).

- 服务器向 Cfx.re **证明自己有权运行**；无 key 启动会报 `no license key was specified`。`[确认]`
- 格式：`cfxk_xxxxxxxxxxxxxxxxxxxxx_xxxxxx`（见 [env-config.md#TXHOST_DEFAULT_CFXKEY](https://github.com/citizenfx/txAdmin/blob/master/docs/env-config.md)）`[确认]`
- `sv_lan true` 时跳过 license 校验（LAN 专用，会同时导致玩家无 `license:` identifier）`[确认]`

**泄露风险 `[推测]`（基于上述机制推断，未见官方明文风险说明）**：

| 风险 | 说明 |
|---|---|
| 他人冒用你的 key 起服务器 | key 绑定 Cfx.re 账号，可被用于关联/污染你的服务器记录 |
| key 与账号绑定 | 泄露可能给出账号归属线索 |
| 大量真实服务器 key 存在 `server.cfg` 明文里 | 备份、截图、`server.cfg` 分享、工单附件都会顺手泄露 —— 与 `rcon_password` 同类问题 |

**必须的处理**：
- `sv_licenseKey` 用 `set`（**绝不用 `setr`** —— `setr` 会复制到每个客户端，玩家按 F8 就能读到）。`[确认]` 见 [convar 语义说明](https://docs.fivem.net/docs/server-manual/server-commands/) 与社区安全清单。
- 插件 UI 中**脱敏展示**（只显示前后各 6 字符），日志里打码。
- 备份文件加密存储，或在备份前自动打码。

**同类敏感项 `[确认]`**：`rcon_password`（RCON 口令）、`sv_tebexSecret`（Tebex 支付密钥）、`txAdmin-luaComToken`（txAdmin 内部令牌）。

---

## 5. 第三方参考

| 面板 / 工具 | 通信方式 | 可借鉴之处 |
|---|---|---|
| **txAdmin**（官方内置） | ① 自己作为 FXServer **父进程**，命令走 **stdin**<br>② 服务器内 `txa_*` resource 通过 `PerformHttpRequest` → `/intercom/*` 回报（token = `txAdmin-luaComToken`）<br>③ 前端 ↔ 后端 **socket.io**（5 个房间）<br>④ 外部只读 `/host/status`（`TXHOST_API_TOKEN`） | ★ **最有价值的参考**。它的三角架构（monitor 父进程 + 内嵌 resource + web frontend）正是我们要做的；`playersDB.json` 单文件库；logrotate 三分类日志；`txaReportResources` 的资源上报模式可直接抄成 bridge resource |
| **Icecon** | **Quake3-style UDP RCON**（`0xFFFFFFFF` + 密码 + 命令） | 证明 FXServer RCON 的真实协议族；可作为"若要支持 RCON"的协议参考实现 |
| **spritsail/fivem**（Docker） | 无（只是打包） | `LICENSE_KEY` / `RCON_PASSWORD` / `ENABLE_TXADMIN` / `NO_DEFAULT_CONFIG` 环境变量约定；`/config` + `/txData` 双卷；**强制 `-t`** |
| **itsxScrubz/fivem-docker** | 无（只是打包） | Alpine + 非 root；所有持久化在 `/data`；txAdmin host-config 模式要求 server content 位于 txData 下（`/data/txData/server`） |
| **txadmin-mcp / yafmcp / fivem-mcp-server**（社区） | txAdmin `POST /auth/password` → cookie + CSRF；socket.io `liveconsole`（**polling only**）；或 UDP RCON + `/getinfo`；或 tail 日志文件 | 证明"绕 txAdmin 内部 API"是**社区通行做法**，也印证其脆弱性（三个不同项目，三条不同路线）；yafmcp 明确指出 txAdmin socket.io **不支持 ws upgrade** |
| **Livvux/fivem-api**（非官方 API 文档） | — | 汇总了 `/info.json` `/players.json` `/dynamic.json` 的字段说明，与源码一致。**非官方**，仅作交叉参考（抓取时证书错误，未逐字核验）`[未核验]` |
| **ox_inventory / ox_lib / oxmysql**（overextended） | MySQL | 框架数据实际存储位置的权威参考（含 `ox_inventory` 覆盖 ESX 存储的细节） |
| **FiveSecured 系列指南** | 文档 | RCON 安全模型、`SetHttpHandler` 安全实践、`set`/`setr` 语义 —— 商业站但内容准确度较高 |
| **sxPanel / FiveM Server Tools / fivem-dashboard** | — | **未查到可靠的一手来源**（无官方仓库或文档可核验其通信方式）。不做结论。`[未查到]` |

**值得抄的交互（来自 txAdmin 源码）**：

1. **实时控制台**：socket.io 房间 + `cumulativeBuffer: true` 累积输出，新连接先拿 `getRecentBuffer()` 历史再增量推送（`liveconsole.ts`）。
2. **玩家列表房间对所有人开放**（`permission: true`），但写操作单独判权 —— 读宽写严。
3. **危险资源保护**：`/fxserver/commands` 显式拦截 `runcode` 资源的 start/stop/ensure，提示走 Live Console（`commands.ts` L32-39）。
4. **操作审计**：每次操作 `admin.logAction()` / `logCommand()` 双写（控制台 + admin log 文件）。
5. **玩家数据单文件 + 自动备份**：写库前 `copyFile` 到 `playersDB.backup.json`。
6. **资源列表懒加载模式**：发命令 → 等 1s 内回调 → 超时给可操作的排错提示（"确认服务器在线"、"不要超过 1000 个资源"、"确认没在 txAdmin 外跑"）。

---

## 6. 风险与未决问题

### 6.1 已确认的技术风险

| # | 风险 | 影响 | 缓解 |
|---|---|---|---|
| R1 | **RCON 与 Source RCON 完全不兼容**（UDP vs TCP、不同报文） | 宿主 `RconService` 的协议层/连接池/审计/端点解析**全部不可复用**；ADR-0016 的能力上提假设在 FiveM 上不成立 | 不把 RCON 当主通道；若需兜底，插件内自写 UDP 客户端并把命令执行走宿主的审计入口 |
| R2 | **txAdmin 无稳定公开 API**，内部路由/CSRF/socket.io 随版本变化 | 依赖它 = 随时被升级打破；且要模拟 cookie+CSRF，实现脏 | 主通道用自建 bridge resource；txAdmin 只做"只读镜像"（读 `playersDB.json`） |
| R3 | **`/players.json` 默认脱敏**（`sv_playersToken` 引入，`sv_exposePlayerIdentifiersInHttpEndpoint` 已废弃） | 老教程/老代码全部失效；未来可能进一步收紧 | 不依赖该端点取 identifiers；用 bridge resource 的 `GetPlayerIdentifiers` |
| R4 | **stdin 归属权冲突**：txAdmin 托管时 FXServer 的 stdin 属于 txAdmin | tmux/DST 式方案在 txAdmin 模式下**静默失效**（发了没反应） | 实例上探测 txAdmin 是否存在，二选一：txAdmin 模式走 API，否则走 stdin |
| R5 | **`SetHttpHandler` 暴露在公网游戏端口**，无 TLS | bridge resource 的密钥可被抓包；若用 `setr` 存密钥则对玩家完全公开 | 密钥用 `set`；常数时间比较；白名单 IP（平台出口 IP）；必要时前置反代 + TLS |
| R6 | **LinuxGSM 实际支持 FiveM**，与任务书前提相反 | 平台若按 games/*.yml 排除 FiveM，会白白丢掉最省事的部署路径 | 核实平台 LinuxGSM 部署器是否纯 yml 驱动，补 `fivem` 元数据 |
| R7 | **备份边界容易搞错**：txAdmin 的备份按钮**只导 `playersDB.json`**；MySQL 数据不在文件系统 | 用户以为"txAdmin 有备份"而丢档 | 插件备份必须显式覆盖：`txData/` + `server-data/` + MySQL dump |
| R8 | **钱/物品是 JSON 列**（ESX `accounts`/`inventory`，QB `money`/`inventory`） | 直接 `UPDATE ... SET accounts='...'` 会与游戏内并发写冲突、导致角色数据损坏 | 通过 `SshTunnelService` 连 MySQL，**事务内读-改-写**，或只读展示 + 引导用游戏内命令 |
| R9 | **Docker 镜像强制 `-t`** | 平台 docker 部署器若不带 TTY，容器**启动即崩** | 部署模板必须设置 `tty: true` |
| R10 | **FiveM for GTAV Enhanced 正在替换 Legacy** | 新引擎移除了 server debug GUI、`svgui`、`resource_advisories` 等；`endpoint_add_*` 只支持单端点；KVP 文件需迁移 | 插件需版本探测，按 Legacy / Enhanced 分支处理差异；见 [What's Changed in FiveM for GTAV Enhanced](https://docs.fivem.net/docs/developers/legacy-vs-enhanced/) |

### 6.2 未决问题（需要用户/架构拍板）

1. **控制通道选型**：走「自建 bridge resource（需往用户服务器塞 resource）」还是「纯 txAdmin API（不侵入但脆弱）」？前者能力强、需授权；后者零侵入、随时被升级打破。**需要产品决策。**
2. **是否要支持 UDP RCON 兜底**？（仅对既无 txAdmin、又不允许装 resource 的老服有意义；安全上不推荐）
3. **`linuxgsm` / `linuxgsm-docker` 是否要一并支持？**（LinuxGSM 确有 `fivemserver`；需确认平台部署器是否 yml 驱动）
4. **MySQL 直连的边界**：玩家钱包/物品只读展示，还是允许写？写入涉及 JSON 列并发风险与框架版本差异（ESX Legacy vs Infinity、QB vs qbx）。
5. **txData 的读写权限**：是否允许插件直接读写 `playersDB.json`（有破坏 txAdmin 数据完整性风险，尤其服务器运行中文件被内存态覆盖）？`[推测]` 建议**只读或仅在停服时写**。
6. **单实例多 profile**：txAdmin 的 `serverProfile` 机制允许一个 txData 下多个 profile，`admins.json` 会冲突（官方建议每个服务器独立 txData）。插件的数据模型是"一实例一 profile"还是"一实例多 profile"？
7. **Enhanced vs Legacy 双轨**：是否现在就要兼容 FiveM for GTAV Enhanced？

### 6.3 需要实证验证的点（`[推测]`，建议做一次真机验证）

- `docker attach` 对 `spritsail/fivem`（`-t` 模式）写 stdin 是否稳定、回显是否可用。
- txAdmin socket.io 的 polling-only 限制在 txAdmin v8 是否仍然成立。
- `GET /dynamic.json` 在实际部署下的限流表现（源码未加 limiter，但 `sv_requestParanoia≥2` 会拦浏览器请求）。
- linuxgsm 的 `fivemserver` 日志文件确切路径与命名。

---

## 7. 参考链接

> 全部于 **2026-12-24** 访问。

### 官方文档（docs.fivem.net）
- [Server Commands](https://docs.fivem.net/docs/server-manual/server-commands/) — `rcon_password`（明写 RCon uses UDP）、资源命令、`add_principal`、`sv_licenseKey`、`sv_lan`、`sv_requestParanoia`、`sv_enforceSteamAuth`
- [Setting up a Vanilla FXServer](https://docs.fivem.net/docs/server-manual/setting-up-a-server-vanilla/) — 二进制部署、artifact/server-data 分离、Linux "courtesy port"
- [txAdmin（Stock Resource）](https://docs.fivem.net/docs/resources/txAdmin/) — 内置 txAdmin、monitor 模式
- [Resource Manifest](https://docs.fivem.net/docs/scripting-reference/resource-manifest/) — `fxmanifest.lua`、`dependencies`
- [Server-Side Functions in Lua](https://docs.fivem.net/docs/scripting-reference/runtimes/lua/server-functions/) — `PerformHttpRequest`
- [What's Changed in FiveM for GTAV Enhanced](https://docs.fivem.net/docs/developers/legacy-vs-enhanced/) — Enhanced 与 Legacy 差异
- [Server Download](https://docs.fivem.net/docs/server-download/) — artifact 下载

### FXServer 源码（citizenfx/fivem）
- [`outofbandhandlers/RconOutOfBand.h`](https://github.com/citizenfx/fivem/blob/master/code/components/citizen-server-impl/include/outofbandhandlers/RconOutOfBand.h) — ★ RCON 报文解析（`密码 命令`、`system.console` 主体）
- [`decorators/WithOutOfBand.h`](https://github.com/citizenfx/fivem/blob/master/code/components/citizen-server-impl/include/decorators/WithOutOfBand.h) — ★ UDP + `0xFFFFFFFF` 前缀 + 处理器键名分发
- [`outofbandhandlers/GetInfoOutOfBand.h`](https://github.com/citizenfx/fivem/blob/master/code/components/citizen-server-impl/include/outofbandhandlers/GetInfoOutOfBand.h) — `getinfo` 应答格式
- [`citizen-server-impl/src/InfoHttpHandler.cpp`](https://github.com/citizenfx/fivem/blob/master/code/components/citizen-server-impl/src/InfoHttpHandler.cpp) — ★ `/info.json` `/dynamic.json` `/players.json` `/profileData.json` 全部实现与 `sv_playersToken` 脱敏逻辑
- [`ext/native-decls/SetHttpHandler.md`](https://github.com/citizenfx/fivem/blob/master/ext/native-decls/SetHttpHandler.md) — 入站 HTTP handler 契约
- [`ext/native-decls/DropPlayer.md`](https://github.com/citizenfx/fivem/blob/master/ext/native-decls/DropPlayer.md) — `DropPlayer`
- [`ext/native-decls/ExecuteCommand.md`](https://github.com/citizenfx/fivem/blob/master/ext/native-decls/ExecuteCommand.md) — `ExecuteCommand` 与 ACE 约束
- [fivem-docs: `server-commands.md` 源文件](https://github.com/citizenfx/fivem-docs/blob/master/content/docs/server-manual/server-commands.md) — 文档源码

### txAdmin 源码与文档（citizenfx/txAdmin）
- [`core/modules/WebServer/router.ts`](https://github.com/citizenfx/txAdmin/blob/master/core/modules/WebServer/router.ts) — ★ 完整路由表 + 四种鉴权中间件
- [`core/modules/WebServer/authLogic.ts`](https://github.com/citizenfx/txAdmin/blob/master/core/modules/WebServer/authLogic.ts) — ★ session + CSRF 结构（非 JWT）
- [`core/modules/WebServer/webSocket.ts`](https://github.com/citizenfx/txAdmin/blob/master/core/modules/WebServer/webSocket.ts) — socket.io 房间白名单与权限
- [`wsRooms/liveconsole.ts`](https://github.com/citizenfx/txAdmin/blob/master/core/modules/WebServer/wsRooms/liveconsole.ts)、[`wsRooms/playerlist.ts`](https://github.com/citizenfx/txAdmin/blob/master/core/modules/WebServer/wsRooms/playerlist.ts)、[`wsRooms/serverlog.ts`](https://github.com/citizenfx/txAdmin/blob/master/core/modules/WebServer/wsRooms/serverlog.ts)、[`wsRooms/status.ts`](https://github.com/citizenfx/txAdmin/blob/master/core/modules/WebServer/wsRooms/status.ts) — 各房间定义
- [`core/modules/FxRunner/index.ts`](https://github.com/citizenfx/txAdmin/blob/master/core/modules/FxRunner/index.ts) — ★ ★ **`proc.stdin.write(command + '\n')`**：txAdmin 用 stdin 驱动 FXServer 的铁证
- [`core/routes/fxserver/controls.ts`](https://github.com/citizenfx/txAdmin/blob/master/core/routes/fxserver/controls.ts) — start/stop/restart
- [`core/routes/fxserver/commands.ts`](https://github.com/citizenfx/txAdmin/blob/master/core/routes/fxserver/commands.ts) — 资源命令 + `kick_all` + `runcode` 保护
- [`core/routes/player/actions.ts`](https://github.com/citizenfx/txAdmin/blob/master/core/routes/player/actions.ts) — `save_note`/`warn`/`ban`/`whitelist`/`removeIds`/`message`/`kick`
- [`core/routes/resources.js`](https://github.com/citizenfx/txAdmin/blob/master/core/routes/resources.js) — ★ 资源列表 = `txaReportResources` + intercom 回调
- [`core/routes/hostStatus.ts`](https://github.com/citizenfx/txAdmin/blob/master/core/routes/hostStatus.ts) — `/host/status`（只读）
- [`core/routes/serverLogPartial.js`](https://github.com/citizenfx/txAdmin/blob/master/core/routes/serverLogPartial.js) — 日志分页（`dir=older/newer`）
- [`core/modules/Database/instance.ts`](https://github.com/citizenfx/txAdmin/blob/master/core/modules/Database/instance.ts) — ★ `playersDB.json` 路径
- [`core/modules/FxResources.ts`](https://github.com/citizenfx/txAdmin/blob/master/core/modules/FxResources.ts) — 资源启动时序知识库（含依赖失败场景）
- [`resource/sv_main.lua`](https://github.com/citizenfx/txAdmin/blob/master/resource/sv_main.lua) — ★ `txaReportResources` / `PrintStructuredTrace` / `PerformHttpRequest` 上报
- [`resource/sv_resources.lua`](https://github.com/citizenfx/txAdmin/blob/master/resource/sv_resources.lua) — ★ 资源生命周期事件上报（`PrintStructuredTrace`）
- [`docs/env-config.md`](https://github.com/citizenfx/txAdmin/blob/master/docs/env-config.md) — ★ `TXHOST_*` 全量变量（`TXHOST_DATA_PATH`、`TXHOST_TXA_PORT`=40120、`TXHOST_API_TOKEN`）
- [`docs/logs.md`](https://github.com/citizenfx/txAdmin/blob/master/docs/logs.md) — ★ 三类日志的路径/轮转/格式
- [`docs/permissions.md`](https://github.com/citizenfx/txAdmin/blob/master/docs/permissions.md) — 权限存 `txData/admins.json`
- [txAdmin README](https://github.com/citizenfx/txAdmin) — 功能总览

### 部署与镜像
- [spritsail/fivem](https://github.com/spritsail/fivem) / [Docker Hub](https://hub.docker.com/r/spritsail/fivem) — ★ `/config` `/txData` 卷、`LICENSE_KEY`/`RCON_PASSWORD`/`ENABLE_TXADMIN`、强制 `-t`
- [itsxScrubz/fivem-docker](https://github.com/itsxScrubz/fivem-docker) — Alpine、非 root、`/data` 布局
- [cfx-server-data](https://github.com/citizenfx/cfx-server-data) — 官方 server-data 模板
- [LinuxGSM `serverlist.csv`](https://github.com/GameServerManagers/LinuxGSM/blob/master/lgsm/data/serverlist.csv) — ★ 含 `fivem,fivemserver,FiveM,ubuntu-26.04`
- [LinuxGSM `fivemserver/_default.cfg`](https://github.com/GameServerManagers/LinuxGSM/blob/master/lgsm/config-default/config-lgsm/fivemserver/_default.cfg) — ★ `startparameters="+exec ${servercfg}"`

### 游戏框架 / 数据
- [esx_core `es_extended.sql`](https://github.com/esx-framework/esx_core/blob/main/%5Bcore%5D/es_extended/es_extended.sql) — ★ ESX `users` / `items` / `jobs` / `job_grades`
- [qb-core `qbcore.sql`](https://github.com/qbcore-framework/qb-core/blob/main/qbcore.sql) — ★ QB `players` / `bans` / `player_contacts`
- [QBCore Player Data 文档](https://qbcore.org/docs/qb-core/player-data) — `PlayerData` 结构（money/charinfo/job）
- [ox_inventory `modules/mysql/server.lua`](https://github.com/communityox/ox_inventory/blob/main/modules/mysql/server.lua) — 框架→表名映射（ESX `users`/`identifier`、QB `players`/`citizenid`）
- [QBCore Database Guide](https://qbcore.net/docs/database) — 表归属与迁移注意事项

### RCON / 安全 / 社区
- [icedream/icecon](https://github.com/icedream/icecon) — ★ "Q3-compatible RCON client ... RCON over a Q3-compatible network protocol (UDP)"
- [Cfx 论坛：RCON 无法连接](https://forum.cfx.re/t/rcon/5306188) — `set rcon_password` 前缀要求
- [FiveSecured: FiveM RCON](https://fivesecured.com/guides/fivem-rcon) — RCON 安全模型、明文/暴力破解/无审计
- [FiveSecured: SetHttpHandler 指南](https://fivesecured.com/guides/fivem-sethttphandler) — ★ 入站 HTTP 安全实践
- [FiveSecured: txAdmin 指南](https://fivesecured.com/guides/fivem-txadmin) — txAdmin 职责边界
- [fivem-resource-builder Secure-by-Default Checklist](https://cdn.jsdelivr.net/npm/fivem-resource-builder@1.1.1/templates/security.md) — ★ `set` vs `setr`、`SetHttpHandler` 安全清单
- [SSDNodes: 架设 FiveM 服务器](https://www.ssdnodes.com/learn/lang/zh-hant/run-a-fivem-server-on-a-vps) — 端口 30120 TCP+UDP、RCON 与游戏同端口
- [txadmin-mcp](https://www.npmjs.com/package/txadmin-mcp) — 社区：txAdmin 无官方 REST API，走 `/auth/password` + session
- [yafmcp](https://glama.ai/mcp/servers/mri-Qbox-Brasil/yafmcp/tree) — ★ 社区：txAdmin socket.io 仅 long-polling、不支持 ws upgrade
- [Livvux/fivem-api](https://github.com/Livvux/fivem-api) — 非官方端点汇总（与源码一致，仅交叉参考）
- [cfxnatives.dev: DropPlayer](https://cfxnatives.dev/natives/DROP_PLAYER) — 原生参考镜像

---

### 附：本文档中「推翻任务书前提」的三处更正（请特别留意）

1. **RCON**：任务书假设 FiveM 有标准 Source RCON → **实际是 UDP Quake3 风格，不兼容**。
2. **LinuxGSM**：任务书假设 LinuxGSM 无 FiveM、`games/*.yml` 里没有 → **LinuxGSM 主库确有 `fivemserver`**。
3. **txAdmin API**：任务书假设 txAdmin 有 REST API + JWT → **实际是内部路由 + session cookie + CSRF，唯一 token 端点 `/host/status` 只读**。
