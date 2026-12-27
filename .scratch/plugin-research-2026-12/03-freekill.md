# FreeKill（新月杀）调研报告

> 调研日期：2026-12-24
> 用途：为 GPM（GamePlatform）开发 `plugin-freekill` 插件提供事实依据
> 证据等级：`[确认]` = 已读到源码/官方文档原文；`[推测]` = 基于证据的合理推断，未直接验证

---

## 0. 结论摘要

### 这到底是个什么项目

**新月杀（FreeKill）是一款开源的三国杀，自称「最适合 DIY 的桌游框架」。** 它由 Qt + Lua 实现，核心价值在于：游戏规则是数据驱动的 Lua 脚本，玩家/服主可以自己写「拓展包（package）」来定义武将、技能、卡牌甚至整套新桌游规则（官方文档里就有用它的引擎做象棋的教程）。

项目在架构上**一分为二，且两边代码完全不同**：

| 角色 | 仓库 | 技术栈 | 说明 |
|---|---|---|---|
| **服务端（主流）** | `Qsgs-Fans/freekill-asio` | C++17 + libasio + Lua 子进程 | 「移除了 Qt 依赖的重构版」，**纯 CLI、无 GUI、只能跑 Linux** |
| 服务端（古法/旧版） | `Qsgs-Fans/FreeKill` 内含的 Qt 服务端 | Qt C++ | 仅支持单机局域网，官方明确说**不再推荐** |
| 客户端 | `Qsgs-Fans/FreeKill` | Qt C++ / QML | 玩家用的桌面客户端，跨平台 |

> 注意：`Qsgs-Fans/FreeKill` **既是客户端仓库，也内含旧版 Qt 服务端**。官方文档原话：「目前服务端主流选项是 `freekill-asio`，和 `FreeKill` 相比，它的体积更小……这是因为新的服务端是重构版本，而 FreeKill 是基于 Qt 的服务端（仅针对单机游戏提供有限支持），**双方不是同一套代码**」。因此 `plugin-freekill` **只应面向 `freekill-asio`**。`[确认]`

### 一段定论（给架构决策用）

**这是一个「比 DST 好带、但比 7DTD 差」的中间态项目，推荐走「UDP 查询 + 控制台 stdin + SQLite/文件」三件套混合路线，不要做协议客户端，也不建议自建 Lua 桥。**

关键判断依据：

1. **它有一个官方内建、无需鉴权、返回 JSON 的 UDP 查询端口**，就在 9527 端口上，一行 socket 就能拿到「在线人数 / 容量 / 版本下限 / 服务器描述 / 图标」。这是全项目**最划算**的接入点，`plugin-freekill` 的仪表盘在线人数几乎零成本。`[确认]`
2. **它有一个功能极全的控制台（GNU readline REPL，35 条命令）**，覆盖踢人、封禁（账号/IP/UUID）、禁言、白名单、广播、房间列表、拓展包增删启停升级、配置热重载、改密码。这个控制台**天然适配 tmux send-keys + capture-pane**，社区面板 `FreeKill-Web-Panel` 已经用这套方案完整验证过。`[确认]`
3. **它还有一个内建的 HTTP 管理 API，但极不成熟**：只有 2 个路由、**硬编码端口 9000（无法配置、不在 9527 上、Docker 镜像根本没映射）**、**无任何鉴权**、CORS 写死 `*`，且**只有 0.1.16 及以上版本才有**（2026-07-28 才提交）。可以作为 `lsroom` 的补充，但**不能作为主通道**。`[确认]`
4. **实时数据（玩家列表 / 房间明细）只能靠解析控制台文本或 HTTP `/api/lsroom`**，没有更好的办法。`[确认]`
5. **封禁 / 白名单 / 禁言的数据落在 SQLite**，理论上可以直连库读写，但**强烈不建议**——服务端把用户库常驻在内存事务里（`beginTransaction()`），外部写入会和它的连接锁打架，且绕过 `refreshMd5()` 会导致状态不一致。`[推测，基于 server.cpp 的 db 用法]`

**一句话**：实时小数据用 UDP，管理动作走 stdin/tmux，持久化数据只读走 SQLite + 文件，不要碰二进制协议。

---

## 1. 项目基本面

### 1.1 定位与形态

| 项目 | 结论 | 证据 |
|---|---|---|
| 中文名 / 英文名 | 新月杀 / FreeKill | 官方文档站标题「新月杀 文档」`[确认]` |
| 一句话定位 | 开源三国杀，「最适合 DIY 的桌游框架」 | 客户端仓库描述：`An open source board game engine, written in Qt and Lua.`（GitHub API `/repos/Qsgs-Fans/FreeKill`）`[确认]` |
| 服务端形态 | C++17 + libasio **单进程多线程**，游戏逻辑在 **Lua 子进程**里跑，两边用**改造版 JSON-RPC 2.0（线格式是 CBOR 不是 JSON）**通信 | 官方文档 `for-devs/asio/index.html`：「多线程的 FreeKill 服务端实现……基于 C++17 std 和 libasio 异步网络库……**项目规模一般，由大约 5000 行左右的 C++ 代码实现**……**并不依赖 Lua（不会链接到 Lua 库）**，而游戏逻辑是完全用 Lua 实现的。因此项目中采用**多进程 + RPC 管理 Lua VM（在子进程中运行）**」`[确认]` |
| 是否需要 GUI | **完全不需要**。`freekill-asio` 是纯 CLI 程序，启动后在终端里给一个 `fk-asio> ` 提示符 | README：「freekill-asio 是一个**移除了 Qt 依赖**的 freekill 服务端，力求不浪费服务器的性能」`[确认]`；`src/main.cpp` 无任何 GUI 初始化，`src/server/admin/shell.cpp:31` 定义 `prompt = "fk-asio> "` `[确认]` |
| 操作系统 | **只支持 Linux**（手动构建至少 Debian 13；静态版最低 Debian 7）。无 Windows/macOS 服务端 | README：「本服务端**只支持 Linux**，且手动构建运行至少需要 Debian13」；官方文档：「FreeKill 的服务器**必须使用 Linux 系统**搭建」`[确认]` |
| 许可证 | GPL-3.0-or-later | 源码文件头统一 `SPDX-License-Identifier: GPL-3.0-or-later`；README 有 LICENSE badge `[确认]` |
| 规模/活跃度 | 客户端仓库 1072 stars，最后 push 2026-12-22（非常活跃）；服务端最新 release **0.1.17（2026-08-30）** | GitHub API `/repos/Qsgs-Fans/FreeKill`、`/repos/Qsgs-Fans/freekill-asio/releases` `[确认]` |

### 1.2 三个仓库的关系（这是最容易搞混的地方）

```
Qsgs-Fans/FreeKill  ── 客户端（Qt C++ / QML），
                    └─ 内含旧版 Qt 服务端（仅单机局域网，官方不推荐）

Qsgs-Fans/freekill-asio ── 服务端（C++17 + libasio + Lua 子进程），
                        └─ 「重构版」，删掉了 Qt，纯 CLI，是当前主流服务端

拓展包（packages）在 Gitee，是独立的 git 仓库，由服务端 libgit2 直接 clone
  - https://gitee.com/organizations/qsgs-fans/projects
  - https://gitee.com/organizations/notify-ctrl/projects
```

两个组织页均实测可访问（HTTP 200）。`freekill-core` 与 `utility` 是**几乎所有拓展包的前置依赖**，必须安装，否则无法游玩。`[确认]`
证据：README「必须安装 freekill-core，否则无法游玩」；官方文档 `setup.html`：「为了让最基本的游戏运行起来，**必须安装 freekill-core 拓展包**，同时绝大部分新月杀拓展包还依赖 utility 包」。

### 1.3 版本对应关系

服务端与客户端**版本强绑定**，且是在握手阶段用 **semver 区间**硬校验的。`[确认]`

- 源码 `src/server/user/auth.cpp` 中 `AuthManager::checkVersion()`：客户端在 `Setup` 包里带上自己的版本号，服务端用 `semver::parse` + `range.contains(version)` 校验，不通过就下发 `ErrorDlg` 并断开，错误文案为
  `["server supports version %1, please update","0.5.22+"]` `[确认]`
- 服务端 UDP 查询返回的**第一个字段就是最低客户端版本要求**（当前 master 硬编码为 `"0.5.22+"`，见 `src/network/server_socket.cpp`）`[确认]`
- 已知对应关系（举例，非全量）：
  - 服务端 0.1.9 ↔ 客户端 0.5.19（CHANGELOG）
  - 服务端 0.1.16 ↔ 客户端 0.5.22（CHANGELOG：「提升客户端版本到0.5.22」）
  - 服务端 0.1.14 ↔ 客户端 0.5.20（社区镜像作者 B站公告，非官方 `[确认-非官方来源]`）
- **运维含义**：升级服务端后，**旧版客户端全部连不上**，玩家必须先升客户端。这是插件里必须显式提示的一条。

---

## 2. 架构与协议

### 2.1 进程与线程模型

`src/main.cpp` + `src/server/server.cpp` 的启动过程 `[确认]`：

```
main()
 ├─ initLogger()                      // spdlog：stdout(彩色) + freekill.log（30MB × 5 滚动）
 ├─ Server::instance().listen(io_ctx, tcp::endpoint(v6, port), udp::endpoint(v6, port))
 │    ├─ ServerSocket        → TCP acceptor + UDP receiver（同一个 port）
 │    ├─ heartbeat()         → 30s 定时器，给所有在线玩家发 Heartbeat，ttl 归零则踢
 │    ├─ Shell               → 独立线程，GNU readline 阻塞读 stdin（"fk-asio> "）
 │    ├─ AdminHttpServer     → 独立线程，boost::beast，**硬编码 tcp::v4():9000**
 │    └─ DbThread            → 异步 IO 线程，操作 ./server/game.db
 └─ io_ctx.run()
```

线程名（`pthread_setname_np`）：`MainThread` / `Shell` / `AdminHttp` / 各 `RoomThread`。官方文档称「FreeKill 服务端使用**至少两个线程**，所以推荐选择多核 CPU」`[确认]`。

### 2.2 端口清单

| 端口 | 协议 | 用途 | 可配置？ | 证据 |
|---|---|---|---|---|
| **9527** | **TCP** | 客户端登录、对局、心跳 | ✅ `-p/--port`，默认 9527 | `main.cpp` `struct cmdConfig { uint16_t port = 9527; }` `[确认]` |
| **9527** | **UDP** | 服务器列表探测、服务器详情查询 | ✅ 与 TCP 同端口（`-p` 同时影响两者） | `main.cpp` 传入 `udp::endpoint(v6, cfg.port)` `[确认]` |
| **9000** | TCP/HTTP | 内建 Admin API（`/api`、`/api/lsroom`） | ❌ **硬编码**，只能改源码重编译 | `server.cpp:110` `m_admin_http = std::make_unique<AdminHttpServer>(tcp::endpoint{tcp::v4(), 9000});` `[确认]` |

> ⚠️ **`-p` 的坑**：`main.cpp` 里如果 `-p` 传的值 <1024 或 >65535，**不会报错，而是随机选一个 1024–65535 之间的端口**（`std::rand()`）。参数校验是「静默降级」而不是失败。`[确认]`（`src/main.cpp:141-149`）插件做参数注入时必须自己在 UI 层拦住。

> ⚠️ **9000 端口是 IPv4、9527 是 IPv6（`tcp::v6()`）**。`tcp::endpoint(tcp::v6(), port)` 在 Linux 默认 `net.ipv6.bindv6only=0` 下同时接受 v4/v6，所以 9527 实际双栈可用；但 9000 是纯 v4。`[确认源码]`

### 2.3 TCP 报文格式（9527）

**不是「长度前缀 + JSON」，而是自定界的 CBOR 数组。** `[确认]`

- 编码：**CBOR**（`libcbor`）
- 结构：一个 **CBOR array**，长度**必须是 4 或 6**
  - `[requestId, type, command, data]`（4 元素）
  - `[requestId, type, command, data, timeout, timestamp]`（6 元素）
  - `requestId: int`、`type: int`、`command: bytes(string)`、`data: bytes(序列化后的二进制)`
- **没有长度前缀**：靠 `cbor_stream_decode` 边读边解析，自带边界。所以收到半个包会自动缓存等待（`ClientSocket::handleBuffer` 里的 `cborBuffer` 拼接逻辑）。
- `type` 是位标志：`Router::TYPE_NOTIFICATION | Router::SRC_SERVER | Router::DEST_CLIENT` 等，见 `server.cpp:175` 的 `sendEarlyPacket`。
- 证据：`src/network/client_socket.cpp:196-227` 的 `PacketBuilder::startArray`：
  ```cpp
  void startArray(size_t size) {
    pkt._len = size;
    valid_packet = true;
    if (size != 4 && size != 6) { valid_packet = false; }
  }
  ```
- 官方文档佐证：「RPC 方案使用了改造版的 json-rpc 2.0……**实际的数据传输使用 CBOR 编码格式而不是 JSON**」`[确认]`

**有无握手/加密？** `[确认]`
- **无 TLS、无加密、无密码学握手**。明文 TCP。
- 但**有应用层握手**：客户端连上后必须先发 `command == "Setup"` 的包，携带 `version` / `md5` / 用户名密码等（`auth.cpp` 的 `loadSetupData` → `checkVersion()` → `checkMd5()`）。注意源码 `#include <openssl/aes.h>` 和 `md5.h` 只用于**密码摘要**，不是信道加密。
- `md5` 是**拓展包清单摘要**（不是客户端文件摘要）：服务端把「已启用拓展包的 name+url+hash」编成 JSON 再转 CBOR，算成一个 md5（`Server::_refreshMd5()` → `calcFileMD5()`）。客户端 md5 对不上 → 服务端下发 `UpdatePackage` 让客户端去拉包。
- 有个包叫 `"hello"`（CHANGELOG v0.0.2 提到「Lua RPC 中收到 hello 消息之前」），属于 **C++↔Lua 子进程**之间的 RPC 握手，**不是客户端握手**。`[确认]`

### 2.4 UDP 查询协议（9527）★ 核心发现

`src/network/server_socket.cpp` 的 `udpListener()`：

```cpp
if (sv == "fkDetectServer") {
    // 局域网探测：回 "me"
    m_udp_socket.async_send_to(asio::const_buffer("me", 2), udp_remote_end, detached);
} else if (sv.starts_with("fkGetDetail,")) {
    auto json = nlohmann::json {
        "0.5.22+",                              // [0] 最低客户端版本要求
        conf.iconUrl,                           // [1] 服务器图标 URL
        conf.description,                       // [2] 服务器描述
        conf.capacity,                          // [3] 容量
        um.getPlayers().size(),                 // [4] 当前在线人数
        std::string(sv).substr(12)              // [5] 原样回显请求里逗号之后的部分
    }.dump();
    m_udp_socket.async_send_to(...);
}
```

`[确认]`

**用法**：向 `<host>:9527/UDP` 发送纯文本 `fkGetDetail,<任意字符串>`，收到一个 **JSON 数组**（6 个元素，顺序敏感）。

社区面板 `FreeKill-Web-Panel`（`src/utils.py:609 getServerInfo`）的实现就是照这个来的：
```python
sock.sendto(b'fkGetDetail,127.0.0.1', ('127.0.0.1', port))
data, _ = sock.recvfrom(10240)
return json.loads(data.decode())
```
`[确认]`

**这是插件最应该用的接口**：无鉴权、无状态、无副作用、成本≈0，能拿到在线人数和容量，正好喂 `InstanceInfoProvider`。

> ⚠️ 注意：`substr(12)` 是因为 `"fkGetDetail,"` 恰好 12 个字符，回显内容不影响功能，随便传。

### 2.5 控制台（Shell）机制

- 实现：`src/server/admin/shell.cpp`（1127 行），**GNU readline**，独立线程
- 主循环（`Shell::run()`）：
  ```cpp
  while (true) {
      char *bytes = readline(prompt);   // prompt = "fk-asio> "
      handleLine(bytes);
      if (done) break;
  }
  ```
  `[确认]`
- **支持 tab 补全**（命令名、包名、在线用户名、被封禁用户名）`[确认]`
- **支持 Ctrl+C**（不退出，提示 `(To exit, press Ctrl+D or type quit)`）；**Ctrl+D 或 `quit` 退出** `[确认]`
- **日志会清屏重绘**：`main.cpp` 注册了 `callback_sink`，每次打日志前 `shell.clearLine()`，打完 `shell.redisplay()`。这意味着**用 tmux capture-pane 抓屏时，会混入大量 ANSI 控制字符**——社区面板专门写了 `rmSpecialChar()` 过滤 `[?2004l` `[?2004h` `\x1b[K` `\x1b`。`[确认]`

**这是「能不能复用 DST 那种 tmux send-keys 方案」的关键答案：能，而且已被社区验证可行。** 详见 §3。

### 2.6 内建 Admin HTTP API（9000）

`src/server/admin/admin_http.cpp` + `admin_service.cpp` `[确认]`：

| 路由 | 能力 |
|---|---|
| `GET /api` | 返回 HTML 帮助页（`api_help.html`） |
| `GET /api/lsroom` | 列出所有房间（JSON 数组） |
| `GET /api/lsroom?id=<roomId>` | 单个房间详情（含玩家列表）；`id=0` 返回大厅玩家列表 |

响应格式（`AdminResult::toHttpResponse`）：
```json
{"success": true, "data": ...}
{"success": false, "error": "No such room."}
```

房间字段：`id, name, mode, started, password, playerCount`
玩家字段：`id, connId, screenName, state`

**严重的局限性**（都已在源码中确认）：
- ❌ **无任何鉴权**（整个 `session()` 里没有 token/header 检查）
- ❌ **CORS 写死 `Access-Control-Allow-Origin: *`** → 任意网页可跨域读取
- ❌ **端口 9000 硬编码**，`-p` 管不到
- ❌ **只有 2 个只读路由**，没有任何写操作
- ❌ **每个连接只处理一次请求就关闭**（`session()` 末尾无条件 `break;`），不支持 keep-alive
- ❌ **2026-07-28 才提交（commit `db1099eb` "feat: http server初步"）**，所以只存在于 **≥ 0.1.16** 的版本

> 「初步」二字是作者自己写的 commit message。README 的 TODO 也明说：「在线程安全的前提下，考虑引入（基于 asio 的）http 库实现某些 **restful API**」——说明这套 API 仍在早期。

### 2.7 状态持久化

**两个 SQLite 库**，官方文档 `data.html` 原话：「为了简化部署，服务端使用 Sqlite 作为数据库后端。涉及两个数据库文件：`server/users.db` 保存用户信息；`server/game.db` 仅供 Lua 使用，某些拓展用此保存额外的信息」。`[确认]`

另外还有**第三个库**：`packages/packages.db`（拓展包清单）。`[确认]`

#### `server/users.db`（`server/init.sql`）

| 表 | 字段 | 含义 |
|---|---|---|
| `userinfo` | id, name, password(CHAR64), salt(CHAR8), avatar, lastLoginIp, banned | 账号主表 |
| `banip` | ip | IP 黑名单 |
| `uuidinfo` | id, uuid | 账号↔设备码 |
| `banuuid` | uuid | 设备码黑名单 |
| `tempban` | uid, expireAt | 临时封禁（时间戳） |
| `tempmute` | uid, type(1=完全禁言), expireAt | 禁言 |
| `whitelist` | name | 白名单 |
| `usergameinfo` | id, registerTime, lastLoginTime, totalGameTime(秒) | 战绩/时长统计 |
| `friendinfo` | id1, id2, reltype(1=好友 2=黑名单) | 社交 |
| `runRate` | id, mode, run | 逃跑次数 |
| `pWinRate` | id, mode, role, win, lose, draw | 个人胜率 |
| `gWinRate` | general, mode, role, win, lose, draw | 武将胜率 |
| 视图 | `pWinRateView`, `gWinRateView` | 已算好 winRate 百分比 |

> 「日活/月活」**没有专门的表**，但 `usergameinfo.lastLoginTime` 可以算；`totalGameTime` 是累计时长。

#### `server/game.db`（`server/gamedb_init.sql`）

| 表 | 字段 |
|---|---|
| `gameSaves` | id, uid, mode, data(BLOB)，`UNIQUE(uid, mode)` — 按模式存档 |
| `globalSaves` | id, uid, key, data(BLOB)，`UNIQUE(uid, key)` — 全局/跨局存档 |

#### `packages/packages.db`（`packages/init.sql`）

```sql
CREATE TABLE IF NOT EXISTS packages (
  name VARCHAR(128), url VARCHAR(255), hash CHAR(40), enabled BOOLEAN
);
```

**没有录像（replay）表** —— 新月杀的录像功能由客户端负责，服务端不存。`[确认，基于 schema 全文]`

---

## 3. 通信路线（对比表）

### 3.1 总表

| # | 通道 | 鉴权 | 能力覆盖 | 实现成本 | **可行性评级** |
|---|---|---|---|---|---|
| 1 | **UDP `fkGetDetail` 查询（9527）** | **无**（完全开放） | 在线人数、容量、版本要求、描述、图标 | **极低**（一行 socket + JSON 解析） | ⭐⭐⭐⭐⭐ **高** |
| 2 | **控制台 stdin / tmux send-keys + capture-pane** | 无（靠宿主机进程权限） | **几乎全部管理动作**（踢/封/禁言/白名单/广播/房间/拓展包/热重载/改密/退出） | 中（要处理 readline 回显 + ANSI 转义 + 输出异步） | ⭐⭐⭐⭐⭐ **高** |
| 3 | **内建 HTTP `/api/lsroom`（9000）** | **无**（还是安全隐患） | 房间列表/房间明细/大厅玩家（结构化 JSON） | 低 | ⭐⭐⭐ **中**（受限于版本 ≥0.1.16 + 端口硬编码 + 不可写） |
| 4 | **日志文件解析（`freekill.log`）** | 文件权限 | 登录/登出事件流、崩溃栈、错误 | 低 | ⭐⭐⭐⭐ **高（只作补充）** |
| 5 | **直连 SQLite（只读）** | 文件权限 | 账号、封禁、白名单、胜率、存档、拓展包清单 | 低（只读）/ **高（写）** | ⭐⭐⭐ **中**（**只读可以，写不行**） |
| 6 | **自实现 CBOR 客户端协议** | 需模拟账号登录 | 理论全量 | **很高**（CBOR + 握手 + semver + md5 + 房间状态机） | ⭐ **低** |
| 7 | **自建 Lua 拓展包桥（暴露 HTTP）** | 自定 | 全量 | **高**（要改服务端 Lua 层 + 受 `refreshMd5` 约束 + 引号/姓名注入面） | ⭐⭐ **低-中** |
| 8 | **纯文件 + 进程**（启停/配置/备份/日志/包管理） | — | 覆盖约 70% 运维需求 | **低** | ⭐⭐⭐⭐⭐ **高（兜底，必做）** |

### 3.2 逐条说明

#### ① UDP `fkGetDetail` — 推荐作为实时数据主通道

- **能查什么**：`[minClientVersion, iconUrl, description, capacity, onlinePlayerCount, echo]`（JSON 数组）
- **优点**：官方内建、无鉴权、无副作用、开销可忽略；**Docker 场景下只要映射了 `9527/udp` 就能用**（但注意社区镜像的 `-p 9527:9527` **只映射了 TCP**，见 §6）
- **缺点**：**只有 1 个数字**（在线人数），没有玩家名单、没有房间列表
- **`InstanceInfoProvider` 用法**：直接映射为 `onlinePlayers` + `maxPlayers`（capacity），extras 里塞 `description / iconUrl / minClientVersion`
- **⚠️ 版本敏感**：返回数组**位置敏感且无字段名**，服务端加字段就会错位。建议解析时**只取前 5 个并做长度容错**，且把「当前客户端版本要求」当作可选信息。

#### ② 控制台 stdin / tmux send-keys — 推荐作为管理动作主通道

**这是 DST 方案的直接复用，且已被第三方完整验证。** 社区面板 `FreeKill-Web-Panel` 的做法（`src/utils.py`）`[确认]`：

```python
# 启动
tmux new -d -s "{name}" "cd {path}; ./freekill-asio -p {port} 2>&1 | tee ./fk-latest.log"

# 执行命令并抓输出
tmux send-keys -t {name} "{cmd}" Enter; sleep 0.1; tmux capture-pane -peS - -t {name}
```

或用 screen：
```python
screen -dmS "{name}" bash -c "cd {path}; ./freekill-asio -p {port} 2>&1 | tee ./fk-latest.log"
screen -S {name} -X stuff "{cmd}\n"
```

**退出**：`tmux send-keys -t {name} C-d`（发 Ctrl+D），或直接 `kill` 进程。

**为什么可行**：`Shell::run()` 就是阻塞的 `readline()` 循环，`readline()` 在非 TTY / 管道输入下也能工作（会退化为按行读取），而 tmux/screen 提供的是**真 pty**，所以一切正常。`[确认源码 + 社区实践]`

**必须处理的两个坑**：
1. **ANSI 转义与控制字符污染**：readline 会输出 `\x1b[?2004h/l`（bracketed paste）、`\x1b[K` 等；日志还会 `clearLine()` / `redisplay()`。必须剥掉再解析。
2. **输出是异步且混流的**：日志和命令输出都走同一个 spdlog stdout。抓 `lsplayer` 的结果时，要像社区面板那样**以命令回显为切分点**（`captured.rsplit('lsplayer\n', 1)[1]`），或者更稳的做法是**用文件偏移 + `tee` 落盘再增量读**。

**注意输出格式在版本间变过！** 社区面板（针对老版本）用正则 ` ([0-9]+) , "(.*)"` 匹配，但**当前 master 的 `lsroom` 输出格式是**：
```
{id}, {name} {mode:{mode}, running={started}, pw:{password}}
```
（`shell.cpp:143-145`，`spdlog::info("{}, {} {{mode:{}, running={}, pw:{}}}", ...)`）
`lsplayer` 输出是：`{screenName} {{id:{}, connId:{}, state:{}}}`（`shell.cpp:113-115`）
`[确认]` —— **插件解析器必须做版本容错，最好同时支持两种正则。**

> 🔒 安全提醒（这是 hook 点）：玩家名是**玩家自己注册的**，`shell.cpp` 的 `kick`/`msg` 把参数直接拼进命令。若插件把「玩家名」原样送到 stdin，**玩家名里含换行就能注入任意控制台命令**（例如注册名为 `x\nquit` 的账号 → 直接关服）。这是 **必须防的注入面**。`[确认：shell 侧无转义；需求侧必须自防]`

#### ③ 内建 HTTP `/api/lsroom` — 好，但别指望

- **优点**：唯一能拿到**结构化**房间+玩家数据的官方接口，免解析
- **致命限制**：
  - 端口 **9000 硬编码**（`server.cpp:110`），Docker 镜像 `EXPOSE 9527`，**默认根本没暴露**
  - **无鉴权 + CORS `*`** → 直接暴露到公网等于把玩家名单公开
  - **只有 0.1.16+ 有**（2026-07-28 commit）
  - 只读，**不能踢人/封禁**
- **结论**：**作为「锦上添花」的加速路径**——探测到 9000 可通就走结构化解析，否则回落到控制台解析。不要把它写死成必需依赖。
- 建议：插件**绝不主动把 9000 暴露到公网**；若要用，通过 `SshTunnelService` 打到本机再用。

#### ④ 日志解析 `freekill.log`

- **位置**：**工作目录**下的 `freekill.log`（相对路径，不是绝对路径！）`[确认]`
  `main.cpp:39` `auto logger_file = "freekill.log";`
- **滚动策略**：**单文件 30MB，最多 5 个备份**（含当前最多 6 个文件）`[确认]`
  `main.cpp:65` `rotating_file_sink_mt(logger_file, 1048576 * 30, 5)`，注释：「单个log文件最大30M 最多备份5个 算上当前log文件的话最多同时存在6个log」
  → **日志总量上限约 180MB**，备份时要注意排除或单独策略。
- **格式**（文件 sink，非彩色）：
  ```
  %C-%m-%d %H:%M:%S.%e %t[%L] %v
  ```
  例：`2026-12-24 02:11:02.123456 Shell[I] ...`
  stdout sink 带颜色、格式为 `\r%C-%m-%d %H:%M:%S.%e %t[%^%L%$] %v` `[确认]`
- **可解析的事件** `[确认]`：
  | 事件 | 正则 |
  |---|---|
  | 登录 | `(?P<name>[^/]+)\[/(?P<ip>[^\]]+)\] logged in \(uid=(?P<uid>\d+),connid=(?P<connid>\d+)\)` |
  | 登出 | `(?P<name>\S+) \((?P<connid>\d+)\) logged out` |
  | 断线 | `client (?P<ip>\S+) lost connection: (?P<reason>.*)` |
  | 重连 | `(?P<name>[^/]+)\[/(?P<ip>[^\]]+)\] reconnected \(uid=(?P<uid>\d+),connid=(?P<connid>\d+)\)` |
  | 封设备码 | `Refused banned UUID: (?P<uuid>\S+)` |
  | 临时封禁 | `Temp banned (?P<name>.+) for (?P<min>\d+) minute\(s\)\.` |
  | 启动 | `server is ready to listen on \[(?P<addr>[^\]]+)\]:(?P<port>\d+)` |
  | 版本不匹配 | `version mismatch` / `invalid setup string` |
  | **房间创建/加入** | ❌ **没有专门打日志** —— 需靠 `lsroom` 轮询 |

  > **重要缺失**：**房间创建/销毁、玩家进房退房没有日志事件**。想监控房间只能轮询 `lsroom`。`[确认，通读 shell.cpp/serverplayer.cpp 的 spdlog 调用]`

- **崩溃排查**：C++ 层崩溃（段错误）**不会写进 freekill.log**（spdlog 是用户态缓冲日志），只会出现在**进程的 stderr / 容器日志**，或由 systemd/docker 记录。`[确认]` 建议插件同时采集 `journalctl -u <unit>` 或 `docker logs`。
- 另有 `flist.txt`（拓展包文件 md5 清单，`calcFileMD5()` 生成）在工作目录，**不是日志**。`[确认]`

#### ⑤ 直连 SQLite

- **只读可行**：`users.db` / `packages.db` 表结构简单清楚，可以直接 `SELECT` 出账号、封禁、白名单、胜率、拓展包清单。
  - ⚠️ SQLite 在 WAL/回滚日志模式下可能有锁竞争，**建议以 `immutable=1` 或 `mode=ro` 打开并加超时重试**。`[推测]`
- **写操作强烈不建议** `[推测，基于源码证据]`：
  - 服务端对 `users.db` 有**长事务**（`Server::beginTransaction()` 用 `transaction_mutex` 包裹多条语句），外部写入容易 `SQLITE_BUSY`
  - 服务端的**内存缓存**（`UserManager` 的在线玩家、`PackMan` 的 `disabled_packs`、`m_summary`）**不会**因为你改了库而刷新
  - 拓展包改库后**必须**再调 `refreshMd5()` 才生效，否则客户端 md5 校验会一直失败
  - → **正确做法：改库要用控制台命令（`ban`/`whitelist add`/`enable`…），让服务端自己改库+刷缓存**

#### ⑥ 自实现 CBOR 客户端协议

**不推荐。** 成本/风险分析：
- 要实现：CBOR 编解码（Java 有 `jackson-dataformat-cbor`，不算难）
- **但真正难的是握手**：`Setup` 包需要正确的 `version`（还要落在 semver 区间内）、`md5`（要和服务端算的拓展包 md5 完全一致）、以及账号密码（要能注册/登录一个真实账号）
- 而且 **login 之后就是完整房间状态机**（房间、座位、准备、发牌……），要拿到「房间列表」还得先理解 `lobby` 语义
- **风险**：md5 算法是 C++ 里 `calcFileMD5()` 的黑盒拼接（`flist.txt` 格式 `path=md5;`），**任何一个字节差异就整个连不上**，且这个格式没有文档、会随版本变
- 你会为了「只读拉个房间列表」付出维护一个游戏客户端的代价 → **不划算**

#### ⑦ 自建 Lua 桥（注入自定义拓展包暴露 HTTP）

- **机制上可行**：FreeKill 的拓展包就是 git 仓库，`install <url>` 会 clone 到 `packages/`，里面有服务端 Lua（`server/` 目录）。官方有 `GameLogic` / `Room` / `ServerPlayer` 的 Lua API 文档。`[确认：官方 API 参考存在 server 模块]`
- **但成本与风险高** `[推测，需实测]`：
  1. **Lua 侧没有 HTTP 库** —— 要暴露 HTTP，Lua 得自己开 socket（`lua-socket` 已作为依赖安装，README 里 `apt install lua-socket`），或者写 C 扩展。**可行但很脏**
  2. **Lua 跑在子进程里**，是「一个 RoomThread 一个 Lua VM」，**大厅是天生的单点**
  3. **改 `packages/` 会触发 md5 变化** → **所有客户端会被要求重新同步拓展包**。一个「运维用的桥接包」会污染玩家侧的包清单，这几乎是不可接受的副作用。`[确认：refreshMd5 → 房间 isOutdated → 踢人]`
  4. 需要维护一个 fork 或独立仓库，跟着上游 Lua API 走 → 长期维护成本
- **结论**：**除非 UDP+控制台实在不够，否则不要走这条**。

#### ⑧ 纯文件 + 进程（兜底）

**能覆盖约 70% 的插件需求**，且**没有版本敏感性、没有注入面**：

| 需求 | 覆盖 |
|---|---|
| 启停/重启/崩溃自动拉起 | ✅ 完全 |
| 配置文件读写（容量/简介/MOTD/违禁词/白名单开关） | ✅ 完全（`freekill.server.config.json`） |
| 备份/恢复 | ✅ 完全 |
| 日志查看/下载 | ✅ 完全 |
| 拓展包文件管理（列表/删除目录/看 git 分支） | ✅ 大部分（增删启停走控制台更稳） |
| 版本更新 | ✅ 完全（下载 release 覆盖） |
| 在线人数 | ✅ 靠 UDP（这个也算"外部"但极轻） |
| 玩家列表/踢人/封禁 | ❌ 需要控制台 |
| 房间列表 | ❌ 需要控制台或 HTTP |

→ **结论：兜底方案足够撑起 MVP，但「玩家管理」必须有控制台通道。**

---

## 4. 功能落地清单

> 约定：**`[C]`** = 控制台命令，**`[U]`** = UDP 查询，**`[H]`** = HTTP `/api/lsroom`，**`[F]`** = 文件，**`[D]`** = SQLite 只读

| 功能 | 通道 | 具体接口 / 命令 | 备注 |
|---|---|---|---|
| **在线人数** | `[U]` | UDP 发 `fkGetDetail,x` → JSON 数组第 5 个元素 | **首选**，零成本。也可 `[C] lsplayer` 数行 |
| **容量上限** | `[U]`+`[F]` | UDP 第 4 个元素 / `config.capacity` | 两边都有，配置文件更权威 |
| **服务器描述/图标/版本要求** | `[U]` | UDP 第 2/3/1 个元素 | 用于仪表盘卡片 |
| **大厅/房间列表** | `[H]` 或 `[C]` | `GET /api/lsroom`（0.1.16+，端口 9000）<br>`lsroom` | HTTP 结构化优先；否则解析控制台 |
| **房间明细（含玩家）** | `[H]` 或 `[C]` | `GET /api/lsroom?id=<id>`<br>`lsroom <id>` | `id=0` = 大厅 |
| 房间字段 | `[H]`/`[C]` | `id, name, mode, started, password, playerCount` | `password` 为 `null` 表示无密码 |
| **在线玩家列表** | `[C]` / `[H]` | `lsplayer`（`{name} {id:, connId:, state:}`）<br>`GET /api/lsroom?id=0`（大厅玩家） | 控制台给全量，HTTP 只给大厅 |
| **踢人** | `[C]` | `kick <玩家名>` | **按名字**，不是 ID。0.1.10 起改为按名字 |
| **踢整个房间** | `[C]` | `killroom <roomId>` | 踢光并废弃房间 |
| **封禁账号** | `[C]` | `ban <name> [name...]` | **同时封用户名 + 设备码(UUID)** |
| **解封账号** | `[C]` | `unban <name> [...]` | 内部同时 `unbanuuid`；源码里 `unbanip` 被注释掉了 |
| **封/解 IP** | `[C]` | `banip <name>` / `unbanip <name>` | 参数是**用户名**不是 IP（按名字查 `lastLoginIp`） |
| **封/解设备码** | `[C]` | `banuuid <name>` / `unbanuuid <name>` | 参数也是用户名 |
| **临时封禁** | `[C]` | `tempban <name> <duration>` | 时长 `??m/??h/??d/??mo`（mo=30天） |
| **禁言** | `[C]` | `tempmute <type> <name> <duration>` | ⚠️ **版本差异**：master 的 `tempmuteCommand` 只收 2 个参数 `tempmute <name> <duration>`，type 硬编码为 1；而官方文档写的是 `tempmute 1 notify 12h`。**插件要按服务端版本适配** |
| **解除禁言** | `[C]` | `unmute <name> [...]` | |
| **白名单** | `[C]` | `whitelist add <name>...` / `whitelist rm <name>...` | 需 `config.enableWhitelist=true` 才生效 |
| **广播** | `[C]` | `msg <文本>` / `m` | 全服广播 |
| **房间内广播** | `[C]` | `msgroom <roomId> <文本>` / `mr` | |
| **重置密码** | `[C]` | `resetpassword <name>` / `rp` | 重置为 `1234` |
| **清理大厅僵尸** | `[C]` | `checklobby` | 删除大厅里的死玩家 |
| **在线查询扩展包** | `[C]` / `[D]` | `pkgs` → `Name\tVersion\tEnabled`<br>`SELECT * FROM packages` | 控制台只给 hash 前 8 位 |
| **安装扩展包** | `[C]` | **`install <git url>`** | 例：`install https://gitee.com/Qsgs-Fans/freekill-core` |
| **删除扩展包** | `[C]` | `remove <packName>` | 会 `remove_all("packages/<name>")` |
| **启用/禁用** | `[C]` | `enable <packName>` / `disable <packName>` | 改 `packages.db` 的 enabled |
| **更新扩展包** | `[C]` | `upgrade <packName>` / `u <packName>`；`u` 不带参数 = **全部更新** | libgit2 `pull` + `checkout master` |
| **同步包 hash** | `[C]` | `syncpkgs` | 从文件系统重算 hash 写入库 |
| **热重载配置** | `[C]` | `reloadconf` / `r` | 重新读 `freekill.server.config.json`，**不需要重启** |
| **服务器统计** | `[C]` | `stat` / `gc` | 输出 `uptime`、登录人数、每个 RoomThread 的房间数 |
| **优雅关服** | `[C]` | `quit`（或 Ctrl+D） | 正常退出，会走 `Server::destroy()` |
| **强杀（死循环救场）** | `[C]` | `crash` | 故意崩溃，**不推荐在生产用** |
| **房间参数（人数上限/模式/密码/超时）** | `[F]`+客户端 | **服务端没有房间配置项**。房间由客户端创建，`mode`/人数上限/密码在客户端「创建房间」界面设；服务端的 `capacity` 是**全服总容量**，`roomCountPerThread` 是**每个 Lua 线程的房间数**（默认 2000） | ⚠️ **不能从服务端热改单个房间参数**。官方 CHANGELOG 提到「动态房间功能」「动态调房间配置」是 Lua/客户端侧能力 `[部分推测]` |
| **查看日志** | `[F]` | `<工作目录>/freekill.log`（30MB×5 滚动） | 走 `InstanceFileService` 读 |
| **崩溃排查** | `[F]`+宿主 | freekill.log + `journalctl -u` / `docker logs` | C++ 崩溃栈**不在** freekill.log |
| **备份** | `[F]` | 见 §5.3 | 约 **10MB–1GB**，取决于拓展包数量 |
| **版本更新** | `[F]` | 下载 release tar.gz 解压覆盖 → 重启 | 官方：「下载新版 release，**解压覆盖**」 |

### 4.1 `install <url>` 的确切语义（重点澄清）

**先回答那个关键问题：`install <git url>` 是谁执行的？**

**是服务器管理员在服务端控制台敲的，不是客户端发的。** `[确认]`

证据链：
1. `src/server/admin/shell.h` 声明 `void installCommand(StringList &);`，注册在 `shell.cpp:795` 的 `handler_map` 里，键为 `"install"`
2. `Shell::installCommand()` 实现：
   ```cpp
   auto url = list[0];
   PackMan::instance().downloadNewPack(url.c_str());
   Server::instance().refreshMd5();
   ```
3. `downloadNewPack()` → `PackMan::clone()` → **`git_clone`**（libgit2）到 `packages/<从 url 提取的目录名>`，然后往 `packages.db` 写 `(name, url, head_commit_hash, enabled=1)`
4. README 原文就是这个用法：
   ```
   [freekill-asio v0.0.1] Welcome to CLI. Enter 'help' for usage hints.
   fk-asio> install https://gitee.com/Qsgs-Fans/freekill-core
   ```

**所以这是一条「服务器本地控制台命令」，客户端完全没有 install 能力。** 客户端只会在 md5 不匹配时**被动**收到 `UpdatePackage` 通知，然后自己去 clone 服务器上已启用的那些包。

**用法要点**：
- 参数是**完整 git URL**（https / ssh 均可，取决于服务器能否访问；libgit2 的 SSL 证书目录被设成了 `./certs`，见 `packman.cpp:21`）
- 包名 = URL 最后一段（去掉 `.git`）
- 安装后**立即 `refreshMd5()`**：所有**未开始**的房间会被踢人（`room->isOutdated()` → kick），**已开始**的房间广播 `#RoomOutdated` toast
- 每台机器需要能访问 gitee.com（玩家侧同理，见官方「拓展包安装失败」文档提到「检查浏览器能不能上 gitee.com」）
- 官方要求**必须先装 `freekill-core`**，绝大多数扩展还依赖 `utility`

---

## 5. 数据与资源布局

### 5.1 目录结构（服务端）`[确认]`

程序**以当前工作目录为根**（全部是相对路径），所以「工作目录 = 数据目录」：

```
<workdir>/
├── freekill-asio              # 可执行文件（必须从 repo 根目录运行，不能在 build/ 里跑）
├── freekill.log               # 主日志（30MB × 5 滚动）
├── flist.txt                  # 拓展包文件 md5 清单（自动生成）
├── freekill.server.config.json # 【配置】可选，不写就用默认值
├── certs/                     # libgit2 用的 SSL 证书目录（packman.cpp:21）
├── server/
│   ├── users.db               # 【必须备份】账号/封禁/白名单/胜率
│   ├── game.db                # 【必须备份】Lua 存档
│   ├── init.sql / gamedb_init.sql  # 建表脚本（随 release 分发）
│   └── ...
└── packages/
    ├── packages.db            # 【必须备份】拓展包清单 (name,url,hash,enabled)
    ├── init.sql
    ├── freekill-core/         # 【必须备份】每个拓展包是一个 git clone
    ├── utility/
    └── <其他包>/...
```

⚠️ 「**必须从 repo 根目录运行**」是硬约束：README 明确写「和 FreeKill 一样，freekill-asio **不能直接在 build 目录下运行**，需要在 repo 目录下运行」，且所有数据路径都是 `./server/...`、`./packages/...` 相对路径。插件启动命令必须 `cd <实例目录> && ./freekill-asio -p <port>`。`[确认]`

### 5.2 配置文件 `freekill.server.config.json` `[确认]`

官方文档 `config.html` + `freekill.server.config.json.example`：

```json
{
  "banwords": [],           // 违禁词数组：发不出、不能当用户名/房间名
  "description": "FreeKill Server",  // 服务器简介（加入界面显示）
  "iconUrl": "default",     // 图标 URL，必须是网络图片
  "capacity": 100,          // 全服最大玩家容量
  "tempBanTime": 20,        // 逃跑玩家自动封禁分钟数，0=关闭
  "motd": "Welcome!",       // 进大厅公告，支持 markdown（换行需转成 \n）
  "hiddenPacks": [],        // 对玩家隐藏的拓展包
  "disabledFeatures": ["AddRobot"],  // 禁用的功能（AddRobot/ChangeRoom）
  "enableWhitelist": false, // 白名单开关
  "roomCountPerThread": 2000, // 每个 Lua 线程承载的房间数
  "maxPlayersPerDevice": 50   // 每设备最多注册账号数
}
```

> 注意：**没有端口项**（端口只能靠 `-p` 命令行参数）；**没有密码项**（服务端没有管理密码）。
> 兼容性：老配置的 `enableBots` / `enableChangeRoom` 会被自动转换成 `disabledFeatures` 里的 `AddRobot` / `ChangeRoom`（`server.cpp:254-261`）。`[确认]`

### 5.3 备份策略

| 必备份 | 内容 | 大小量级 |
|---|---|---|
| `server/users.db` | 账号、封禁、白名单、胜率 | 小（1000 玩家约 100KB–1MB）`[推测]` |
| `server/game.db` | 存档 BLOB | 中小，随存档量增长 |
| `packages/packages.db` | 拓展包清单 | 几 KB |
| `packages/*/` | 每个拓展包是一个完整 git clone | **大头**：单个包几十 MB（含素材），几十个包可到 **数百 MB** |
| `freekill.server.config.json` | 配置 | < 1KB |

**可排除**：`build/`、`.git/`（顶层没有）、`freekill.log*`（约 180MB，且是运行噪声；建议单独按日志策略处理）、`flist.txt`（可重建）。

**参考体积**：
- 官方静态版服务端压缩包 **5.11 MB**（`freekill-asio-static-0.1.17-amd64.tar.gz`，GitHub API 实测）`[确认]`
- 社区镜像：基础版 **38.4 MB**，带常用拓展包版 **798.7 MB**（DockerHub v2 API `full_size`，0.1.14 tag）`[确认]`
  → 说明**拓展包是绝对大头**，备份以 `packages/` 为主的压缩包预计 **100MB–800MB** `[推测]`

**建议**：备份时 `zip -r` 排除 `freekill.log*` 和 `build/`；`packages/` 里的 `.git` 可保留（升级/回滚拓展包版本要用，社区面板就支持「对拓展包进行指定版本切换」）。

### 5.4 资源占用 `[确认-官方文档]`

官方 `setup.html` 给出的经验值（原话）：
- **带宽**：「**1Mbps 大约可支持 300 名玩家**同时在线游玩」
- **内存**：「推荐至少选择 **1GB** 内存的机器。作为参考，**主服务器在 200 人在线时，进程内存占用约为 230MB**」
- **CPU**：「FreeKill 服务端使用**至少两个线程**，所以推荐选择多核 CPU」
- **磁盘**：服务端本体约 5MB（静态版）；拓展包另计（几十 MB 到 800MB）

> ⚠️ 注意社区博客（`sxrekord`，2025-03）说「每 1 Mbps 可以承载 60 名玩家」，与官方文档的 300 人差 5 倍。官方文档更新（2026-08-04），**以官方的 300 为准** `[确认-官方]`。

---

## 6. 部署形态

### 6.1 官方推荐方式 `[确认]`

官方**没有 systemd unit、没有 Docker 官方镜像**，文档推荐的是最土的办法：

```bash
tar xf freekill-asio-static-v0.1.0-amd64.tar.gz
cd freekill-asio-static
./freekill-asio                    # 或 ./freekill-asio -p 12345
```

- 官方文档给的**自动重启**方案：`while true do ./freekill-asio; sleep 2; done`
- 官方文档给的**保活**方案：`screen`（或 tmux）
- 也就是：**官方推荐的"后台服务"= screen/tmux + while 循环**，而不是 systemd。

**插件可以做得更好（建议）**：
- `linuxgsm` / `linuxgsm-docker` 部署：直接给 tmux/screen 会话 + 控制台通道，完美契合
- `docker` / `docker-compose`：用 `docker exec` 发 stdin（`InstanceFileService` 的 "docker exec 自动路由" 可复用）
- **systemd 方案（插件自己造，非官方）**：
  ```ini
  [Service]
  WorkingDirectory=<实例目录>
  ExecStart=<实例目录>/freekill-asio -p 9527
  Restart=always
  RestartSec=2
  StandardInput=tty        # 关键：给 stdin 一个 tty 才能用 readline
  TTYPath=/dev/tty1
  ```
  ⚠️ **注意**：`Shell::run()` 用 GNU readline 阻塞读 stdin。在 systemd 下如果没有 TTY，readline 行为会退化但通常仍可用（会从管道读）；若要用 systemd + stdin 下发命令，推荐 `StandardInput=socket` 或干脆套一层 `tmux new-session -d`（**最稳，也是社区验证过的做法**）。`[部分推测，需实测]`

### 6.2 社区 Docker 镜像 `Firfr/freekill` `[确认]`

- 作者自述：「原项目**没有 docker 镜像**，我制作了 docker 镜像。包含两个版本，一个基础版本，没有拓展包，一个带常用拓展包的版本（后缀 `-kz`）」
- **镜像仓库里没有 `latest` 标签，必须指定版本号**
- **容器内端口 9527**

**Dockerfile 关键点**（`Firfr/freekill` 仓库 `Dockerfile`）：
```dockerfile
FROM debian:13.1-slim AS build
COPY ./freekill-asio-static /freekill-asio-static   # 预先下好的官方静态包
COPY docker-entrypoint.sh /usr/local/bin
RUN mv /freekill-asio-static /app
WORKDIR /app
RUN mv /app/server /app/server-bak && mv /app/packages /app/packages-bak   # 默认数据改名备份

FROM debian:13.1-slim
WORKDIR /app
COPY --from=build /app /app
ENTRYPOINT ["docker-entrypoint.sh"]
EXPOSE 9527
```

**`docker-entrypoint.sh` 逻辑**：若 `/app/server` 或 `/app/packages` 目录为空，则从 `server-bak` / `packages-bak` 拷入默认内容（避免空挂载卷覆盖默认包），然后 `cd /app && ./freekill-asio`。

**目录约定**：
| 容器路径 | 内容 |
|---|---|
| `/app` | 工作目录（`freekill-asio` + `freekill.server.config.json`） |
| `/app/server` | **挂载点**：`users.db`、`game.db` |
| `/app/packages` | **挂载点**：拓展包 |
| `/app/server-bak`、`/app/packages-bak` | 镜像内置默认内容（首次初始化用） |

**compose（作者推荐）**：
```yaml
name: freekill
services:
  freekill:
    container_name: freekill
    image: swr.cn-north-4.myhuaweicloud.com/firfe/freekill:0.1.2-kz
    network_mode: bridge
    restart: always
    tty: true
    stdin_open: true          # ← 关键：保住 stdin，控制台才能用
    logging:
      options: { max-size: 1m, max-file: '1' }
    ports:
      - 9527:9527              # ⚠️ 只有 TCP！UDP 没映射
    volumes:
      - ./packages:/app/packages
      - ./server:/app/server
```

**镜像标签实况**（DockerHub API 实测，README 只写了 0.1.2，**实际有更新的**）`[确认]`：

| Tag | 大小 | 更新时间 |
|---|---|---|
| `0.1.14` | 38.4 MB | 2026-07-05 |
| `0.1.14-kz` | 798.7 MB | 2026-07-05 |
| `0.1.2` | 36.9 MB | 2025-11-12 |
| `0.1.2-kz` | 713.8 MB | 2025-11-12 |
| `0.1.0` / `0.1.0-kz` | 36.7 / 707.3 MB | 2025-10-30 |

**⚠️ 三个重要坑**：
1. **镜像停留在 0.1.14（2026-07-05），而上游已到 0.1.17（2026-08-30）** → 镜像**没有** Admin HTTP API（0.1.16+ 才有），也**没有** 0.1.16 的客户端 0.5.22 支持。用镜像 = 被迫用旧服务端。
2. **`-p 9527:9527` 只映射 TCP**，UDP 查询（`fkGetDetail`）**在容器外不可用**，除非加 `-p 9527:9527/udp`。而 UDP 是本文推荐的实时数据主通道 → **插件部署模板必须同时暴露 UDP**。
3. **`0.1.14-kz` 只在 DockerHub**：作者 B站公告说「由于扩展镜像(体积大，约800M)推送华为云失败，因此扩展镜像只在 DockerHub，华为云只有基础镜像(约40M)」。华为云镜像「默认推送的镜像不是公开的，有可能是我忘记设置公开了」（README 原话）。
4. **镜像仅支持 amd64**：作者公告「官方只提供了 AMD64 的版本，因此只支持 AMD64 这一个 CPU 架构」（注：官方 release 其实有 aarch64/armv7/loongarch64/riscv64，但镜像只做了 amd64）`[确认-非官方来源]`

### 6.3 官方 Docker 镜像？`[确认]`

**没有。**
- `ghcr.io/qsgs-fans/freekill-asio:0.1.17` → **404**
- `ghcr.io/qsgs-fans/freekill:latest` → **404**
- 仓库里虽然有 `distro/docker/Dockerfile`，但内容只有一行注释：`# 留作习题`（即「当作作业留给你自己做」）
- README 也无 Docker 章节
→ **官方 Docker 支持是空白，只能自建镜像或依赖社区镜像。**

### 6.4 部署模板建议（给插件用）

| 部署方式 | 推荐度 | 说明 |
|---|---|---|
| **linuxgsm / linuxgsm-docker** | ⭐⭐⭐⭐⭐ | tmux/core 机制天然匹配控制台通道；官方本身也建议 screen |
| **docker-compose** | ⭐⭐⭐⭐ | **必须**：`tty: true` + `stdin_open: true` + `-p 9527:9527/tcp` + `-p 9527:9527/udp` + 两个 volume。镜像建议用 `firfe/freekill:0.1.14`，或插件构建基于官方静态包 0.1.17 的自有镜像 |
| **docker** | ⭐⭐⭐⭐ | 同 compose，但注意 `docker run -it` 才给 stdin |
| **linuxgsm（裸机）** | ⭐⭐⭐⭐⭐ | 下载官方 release → tmux 启动 → 完美 |

**强烈建议插件自建镜像**：基于 `debian:13-slim` + 官方 release 静态包 0.1.17，这样能拿到 HTTP API 且版本跟上上游。成本极低（官方静态包是自包含的，仅需 `lua5.4`）。

---

## 7. 第三方参考

### 7.1 `shadlc/FreeKill-Web-Panel`（FKWP）★ 最有价值的参考

- 仓库：https://github.com/shadlc/FreeKill-Web-Panel
- 技术栈：**Python 3.11 + Flask + Flask-SocketIO**，单文件 `src/utils.py`（970 行）承载全部逻辑
- 自我定位：「**零侵入网页管理面板**……与新月杀服务端**完全分离**」
- 功能（README 原文）：创建/启动/停止服务器、监控状态、**网页操作服务器终端**、一键更新、改配置、**展示玩家列表/房间列表/扩展包列表**、一键备份、查询日活月活胜率、**拓展包版本切换**
- **原理**：`tmux`/`screen` + `send-keys` 下发命令 + `capture-pane`/`tee` 抓输出 + `psutil` 读进程 + `sqlite3` 读库 + UDP 查服务器信息
- **这对 GPM 是直接可复用的设计蓝图**——它的能力清单和 `plugin-freekill` 的目标几乎完全重合。

**可直接借鉴的关键片段**：

| 场景 | 代码（来自 `src/utils.py`） |
|---|---|
| 启动 | `tmux new -d -s "{name}" "cd {path}; ./freekill-asio -p {port} 2>&1 \| tee ./fk-latest.log"` |
| 停止 | `tmux send-keys -t "{name}" C-d`（tmux）/ `screen -S {name} -X stuff "\004"`（screen） |
| 执行+抓输出 | `tmux send-keys -t {name} "{cmd}" Enter; sleep 0.1; tmux capture-pane -peS - -t {name}` |
| UDP 查信息 | `sendto(b'fkGetDetail,127.0.0.1', 9527)` → `json.loads` |
| 清洗 ANSI | 过滤 `[?2004l` `[?2004h` `\x1b[K` `\x1b` |
| 判定端口存活 | `isPortBusy(port)` |
| 备份 | `zipfile` 遍历，排除 `.git` `.github` `build` 和备份目录自身 |
| 更新检测 | 请求 `https://gitee.com/notify-ctrl/FreeKill/releases/latest`，**靠 302 跳转拿到最新 tag** |

**它的缺陷（GPM 要避开）**：
- **没有鉴权**（README 自己大字警告：「本项目没有安全验证系统，请自行增加鉴权模块‼️ 直接暴露在公网上是极其危险的行为‼️」）
- 输出解析**硬编码老格式正则** ` ([0-9]+) , "(.*)"`，**在新版服务端上已经失效**（master 格式变为 `{id}, {name} {mode:...}`）
- 靠 `sleep 0.1` 硬等待，不可靠
- 只支持 amd64 编译的包 / 需要 pipenv 环境

### 7.2 `chengshuzhiyi/freekill-asio`（fork）

- https://github.com/chengshuzhiyi/freekill-asio
- 在 `freekill-asio` 基础上加了**称号系统**，并集成进服务端控制台（`title help` 查看注册/发放/撤销/查询命令）
- 说明：**社区确实会 fork 服务端并往控制台加命令**——如果 GPM 将来需要更强的控制台能力，这是可行路径（但要自己维护 fork）

### 7.3 其他

| 项目 | 说明 |
|---|---|
| `gujianyi0/xinyuesha-ios` | 第三方 Android/PC/iOS 客户端，基于 FreeKill 0.5.25 整理。证明**客户端生态活跃、有第三方重实现** |
| `sxrekord.com/freekill-server` | 博客教程：私服搭建（含 SakuraFrp 内网穿透），2025-03，内容偏旧 |
| B站「秦曱凧」（镜像作者） | 发布 Docker 镜像更新公告，是社区镜像的权威来源 |
| 战绩站/房间查询站 | **未查到**可靠的公开战绩查询站。胜率数据在 `users.db` 的 `pWinRate`/`gWinRate` 表里，理论上社区可自建 |

> **结论**：生态里有**一个成熟的第三方面板（FKWP）可作为设计蓝本**，但**没有**通用的房间查询站/战绩站，也没有官方或社区维护的 Web API 生态。

---

## 8. 风险与未决问题

### 8.1 技术风险（按严重度排序）

| # | 风险 | 影响 | 缓解 |
|---|---|---|---|
| **R1** | **控制台输出解析高度不稳定** | `lsroom`/`lsplayer` 格式在版本间变过（社区面板的正则在 master 上已失效）；日志会 `clearLine`/`redisplay` 混入 ANSI；输出异步且与日志混流 | ① 双格式正则容错 ② 以命令回显为切分锚点 ③ 优先走 HTTP（若可用）④ 解析失败降级为"未知"而非报错 ⑤ 写契约测试覆盖多版本 fixture |
| **R2** | **tty/readline 依赖** | 非 pty 环境下 readline 行为不确定；Docker 若漏 `tty: true`/`stdin_open: true` 则控制台命令完全无法下发 | 部署模板强制 tmux/screen 包装；启动后自检（发 `stat` 看有无响应），失败则告警 |
| **R3** | **命令注入（高危）** | 玩家名/房间名/广播内容原样送 stdin，`shell.cpp` 无转义。玩家名含 `\n` 即可注入任意命令（包括 `quit` 关服、`ban` 批量封号） | **插件侧必须严格白名单校验**：玩家名只允许 `[\w\u4e00-\u9fa5-]{1,32}`，**拒绝任何控制字符/换行**；广播文本剔除 `\r\n` |
| **R4** | **Admin HTTP 无鉴权 + CORS \*** | 若 9000 暴露公网，玩家名单/房间列表泄露，且任意网页可跨域读 | 绝不映射 9000 到公网；只用 `SshTunnelService` 内网访问；或干脆不用 |
| **R5** | **端口 9000 硬编码、UDP 未映射** | Docker 部署下两个推荐通道都可能不可用 | 部署模板显式加 `-p 9527:9527/udp`；HTTP 仅作可选增强 |
| **R6** | **服务端/客户端版本强耦合** | 升级服务端 → 全部旧客户端连不上（semver 硬校验，`ErrorDlg` + 断线） | 升级前在 UI 显著提示"需同步升级客户端"；备份后再升；提供回滚 |
| **R7** | **社区镜像滞后于上游** | `firfe/freekill` 最新 0.1.14，上游 0.1.17；镜像无 HTTP API；华为云不支持 `-kz`；仅 amd64 | 插件自建镜像（官方静态包体积仅 5MB，成本极低）；或宿主机裸装 + linuxgsm |
| **R8** | **拓展包操作会踢人** | `install/remove/enable/disable/upgrade` 都会 `refreshMd5()` → **所有未开始房间的玩家被踢**，进行中的房间收到 `#RoomOutdated` 提示 | UI 明确警示；建议放在低峰期/定时任务；操作前二次确认 |
| **R9** | **`-p` 参数静默降级** | 非法端口（<1024 或 >65535）**不报错**，随机选一个端口，导致连不上且日志里也看不出 | 插件参数校验层自己拦住，只允许 1024–65535 |

### 8.2 未决问题（需要用户/后续验证）

1. **UDP 查询在 Docker 桥接网络下的可达性**：官方 Dockerfile 只 `EXPOSE 9527`（TCP）。加了 `-p 9527:9527/udp` 后是否正常？**需实测**。
2. **systemd 下无 TTY 时 readline 的行为**：能否正常从 stdin 读命令？**需实测**（决定裸机部署是否必须套 tmux）。
3. **`lsplayer`/`lsroom` 在 0.1.17 的准确输出格式**：本文基于 master 分支源码推断，**未在真实 0.1.17 二进制上验证**。建议起一个容器实测抓输出。
4. **`tempmute` 参数个数在 0.1.17 到底是 2 个还是 3 个**：master 源码是 `tempmute <name> <duration>`（type 硬编码），官方文档写 `tempmute 1 notify 12h`（3 个）。**需按实际二进制版本确认**。
5. **房间参数（人数上限/密码/超时）能否服务端管控**：目前看**不能**，房间由客户端创建。若产品需要"限制单个房间人数"，可能**无解**，除非改 Lua 层或直接改服务端源码。
6. **9000 端口是否有计划做成可配置/带鉴权**：README TODO 提到「考虑引入 http 库实现某些 restful API」，作者方向明确，但时间未知。**建议持续跟踪上游**。
7. **是否有官方或其他社区镜像源（阿里云容器镜像服务等）**：README 提到「从阿里云或华为云镜像仓库拉取」，但只给了华为云地址。阿里云地址**未查到**。

---

## 9. 参考链接

> 全部于 **2026-12-24** 访问

### 官方

| 内容 | 链接 |
|---|---|
| 官方文档站（总） | https://fkbook-all-in-one.readthedocs.io/zh-cn/ |
| 搭建 FreeKill 服务器 | https://fkbook-all-in-one.readthedocs.io/zh-cn/latest/for-server-hosts/setup.html |
| 服务器配置文件说明 | https://fkbook-all-in-one.readthedocs.io/zh-cn/latest/for-server-hosts/config.html |
| 服务端保存的数据 | https://fkbook-all-in-one.readthedocs.io/zh-cn/latest/for-server-hosts/data.html |
| 服务器的管理 | https://fkbook-all-in-one.readthedocs.io/zh-cn/latest/for-server-hosts/manage.html |
| 操练：见习服主（封禁/禁言实操） | https://fkbook-all-in-one.readthedocs.io/zh-cn/latest/for-server-hosts/15-server-owner.html |
| freekill-asio 架构说明 | https://fkbook-all-in-one.readthedocs.io/zh-cn/latest/for-devs/asio/index.html |
| 加入服务器（玩家侧） | https://fkbook-all-in-one.readthedocs.io/zh-cn/latest/for-players/join-server.html |
| 服务端仓库 | https://github.com/Qsgs-Fans/freekill-asio |
| 客户端仓库 | https://github.com/Qsgs-Fans/FreeKill |
| Releases（二进制） | https://github.com/Qsgs-Fans/freekill-asio/releases |
| 官方拓展包（Gitee） | https://gitee.com/organizations/qsgs-fans/projects |
| 官方拓展包（Gitee，notify-ctrl） | https://gitee.com/organizations/notify-ctrl/projects |
| freekill-core（必装包） | https://gitee.com/Qsgs-Fans/freekill-core |
| Discord | https://discord.gg/tp35GrQR6v |

### 源码文件（关键证据，master 分支）

| 文件 | 证明什么 |
|---|---|
| `README.md` | 无 Qt、纯 CLI、`fk-asio>` 提示符、`install <url>`、仅 Linux、Debian 13 依赖 |
| `src/main.cpp` | `-p` 参数（默认 9527，非法值随机）、spdlog 双 sink、日志 30MB×5、TCP+UDP 同端口 |
| `src/server/server.cpp` | **Admin HTTP 硬编码 9000**（:110）、`users.db` 路径、`refreshMd5()` 踢人逻辑、`loadConf` 配置项、`temporarilyBan` |
| `src/server/admin/shell.cpp` | **35 条命令的注册表与实现**、`prompt="fk-asio> "`、readline 主循环、`lsroom`/`lsplayer` 输出格式、`install/ban/tempmute/kick` 语义 |
| `src/server/admin/shell.h` | 命令方法声明 |
| `src/server/admin/admin_http.cpp` | 路由表（仅 `/api`、`/api/lsroom`）、**无鉴权**、CORS `*`、单请求即断 |
| `src/server/admin/admin_service.cpp` | 返回的 JSON 字段：`id,name,mode,started,password,playerCount` / `id,connId,screenName,state` |
| `src/server/admin/api_help.html` | Admin API 的官方自述文档 |
| `src/network/server_socket.cpp` | **UDP `fkDetectServer`/`fkGetDetail` 协议**、TCP acceptor |
| `src/network/client_socket.cpp` | **CBOR 4/6 元素数组**报文格式、无长度前缀、流式解码 |
| `src/network/http_listener.cpp` | 早期 HTTP stub（`Hello, world!`，未启用） |
| `src/server/user/auth.cpp` | **semver 版本区间校验**、`checkMd5`、`Setup` 握手、错误文案 `server supports version %1, please update` |
| `src/server/user/user_manager.cpp` | 登录日志格式 `{}[/{}] logged in (uid={},connid={})` |
| `src/server/user/serverplayer.cpp` | 登出日志格式 `{} ({}) logged out{}` |
| `src/core/packman.cpp` | **拓展包 = libgit2 clone 到 `packages/<name>`**、`packages.db`、`refreshSummary()` 生成 md5 源数据、`./certs` SSL 目录 |
| `src/core/util.cpp` | `calcFileMD5()` 生成 `flist.txt` |
| `server/init.sql` | **`users.db` 全部表结构** |
| `server/gamedb_init.sql` | `game.db` 表结构（gameSaves / globalSaves） |
| `packages/init.sql` | `packages.db` 表结构 |
| `freekill.server.config.json.example` | 配置文件全字段 |
| `CHANGELOG.md` | 版本历史、客户端版本对应关系、功能演进 |
| `distro/docker/Dockerfile` | **只有一行 `# 留作习题`** → 官方无 Docker 支持 |
| `distro/static-build/*` | 静态编译脚本（Alpine） |

### 社区

| 内容 | 链接 |
|---|---|
| **FreeKill-Web-Panel（FKWP，零侵入面板）** | https://github.com/shadlc/FreeKill-Web-Panel |
| FKWP `src/utils.py`（tmux/UDP/备份实现） | https://raw.githubusercontent.com/shadlc/FreeKill-Web-Panel/HEAD/src/utils.py |
| 社区 Docker 镜像构建仓库 | https://github.com/Firfr/freekill |
| 同上（Gitee 镜像） | https://gitee.com/firfe/freekill |
| DockerHub | https://hub.docker.com/r/firfe/freekill |
| 华为云镜像仓库 | `swr.cn-north-4.myhuaweicloud.com/firfe/freekill:<tag>` |
| 带称号系统的服务端 fork | https://github.com/chengshuzhiyi/freekill-asio |
| 第三方多端客户端 | https://github.com/gujianyi0/xinyuesha-ios |
| 私服搭建博客（2025-03，偏旧） | https://sxrekord.com/freekill-server/ |
| B站镜像更新公告（0.1.14） | https://www.bilibili.com/opus/1223339078286573604 |

### 本文使用的 API 探测

| 用途 | 链接 |
|---|---|
| 仓库元信息 | `https://api.github.com/repos/Qsgs-Fans/FreeKill`、`.../freekill-asio` |
| 完整文件树 | `https://api.github.com/repos/Qsgs-Fans/freekill-asio/git/trees/master?recursive=1` |
| Releases | `https://api.github.com/repos/Qsgs-Fans/freekill-asio/releases?per_page=8` |
| Admin HTTP 引入时间 | `https://api.github.com/repos/Qsgs-Fans/freekill-asio/commits?path=src/server/admin/admin_http.cpp`（→ `db1099eb`，2026-07-28） |
| DockerHub 标签 | `https://hub.docker.com/v2/repositories/firfe/freekill/tags?page_size=25` |
| ghcr 官方镜像探测 | `ghcr.io/qsgs-fans/freekill-asio:0.1.17` → **404**；`ghcr.io/qsgs-fans/freekill:latest` → **404** |
