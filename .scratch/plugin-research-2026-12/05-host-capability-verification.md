# 宿主能力复核：四份调研对主仓库源码的结论逐条验证

> 复核日期：2026-12-24  | 复核人：lead
> 方法：直接读 `backend/plugin/`（SDK）与 `backend/core/`（实现）源码，不采信调研文档的转述。
> 结论标记：`[事实]` = 已读源码确认；`[修正]` = 调研文档与源码不符；`[待验证]` = 需运行期实测。

---

## 0. 一句话结论

四份调研里"宿主 `RconService` 能不能复用"是全篇最关键的技术判断，复核结果是：

**协议层可以复用，命令层不能直接复用。** 宿主的 `RconProtocol.sendCommand()` 是"发一包、读一包、trim 返回"的最精简实现，
而它自己的运维路径（心跳、连通性测试）都在**发空命令**——这在 Minecraft 上恰恰是最危险的用法。详见 §1。

---

## 1. 宿主 RCON 实现现状（复核 MC 调研的 3 处差异）

### 1.1 源码事实

| 位置 | 代码 | 事实 |
|---|---|---|
| `rcon/RconProtocol.java:123-130` | `sendCommand()`：`buildPacket(id=2, EXECCOMMAND)` → `out.write()` → `out.flush()` → `readPacket()` **只读一次** → `parseBody().trim()` | `[事实]` **只读第一个包**，无多包拼接 |
| `rcon/RconProtocol.java:165-195` | `readPacket()`：循环读满 4 字节 length + length 字节 body，`length > 4096` 直接抛 `无效的数据包长度` | `[事实]` 读取端对分片是安全的（循环读）；但**size 上限 4096** |
| `rcon/RconProtocol.java:58-102` | `readAuthResponse()`：最多读 2 个包，跳过 `type != 2`，`id != requestId` 判失败 | `[事实]` **兼容 MC**（MC 无前置空包，直接回 type=2） |
| `rcon/RconConnectionManager.java:229-231` | `out = socket.getOutputStream(); out.write(authPacket); out.flush();` | `[事实]` 裸 `SocketOutputStream`，**无 BufferedOutputStream**，每次 `write(byte[])` 单次系统调用 |
| `rcon/RconConnectionManager.java:296` | 空闲清理心跳：`sendCommand(c.in, c.out, "")` | `[修正-高危]` **对 MC 会走空命令路径** |
| `rcon/RconExecutor.java:62` | `testConnection()`：`sendCommand(in, out, "")` | `[修正-高危]` 同上 |

### 1.2 对 MC 调研"3 处差异"的判定

| MC 调研结论 | 复核判定 | 依据 |
|---|---|---|
| **D1 必须整包单次写** | `[修正]` **宿主已经满足**，无需改 | 裸 socket 流 + 单次 `write(byte[])`，不存在缓冲合并。etzg 注释针对的是带缓冲的客户端 |
| **D2 哨兵语义不同（`Unknown request 0`）** | `[事实]` **真实存在且比调研描述的更严重** | 宿主只读一包；MC 长输出按 **4096 UTF-16 字符**分片，`list`（百人服）`help` `plugins` 会被截断。**宿主既不发哨兵也不拼接** |
| **D3 鉴权无前置空包** | `[修正]` **宿主天然兼容**，无需改 | `readAuthResponse` 已做"跳过非 type=2 包" |

### 1.3 新发现（四份调研都没提到，但对 MC 是一类风险）

> **`[事实]` 宿主会用"发空命令"来保活和测连通性（`RconConnectionManager.java:296`、`RconExecutor.java:62`）。**
>
> 在 Source RCON 上这是无害的 no-op；在 Minecraft 上，空命令会被 `CommandDispatcher` 解析成**不含命令名的语法错误**，
> 1.13+ 的 Brigadier 对空串的处理方式与"无输出"是否等价，**尚未实测** `[待验证]`。
> 若不等价，表现为：**连接被复用到第二次命令时状态错乱**，或日志里刷 `Unknown request`。
>
> 缓解：新 RCON 模式启用时，心跳/测活改用**无害真实命令**（MC: `list`；Source: 保持空命令），或改用不带副作用的探活（MC: Server List Ping）。

### 1.4 结论：改法

不建议另写一个 `MinecraftRconTransport`（违反 ADR-0016 传输层归 core 的约定）。建议在 `RconProtocol` 增加一个"方言"参数：

```java
// 概念签名（示意，非最终代码）
enum RconDialect { SOURCE, MINECRAFT }
String sendCommand(InputStream in, OutputStream out, String command, RconDialect dialect)
```

`MINECRAFT` 分支的算法应**照抄 itzg `rcon-cli` 的 `Execute()`**（已读源码核对，`rcon/rcon.go:115-173`）：

1. 写命令包（id=A）——**单次 write**；
2. 循环读包：跳过 `id != A` 的残留包，读到第一个 `id == A` 时把 body 追加并 `break`；
3. **此时才**写哨兵包（id=B, type=0, 空 body）——不能和命令包合并写；
4. 循环读包：`id == B` → 结束；`id == A` → 继续追加；
5. 哨兵阶段**每包重置读超时**；超时视为"服务端不回哨兵"，置 `noTerminator = true` 永久降级，返回已收到的内容。

> `[事实]` 第 5 点的 `noTerminator` 降级是 itzg 的原生设计，用来兼容不回哨兵的服务端。车载到宿主时同样需要这个开关。
>
> 另外 `readPacket()` 的 `length > 4096` 上限需要确认：MC 单个包 payload 可达 4096 UTF-16 字符（非 ASCII 时约 12 KiB），
> **size 字段本身可能超过 4096 字节**，会被现有校验直接判为非法 `[待验证]`。

---

## 2. 龙之谷调研的复用结论复核

| 调研结论 | 复核判定 | 依据 |
|---|---|---|
| 可从 dnf-tw 复制 `DbProfileSpec` | `[事实]` 成立 | 已读 `plugin-dnf-tw/.../extension/DbProfileSpec.java`：`dbHost="127.0.0.1"`、`dbPort=3306`、`tunnelMode="tunnel"`、`linkedInstanceId` 全对得上 |
| `dbHost` 默认 127.0.0.1 在 DN 场景是错的 | `[事实]` **风险成立** | DN 的 MSSQL 在 VM 客户机（`192.168.200.168:33578`）或 Wine 容器（`33579`），不在 SSH 主机上 |
| 只要改 datasource 两处 | `[待验证]` 偏乐观 | 分页语法（`LIMIT/OFFSET` → `OFFSET..FETCH`）、`nvarchar`、驱动与许可都要动 |

---

## 3. FiveM 调研的前提修正（已独立验证）

| 调研结论 | 复核判定 | 依据 |
|---|---|---|
| LinuxGSM 支持 FiveM | `[事实]` **成立，推翻了本任务书的前提** | 实测 `serverlist.csv` 含 `fivem,fivemserver,FiveM,ubuntu-26.04`；`config-lgsm/fivemserver/_default.cfg` HTTP 200，含 `startparameters="+exec ${servercfg}"`、`engine="cfx"`、`consolelog="${logdir}/console/${selfname}-console.log"` |
| FXServer RCON 是 UDP/Quake3 而非 Source RCON | `[事实]` 成立 | 官方文档明写 "FXServer RCon uses UDP"；源码 `RconOutOfBand.h` 解析 `密码 命令`，`WithOutOfBand.h` 走 UDP + `0xFFFFFFFF` 前缀 |

---

## 4. FreeKill 调研的版本边界修正

| 调研结论 | 复核判定 | 依据 |
|---|---|---|
| 管理 HTTP API 出现在 **0.1.16+** | `[修正]` 应为 **0.1.15+**（首个 tag 含该文件），但**首个带该文件的 release 是 0.1.16** | 按 tag 拉 `contents/src/server/admin/admin_http.cpp`：`v0.1.14`→404，`v0.1.15`→200，`v0.1.16`→200；引入提交 `db1099eb`(2026-07-28)；`v0.1.15` 无 release |
| UDP `fkGetDetail` 可用 | `[事实]` 在最新版 **0.1.17** 仍可用 | tag `0.1.17` 的 `src/network/server_socket.cpp` 含 `fkDetectServer` / `fkGetDetail,` / `substr(12)` / `um.getPlayers().size()` |
| `-p` 非法端口静默随机 | `[事实]` 成立 | `0.1.17` 的 `src/main.cpp`：`port<1024||port>65535` → `std::rand()%(65535-1024+1)+1024` |
| 控制台是 readline | `[事实]` 成立 | `0.1.17` 的 `src/server/admin/shell.cpp`：`prompt = "fk-asio> "`、`readline(prompt)` |
| 社区面板 FKWP 用 tmux+UDP | `[事实]` 成立 | `FreeKill-Web-Panel/src/utils.py`(971 行) 含 `tmux send-keys ... Enter;sleep 0.1;tmux capture-pane -peS`、`fkGetDetail,127.0.0.1`、`rmSpecialChar` |

---

## 5. 平台元数据实测（我的世界）

| 项 | 平台现状 | 外部实测 | 判定 |
|---|---|---|---|
| `minecraft.yml` version | `"1.20.1"` | 最新正式版 **26.4.1**（launchermeta `latest.release`，2026-12-17） | `[修正]` 严重过时 |
| `minecraft.yml` java | `">=17"` | 26.1+ 要求 Java 25 | `[修正]` 偏低（以第四份调研为准，本次未独立验证） |
| `mcb.yml` 端口 | `game: 25565 / query: 25566 / rcon: 25575` | 基岩版默认 **UDP 19132**，无 RCON | `[修正]` **整组端口错误** |
| PaperMC API | 平台未接 | `api.papermc.io/v2` → **HTTP 410 Gone**；`fill.papermc.io/v3` → **HTTP 200** | `[事实]` 实测确认 |
| itzg rcon-cli 协议注释 | — | `rcon.go` 原文含 "does not cope with a packet arriving in pieces" / "expects each read from the socket to give it exactly one packet" / "Source servers send an empty response packet ahead" | `[事实]` 实测确认 |

---

## 6. 需要运行期实测才能定论的项（汇总）

| # | 待验证项 | 影响插件 | 验证方式 |
|---|---|---|---|
| V1 | MC 收到**空命令**时是否报错/改变连接状态 | minecraft | 起一个 MC 容器，连发 `""` 与真实命令交替，看日志与返回 |
| V2 | MC 单包 `size` 字段是否会 >4096（触发宿主长度校验） | minecraft | 让服务器返回超长输出（`help` 多次/百人 `list`），抓包看 size |
| V3 | 龙之谷"在线"的真信号哪一个 | dn | 在线 10s / 下线 10s 各抓快照，对照 `GMServerState` / `P_GetListCCU` / 控制面 `PInfo` |
| V4 | FreeKill `lsroom`/`lsplayer` 在 0.1.17 的真实输出格式 | freekill | 起容器抓 `capture-pane` 原文 |
| V5 | FreeKill UDP 9527 在 Docker 桥接网络下加 `-p 9527:9527/udp` 是否可达 | freekill | 起容器实测 |
| V6 | 宿主 `RconService` 的方言语义开关是否影响 l4d2 回归 | 主仓库 | 加开关后跑 l4d2 UT + 一条真实 Source 服命令 |

---

## 7. 相关文档

- 调研产出目录：`.scratch/plugin-research-2026-12/`
- 插件登记表：`docs/plugins.md`
- 插件能力矩阵：`docs/plugins-capability-matrix.md`
- ADR-0016 RCON 宿主能力：`docs/design/adr/0016-rcon-host-capability.md`