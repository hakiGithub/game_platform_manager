# ADR-0034: 终端会话（PTY）与 WebSocket 帧协议的单一实现

| 字段 | 值 |
|------|----|
| 状态 | Accepted |
| 日期 | 2026-11-09 |
| 决策者 | User（架构评审 2026-11-07 票 02 实施） |
| 关联 | [ADR-0033](0033-container-identity.md)（容器身份，控制台解析容器依赖它） |
| Supersedes | 无 |

## 背景（Context）

### 六份 handler，六套会话

`websocket/` 包下六个 handler 各自声明一份帧类型、一份发送方法、一份错误发送、一份传输错误处理。grep 实测（改造前）：

| 重复项 | 份数 |
|---|---|
| 内部类 `WsMessage` | 6 |
| `private sendMessage` / `sendErrorMessage` | 6 + 6 |
| `handleTransportError` 覆写 | 6 |
| `new ObjectMapper()` | 含会话内部类共 12 处 |
| 手写 `path.split("/")` 提取器 | 6 |
| 私有会话类各含同款读取循环 | 4 |

四个私有会话类（`SshConnection`、`DockerExecSession`、`ConsoleConnection`、attach 会话）各持有同一段约 150 行的职责：开通道、起 `is.available()>0` 轮询读取线程（`Thread.sleep(10)`、1024 字节缓冲）、在 `synchronized(session)` 下串行推 TextMessage、拆通道。

### 副本之间的差异不是意图，是 bug

- `SshConnection.sendMessage` 是唯一**没有**加锁的，而它的读取线程也在并发写 → Tomcat 抛 `TEXT_PARTIAL_WRITING`
- `DockerExecSession` 没有 `input` 分支，而前端 `DockerTerminal.vue` 发的正是 `{type:"input"}` → 每次按键被 `log.warn("未知的消息类型")` 静默丢弃
- resize 有三套互不兼容的解析：容错的 `readDimension`、会因字符串丢 NPE 的 `(Number)` 强转、Ssh 的「先顶层、否则再解析 data 里 JSON」混合式
- 心跳同时是裸文本 `"ping"` 和 `{type:"ping"}`，两者都只因每个 handler 各自特判才被接受
- `SshConnection.resizeTerminal` 是**字面意义的空实现**，注释称「MINA 2.x 不支持」；而同包的容器控制台早已用 `sendWindowChange` 做成同一件事

### `DockerExecConnector` 是假 seam

它的 javadoc 声称「统一 … 避免两处各写一套 pty/TERM 配置」，实际共享的只有启动字符串与一个 6 行 resize；会话生命周期、读取循环、帧写出全部还在下游各写一遍。它是**助手**，不是 module。

### 两个零引用死文件

- `DockerAttachWebSocketHandler`（305 行）：`frontend/src` 对 `/attach` 的 grep 为 **0**，无 PTY、无 resize、无测试
- `frontend/src/components/docker/DockerTerminal.vue`（406 行）：改造前**确实**有一个 importer（`views/docker/container.vue`），但它说的是后端从不接受的方言（`input`、`message.message`），且与实例控制台功能重复

## 决策（Decision）

### 决策 1：`PtySession` 拥有会话生命周期，只有一份

```java
PtySession(channel, frameSink, executor)
  write(text) / resize(cols, rows) / send(frame) / close()
```

三条不变量收归一处：

1. **至多一个写出者**——所有出站帧经 handler 的 `send` 走同一把 session 锁
2. **读取循环只有一份**——stdout + stderr 同线程轮询，退出条件统一
3. **关闭顺序固定**——停止标志 → 取消读取线程 → 关通道；SSH 释放由调用方包一层

「怎么开通道」（ssh shell / docker exec -it / docker logs -f）是**启动策略**，不进 `PtySession`。

### 决策 2：`PtySession` 不自己序列化帧

初版让 `PtySession` 持有 `ObjectMapper` 并自己 `synchronized` 写 session——这等于再造一份发送出口，与 `AbstractWebSocketHandler.send` 重复。改为构造时注入 `Consumer<WsFrame> frameSink`，序列化与加锁只留在 handler 基类那一处。

*这是实施过程中的一次自我修正，记录在此以免后来者又把它「优化」回去。*

### 决策 3：`AbstractWebSocketHandler` 收归路由/分帧/注册/传输错误

六个 handler 的公共骨架抽成一个模板方法基类：

| 原重复项 | 现状 |
|---|---|
| `WsMessage` × 6 | `WsFrame` record × 1 |
| `sendMessage` / `sendErrorMessage` × 6+6 | `send(session, frame)` × 1 |
| `handleTransportError` × 6 | 基类 × 1（含正常断开判定） |
| `path.split("/")` × 6 | `WsHandshakeInterceptor` × 1 |
| `new ObjectMapper()` × 12 | 注入 Spring 的共享实例 |

子类只剩两个钩子：`onOpen(session, pathVariables)` 与 `onFrame(session, frame)`。

### 决策 4：`input` 与 `command` 在 PTY 层等价

两条方言历史并存：`input` 是逐键字节（xterm `onData`），`command` 是整条命令（旧控制台）。到 PTY 都是「写原始字节」，因此两个 handler 同时接受，差异只在前端是否补换行。这条消除了「按键被静默丢弃」的真实 bug。

### 决策 5：resize 只有一套解析

`AbstractWebSocketHandler` 的帧解析把 `cols`/`rows` 归一为 `Integer`（容忍 Number 与数字字符串），非法值退化为 `null`，由 `resizeCols/resizeRows` 兜默认值。`PtySession.resize` 对非法尺寸直接返回 false，不下发 0 给远端。

### 决策 6：删除两个死文件

- `DockerAttachWebSocketHandler` + 其路由注册：零前端引用
- `DockerTerminal.vue`：功能被实例控制台覆盖，且方言不被后端接受。替换为 `ContainerExecTerminal.vue`，后者走 `websocket.js` 的 `createContainerExec` 工厂

## 后果（Consequences）

**收益**

- 六个 handler 合计从 2377 行降到 1587 行（含新增的 4 个共享模块）
- `SshConnection` 缺锁、`DockerExecSession` 丢 `input`、三套 resize 解析——三个真实 bug 一并消失
- 控制台测试的 mock 从 10 个降到 0（纯逻辑测试）+ 2 个（PTY 行为测试）
- 前端不再有裸 `new WebSocket(`，含 `DockerLogViewer.vue`

**代价**

- `DockerLogsWebSocketHandler` 仍保留自己的行读取循环：`docker logs -f` 是行式输出，与 PTY 的字节流语义不同，强行塞进 `PtySession` 会带来两套分支。它的读取循环与帧协议仍走基类。
- 删除 `DockerTerminal.vue` 属于**用户可见变更**：容器详情页的「终端」Tab 现在用新组件（外观与交互一致，且按键真正生效）。

## 验证

- `InstanceConsoleWebSocketHandlerTest`：8 例（元数据合并顺序、双心跳方言、resize 容错、非 JSON 兜底、`input`/`command` 等价、resize 真正落地 `sendWindowChange`、非法尺寸不下发）
- `WsHandshakeInterceptorTest`：6 例（五种端点 + 无法识别路径）
- `core` 全量 **897 例，0 失败**
- 前端 `vite build` 通过；`vitest` 604 例中 603 通过（`host.test.js` 1 例超时）
