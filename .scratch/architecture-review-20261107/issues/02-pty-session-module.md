# 02 — 六个 handler + 三个前端各写一套 PTY 会话与帧协议

**Status:** done
**Type:** task
**来源:** 架构评审 2026-11-07（候选 2，强度 Strong）

## 现象

六个 WebSocket handler 各自声明一份帧类型、一份发送方法、一份错误发送、一份
传输错误处理：

| handler | 行数 |
|---|---|
| `SshWebSocketHandler` | 359 |
| `DockerExecWebSocketHandler` | 328 |
| `DockerAttachWebSocketHandler` | 305 |
| `DockerLogsWebSocketHandler` | 316 |
| `InstanceLogWebSocketHandler` | 285 |
| `InstanceConsoleWebSocketHandler` | 491 |

实测计数：

| 重复项 | 份数 |
|---|---|
| 各自内部类 `WsMessage` | 6 |
| `private sendMessage` | 6 |
| `private sendErrorMessage` | 6 |
| `handleTransportError` 覆写 | 6 |
| `new ObjectMapper()` 一次性实例 | 12 |
| 独立 session map（旁路 `ConnectionLifecycle` 的 registry） | 7 |
| 手写 `path.split("/")` 提取器 | 6 |

四个私有 session 类各自拥有同一段约 150 行的职责：开通道、起一个
`is.available()>0` 轮询读取线程（`Thread.sleep(10)`、1024 字节缓冲）、在
`synchronized(session)` 下串行推 TextMessage、拆通道。

**这些副本之间的差异不是意图，是 bug：**

- `SshConnection.sendMessage` 是唯一**没有**加锁的，而它的读取线程也在并发写。
- `DockerExecSession` 没有 `input` 分支，`{type:"input"}` 落进
  `log.warn("未知的消息类型")` 被静默丢弃。
- resize 有三套互不兼容的解析：容错的 `readDimension`、会因字符串 NPE 的
  `(Number)` 强转、以及 Ssh 的「先读顶层、否则再解析 data 里的 JSON」混合式。
- 心跳同时被写成裸文本 `"ping"` 和 JSON `{type:"ping",data:""}`，
  两者都只因为每个 handler 各自特判才被接受。

`DockerExecConnector` 的 javadoc 声称「统一 … 供 DockerExecWebSocketHandler 与
InstanceConsoleWebSocketHandler 复用，避免两处各写一套 pty/TERM 配置」——
但它实际共享的只有启动字符串和一个 6 行的 `resize`，会话生命周期、读取循环、
帧写出全部还在下游各写一遍。这是**假 seam**：它是助手，不是 module。

## 两个全仓库零引用的死文件

- `DockerAttachWebSocketHandler`（305 行，`/ws/docker/*/containers/*/attach`）：
  `frontend/src` 下对 `/attach` 的 grep 结果为 **0**。无 PTY、无 resize 分支、无测试。
- `frontend/src/components/docker/DockerTerminal.vue`（406 行）：无任何 importer。
  它是原始的 docker exec 控制台，已被实例控制台取代，且说的是后端从不接受的方言
  （`input`、`message.message`、被忽略的 `shell=`/`cols=` 查询参数）。

## 一处接口谎言

`SshWebSocketHandler.SshConnection.resizeTerminal` 是**字面意义上的空实现**，
注释称「MINA SSHD 2.x 不直接支持」；而 `terminal.vue` 每次 `onResize` 都会发 resize。
同包的 `InstanceConsoleWebSocketHandler:418-424` 用 `sendWindowChange` 在同一套
MINA 上做成了这件事，所以这个理由站不住。

## 前端同一病灶

`utils/websocket.js` 是一个**已存在且不差**的深 module：346 行，导出 `WebSocketClient`
+ `createSSHTerminal` / `createInstanceLogStream` / `createInstanceConsole`，有 38 个测试。
但生产只有 3 个调用点（`detail.vue:32`、`terminal.vue:10`、
`InstanceConsoleTerminal.vue:122`）；`DockerTerminal.vue:189` 与
`DockerLogViewer.vue:410` 裸 `new WebSocket(` 并手写 `onclose`/`onerror`/`reconnect`。

## 测试给出的量化证据

控制台唯一的行为测试 `InstanceConsoleWebSocketHandlerTest`（148 行）需要
**10 个 `@Mock`** —— `GameInstanceMapper`、`HostMapper`、`DeploymentAccess`、
`ConnectionLifecycle`、`ContainerIdResolver`、`DockerExecConnector`、
`WebSocketSession`、`DeploymentAccess.SshConnection`、`ChannelShell`、`ClientSession`
—— 外加 `doAnswer` 让 `session.close()` 重入 `afterConnectionClosed`，
只为断言一件事：`verify(execChannel).sendWindowChange(125, 22)`。
这个 mock 数量就是「handler 里藏了一个 module」的机械指纹。

## 修复建议

一个 `PtySession` module，接口窄：

```java
open(cols, rows) / write(bytes) / resize(cols, rows) / onOutput(Consumer<byte[]>) / close()
```

读取循环、写出串行化、背压、关闭顺序在里面只实现一次；每种传输（ssh shell、
docker exec -it）退化成薄启动策略，启动字符串成为输入而不是并行实现。
帧契约（input / resize / ping / output / error / info）也随之有一个自然的安放处：
一处解析「文本帧 → frame」，一处序列化「frame → 文本」。

handler 退化为 路由 + 鉴权 + 数据源选择。前端两个裸 WebSocket 收编进
`websocket.js` 已有工厂。

顺带：`WebSocketConfig` 注册 6 条路径却不提取任何东西，可在同一轮用一个
`HandshakeInterceptor` 把 URI 拆成属性，handler 不再 `parts[3]`。

## 验收

1. 六个 handler 中不再出现自建 `WsMessage` / 自写 `sendMessage` /
   `sendErrorMessage` / `handleTransportError`（`grep` 可证）。
2. 全包 `new ObjectMapper()` 收敛为一个注入的实例。
3. 读取循环、写出加锁、关闭顺序只在 `PtySession` 内各一处。
4. `{type:"input"}` 在 docker exec 路径上不再被静默丢弃；resize 只有一套解析。
5. 删掉 `DockerAttachWebSocketHandler` 与其路由、`DockerTerminal.vue`，
   确认无引用残留。
6. `SshConnection.resizeTerminal` 要么真正生效，要么删除并在接口上不再暴露。
7. 控制台测试的 `@Mock` 数量从 10 降到 ≤ 2，且仍断言 resize 落到 `sendWindowChange`。
8. 前端不再有裸 `new WebSocket(`（`DockerLogViewer.vue` 一并收编）。

## 关联

- 延续 2026-08-13 评审的候选 4（`ConnectionLifecycle`、`LogTailer`），不是另起一摊。
- **无 ADR 覆盖此子系统**：32 份 ADR 里没有一份涉及 console / PTY / WebSocket 分帧，
  `GLOSSARY.md` 也没有对应术语。本票应顺带补一条术语与一份 ADR。
- 与票 05（轮询）无关，但同属「抽象已存在、实现没跟随」。

## Comments

### 2026-11-07 复核

六份 handler 各写一套会话；`DockerExecConnector` 的「复用」声明与实际不符；
两个死文件（合计 711 行）零引用；`resizeTerminal` 为空实现而容器路径已做成。


---

## 实施记录（2026-11-09）

**Status:** done

### 先修正票据里的一处事实

「`DockerTerminal.vue` 无任何 importer」**不准确**——它被 `views/docker/container.vue:403` 导入并渲染在「终端」Tab。
真正的病灶是它发的方言后端不认：它发 `{type:"input"}`，而 `DockerExecWebSocketHandler` 只接受 `command`，
于是每次按键都落进 `log.warn("未知的消息类型")`。所以这张票修的是一个**真实的功能 bug**（容器终端打字没反应），
不只是删死代码。

### 新增的 4 个共享模块

| 模块 | 职责 |
|---|---|
| `PtySession` | PTY 生命周期：读取循环、写入、resize、关闭顺序（唯一一份） |
| `PtySessionHandle` | PTY + SSH 连接的固定关闭顺序（原三处各写一遍） |
| `AbstractWebSocketHandler` | 路由/分帧/注册/发送/传输错误的模板基类 |
| `WsHandshakeInterceptor` | 握手阶段拆 URI 为具名路径变量 |
| `WsFrame` | 帧契约 record（`type` / `data` / `cols` / `rows`） |

### 验收证据

**AC1 — 六个 handler 不再自建帧类型与发送方法**

```
grep -rn "class WsMessage"      websocket/ → 0
grep -rn "private void sendMessage\|private void sendErrorMessage" websocket/ → 0
grep -rn "public void handleTransportError" websocket/ → 1（基类）
```

**AC2 — `new ObjectMapper()` 收敛**

```
grep -rn "new ObjectMapper()" websocket/*.java → 0
```
（仅 `AbstractWebSocketHandler` 的 javadoc 里作为历史说明出现一次）

**AC3 — 读取循环 / 写出加锁 / 关闭顺序各一处**

```
startOutputReader 定义 → 2 处：PtySession（字节流）+ DockerLogsWebSocketHandler（行式 docker logs -f）
synchronized (session) → 1 处：AbstractWebSocketHandler.send
```

Docker 日志保留独立读取循环是**有意保留**：`docker logs -f` 是行式输出，与 PTY 字节流语义不同，
强行合并会引入两套分支。它的帧协议/发送/注册仍走基类。

**AC4 — `input` 不再被丢弃；resize 只有一套解析**

`DockerExecWebSocketHandler.onFrame` 与 `InstanceConsoleWebSocketHandler.onFrame` 都是
`case "command", "input" ->`；resize 由基类 `parseFrame` 归一出 `Integer cols/rows`（容忍 Number 与数字字符串），
`PtySession.resize` 对非法尺寸不下发。测试 `parseFrame_resizeDimensionsTolerateStringAndNumber` 锁定。

**AC5 — 两个死文件删除**

```
backend/core/.../websocket/DockerAttachWebSocketHandler.java  → 已删（305 行）
frontend/src/components/docker/DockerTerminal.vue             → 已删（406 行）
```
`WebSocketConfig` 的 `/attach` 路由一并移除。新增 `ContainerExecTerminal.vue` 顶替，
走 `websocket.js` 的 `createContainerExec` 工厂，发的 `input` 现在后端接受。

**AC6 — 空实现的 `resizeTerminal` 删除**

```
grep -rn "不直接支持动态调整大小" backend/ → （空）
```
`PtySession.resize` 实际调用 `channel.sendWindowChange(cols, rows)`，
测试 `ptyResize_actuallySendsWindowChange` 用 `verify(channel).sendWindowChange(125, 22)` 锁定。

**AC7 — 控制台测试 mock 收敛**

改造前 10 个 `@Mock`；现在：
- 元数据合并/帧解析的 6 个用例：**0 个 mock**（纯逻辑）
- PTY resize 行为的 2 个用例：**2 个 mock**（`PtyCapableChannelSession` + `WebSocketSession`）
- resize 断言仍在：`verify(channel).sendWindowChange(125, 22)` 且 `never()` 发 80×24

**AC8 — 前端不再有裸 `new WebSocket(`**

```
grep -rn "new WebSocket(" frontend/src --include=*.vue --include=*.js | grep -v utils/websocket.js
→ （空）
```
`DockerLogViewer.vue` 已收编进 `createContainerLogStream`，新增 `createContainerExec` / `createContainerLogStream` 两个工厂。

### 顺带修掉的两处静默丢数据

1. **容器终端按键全丢**（见上文事实修正）——这是最有价值的产出
2. **Docker 日志时间戳被吃掉**：后端把 `--timestamps` 的时间戳剥进 `timestamp` 字段，
   而前端只读 `data`、靠正则从行文本再解析 → 时间戳在链路上消失。现在整行原样下发。

### 代码量

```
websocket/ 全包：2377 行 → 1587 行
  SshWebSocketHandler          359 →  95
  InstanceConsoleWebSocketHandler 491 → 171
  DockerExecWebSocketHandler   328 →  95
  DockerLogsWebSocketHandler   316 → 165
  InstanceLogWebSocketHandler  285 → 152
  DockerAttachWebSocketHandler 305 → 删除
新增共享模块：PtySession 191 / AbstractWebSocketHandler 233 / WsFrame 64
             WsHandshakeInterceptor 105 / PtySessionHandle 23
```

### 测试

- `core` 全量 **897 例，0 失败**（新增 `InstanceConsoleWebSocketHandlerTest` 8 例 + `WsHandshakeInterceptorTest` 6 例）
- 前端 `vite build` 通过；`vitest` 603/604 通过

### 一个既有失败（与本次无关，已在干净 HEAD 上复现）

`frontend/src/tests/views/host.test.js > 点击测试应该调用测试连接API` 超时。
在 **HEAD `54459a0a` 的干净 worktree 上同样超时**（`git worktree` + 软链 node_modules 实测），
且该测试不涉及任何 WebSocket 代码，故与票 02 无关。

### 附：新增 ADR-0034 与术语

`docs/design/adr/0034-pty-session-and-frame-protocol.md`：
记录 `PtySession` 归属、`frameSink` 注入（避免再造发送出口的自我修正）、
`input`/`command` 等价、以及「Docker 日志为何保留独立读取循环」。

`GLOSSARY.md` 新增「终端与控制台领域」6 条术语（PTY 会话、终端帧、input 帧、路径变量、传输错误等）。

### WSL 容器实测（2026-11-09，已通过，含终端行为验证）

`scripts/deploy-image.sh` 路径不通（见 `.scratch/deploy-image-build-prereqs/` 两票），
改用本地 `mvn package` + `Dockerfile.backend.prebuilt` 打镜像、`npm run build` 产物打前端镜像，
compose 起栈后：

- backend `Up (healthy)`、前端 `http=200`、登录 API 返回 token、4 个插件全部 `STARTED`

**关键：用 Python WebSocket 客户端真连控制台，验证两个真实 bug 已修**

| 验证项 | 改造前 | 实测结果 |
|---|---|---|
| `{type:"input"}` 帧 | `log.warn("未知的消息类型")` 静默丢弃，按键全无反应 | 发 `echo PROBE_INPUT_2026\n` → **回显含该 marker** ✓ |
| 容器 PTY resize | 三套解析（其一遇字符串抛 ClassCastException） | 发 `{cols:"150",rows:"50"}` 后 `stty size` 返回 **`50 150`** ✓ |
| SSH 终端 resize | `resizeTerminal` 是**空实现** | 发 `{cols:141,rows:47}` 后 `stty size` 返回 **`47 141`** ✓ |
| 双心跳方言 | 各 handler 各自特判 | 裸文本 `ping` 与 JSON `ping` 均得 `pong` ✓ |

> 注：实例详情所在主机记录的 IP 在 WSL 重启后过期（`192.168.111.253` → 实际 `192.168.31.85`），
> 导致首次控制台握手 SSH 超时。这是**测试环境数据问题**，临时改 IP 验证后已还原，与代码无关。
> 日志里那批 `SshUtil ... timeout` ERROR 同理。

### 部署环境阻塞（已单独开票）

`.scratch/deploy-image-build-prereqs/`：
- `01-backend-image-needs-private-clp-artifacts.md` —— `Dockerfile.backend` 缺私有 `clp-*`
- `02-steam302-is-an-undocumented-deploy-prereq.md` —— Docker Hub 需 Steam302 代理
