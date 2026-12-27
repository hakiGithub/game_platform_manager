# 龙之谷（Dragon Nest）私服调研 — 为 `plugin-dn` 提供事实依据

> 调研日期：2026-12-24（Asia/Shanghai）
> 范围：本机 `F:\game\dn\50` 现有资产（客户端 + VMware 服务端 + 迁移工程）+ 公网生态资料
> 目标读者：准备开发 `plugin-dn`（GPM 插件，Java Spring Boot 3.2 / PF4J / Wujie 微前端）的开发者
>
> **证据分级约定**
> - `[确认]` = 本地文件实测 / 反汇编实证 / 官方二进制字符串 / 权威论坛贴直接可见
> - `[推测]` = 由多条间接证据推得，或来自单一非权威来源，落地前必须实测
> - 每条结论后附证据（本地绝对路径，或外链）
>
> **本次调研为只读**：未修改 `F:\game\dn\50` 下任何文件，未启动/停止任何服务或虚拟机。

---

## 0. 结论摘要

### 0.1 一句话路线判断

**龙之谷走「直连 MSSQL + 服务端控制面协议」双通道，路线与 `plugin-dnf-tw` 高度同构，可以复用其 80% 的骨架（`DbProfileSpec` + `SshTunnelService` + `GameDbManager`），差异集中在三处：数据库是 SQL Server 而非 MySQL、多了一套明文 TCP 控制面（8500/8501/8510）、以及「在线/踢人」缺少现成的事后通道。**

| 结论 | 判定 | 依据 |
|---|---|---|
| 服务端是 **多进程 MSSQL 型 Windows 栈**，不是单 EXE | `[确认]` | VM 内 `tasklist` 实测 7 个 `DN*Server*.exe` + `ServiceManagerExD` + `NetLauncherD`（`analysis/sql-migration-20261220/incoming/vm-sql-inventory.txt`） |
| 数据库是 **SQL Server 2014**，端口 **33578**（非默认 1433） | `[确认]` | `DNDB.ini` / `DNLogin.ini` / `ServerStruct.xml` 全部写 33578；`vm-sql-databases.txt` 显示 `MSSQL12.MSSQLSERVER` |
| 关键库共 **5 个**：`DNMembership` / `DNWorld` / `DNGSM` / `DNStaging` / `DNServerLog` | `[确认]` | 七服二进制与备份清单双重确认（`srvroot/D/shujuk/*.bak` 5 个文件） |
| **注册、点券、发邮件（含物品）三条已在事务里实测跑通** | `[确认]` | `analysis/gm-audit-20261221/GM与注册能力排查.md` §3.3/§6.1/§4.1 |
| 游戏内 GM 指令 **175 条**（Game）/ 174 条（Village） | `[确认]` | 二进制 UTF-16 字符串提取，`analysis/gm-audit-20261221/ingame-commands.csv` |
| 客户端↔服务端协议 **明文**，3 字节头，载荷位流 | `[确认]` | `.agents/skills/dn-client-debug/references/capture.md` §包格式（反汇编实证） |
| 管理面协议 **明文**，有现成 Python 实现可直接对照 | `[确认]` | `smex/docs/8500-protocol.md` + `wine-docker/smex/protocol.py` |
| **原版没有任何可运行的 GM 网站/后台** | `[确认]` | 全盘 MFT 筛查，`DNGSM` 57 张表全 0 行（`GM与注册能力排查.md` §7） |
| 「踢下线 / 在线列表」**没有可信的现成 DB 过程签名** | `[推测]` | 过程名存在（`P_GetListConnectedCharacter` 等）但参数签名未导出，见 §3.1 |
| 平台 4 种部署形态都不适配 → 需要「外部已托管实例」模型 | `[确认]` | 见 §5 |

### 0.2 给 `plugin-dn` 的落地建议（按风险从低到高）

1. **一期只做只读 + 低风险写**：仪表盘、账号查询、角色查询、日志查询、备份。
2. **二期做已验证的写操作**：注册（`__NX__CreateAccount`）、点券（`P_ModCashBalance`）、发邮件物品（`P_SendDOLISMail`）、封禁（`P_AddRestraint`）。
3. **三期才碰在线/踢人**：先实测出通道，再实现。
4. **不要做**：直接 `INSERT` 进 `Mails`/`MaterializedItems`/`Accounts`，或依赖旧教程的 `UPDATE ... SET cash=`。

### 0.3 代码复用清单（一句话版）

可以直接从 `../plugin-dnf-tw` 复制并改名的文件：
`DbProfileSpec.java`、`DbConnection.java`、`InstanceDbResolver.java`、`GameDatabases.java`（改方法名）、`GameDbManager.java`（**只改 datasource 两处**）。
其余 `*Service.java` 需要重写 SQL（方言差异）。详见 §2.6。

---

## 1. 本地资产盘点

### 1.1 目录树摘要（`F:\game\dn\50`，两层深度）

```
F:\game\dn\50\
├─ 50附魔服务端.zip / 50附魔DN6职业客户端.zip     原始包（12.75 GB / 5.02 GB）
├─ 50附魔服务端\...\【龙之谷】专用服务端.vmx        ★ VMware 整机镜像（服务端唯一完整材料）
├─ 50附魔DN6职业客户端\...\                       ★ 客户端（DragonNest.exe + Resource00..09.pak）
├─ 龙之谷50附魔端安装和GM教学\...\                 ★ 安装视频 + GM 视频 + 龙之谷通用GM命令.txt
├─ 00-总览.md / 部署说明.md / 配置文件说明.md      项目自带文档（质量高，可直接引用）
├─ 客户端通信逆向分析.md / 服务端ServiceManagerEx逆向分析.md / 登录器逆向分析.md / pak格式逆向分析.md
├─ rev\                                          逆向证据区（VM 共享目录指向这里）
│  ├─ share\                                     从客户机取出的服务端 Config/System/exe
│  │  ├─ DNLogin.ini DNGame.ini DNDB.ini DNGSM…   ★ 真实服务端配置（含端口/SQL 账号）
│  │  ├─ ServiceManagerExD.exe / NetLauncherD.exe ★ 管理面可执行文件
│  │  └─ ICE.dll                                  网络库
│  └─ hook\ / codex\                              hook 源码、逐日逆向报告
├─ smex\                                         ★ ServiceManagerExD 的 Python 重写工程
│  ├─ smex\protocol.py / supervisor.py / panel.py 可直接复用的协议与进程管理实现
│  ├─ docs\8500-protocol.md                       ★ 管理面协议规格（14 条指令复验）
│  └─ srv\                                       服务端基准树（exe + Config + System）
├─ srvroot\D\server\ + shujuk\                   客机取证快照 + 5 个数据库 .bak
├─ analysis\                                     ★ 本调研最重要的证据区
│  ├─ gm-audit-20261221\                          GM/注册能力排查 + 库对象清单 + 过程定义导出
│  ├─ sql-migration-20261220\                     VM→MSSQL 容器迁移，含 vm-sql-inventory.txt
│  ├─ vm-live-20261220\ / vm-live-internal-…\     真实客户端流量 pcapng + 包长序列
│  └─ tcp-compare-20261214\                       登录/频道分派流程逐包对照
├─ wine-docker\                                  ★ 已验证的 Docker(Wine+MSSQL) 化栈
│  ├─ docker-compose.yml                          db(33579) + dndb(18650 面板) 两容器
│  ├─ migration.case.md                          迁移全过程记录（24 KB，必读）
│  └─ smex\                                      容器内面板与协议（比 smex/ 更新）
├─ release\dn50-wine\                            发布产物
├─ _archive\ / _compact\ / stage1..3\            历史归档
└─ docker\ / wine-docker\scripts\                 一次性探针脚本
```

> 目录职责权威说明见 `F:\game\dn\50\docs\项目整理索引.md`。

### 1.2 客户端事实

| 项 | 值 | 证据 |
|---|---|---|
| 客户端版本 | `Version 11` | `F:\game\dn\50\配置文件说明.md` §1.3（`Version.cfg` 逐字节读出 `56 65 72 73 69 6F 6E 20 31 31 0D 0A 00`） |
| 主程序 | `DragonNest.exe`，PE32，17,330,520 B，ImageBase `0x400000` | `.agents/skills/dn-client-debug/references/addresses.md` §0 |
| 资源包 | `Resource00.pak` ~ `Resource09.pak`，共 ~5.36 GB，按序号加载，上限 100 | `配置文件说明.md` §1.5 |
| 启动方式 | `DragonNest.exe /ip:<ip> /port:<port>[/Lver:N][/use_packing]` | `配置文件说明.md` §1.1；外链同样给出该命令行形态 |
| 反作弊 | nProtect（`HSBGen.log` / `SecureEngineConfig.ini`） | `配置文件说明.md` §1.4 |
| 补丁站 | `LocalURL.ini` 指向作者公网 `http://115.238.251.207:300/...`，**已失效** | `配置文件说明.md` §1.2（日志实证 `Launcher初始化失败!(E5)`） |

### 1.3 服务端（VMware）事实

| 项 | 值 | 证据 |
|---|---|---|
| 虚拟机 | 「龙之谷50附魔端」，`windows7srv-64`（Server 2008 R2 x64），2 vCPU / 4096 MB / e1000 / NAT | `配置文件说明.md` §3.1（逐行读 `.vmx`） |
| 客户机 IP | `192.168.200.168`（VMnet8 NAT，网关 192.168.200.2） | `.vmx` 的 `annotation`；`单机登录器.bat` |
| 快照 | 唯一快照名「龙之谷」 | `.vmsd` |
| 服务端根目录 | `D:\Server\` | 防火墙日志 + MFT 筛查 |
| 数据库 | **SQL Server 2014**（`MSSQL12.MSSQLSERVER`），监听 **33578** | `analysis/sql-migration-20261220/incoming/vm-sql-inventory.txt` |

### 1.4 现状：本机当前**没有运行中的龙之谷服务**

实测 2026-12-24：`14300` / `18650` / `33578` / `33579` 全部不可连；WSL Docker 里也没有龙之谷容器。
→ **所有「实测确认」的结论都来自既有分析产物（事务回滚测试、pcap、tasklist 快照），本次未新增动态验证。**
（证据：本次 `Test-NetConnection` 全 False；`wsl -d Ubuntu-22.04 -e docker ps` 仅 5 个无关容器）

---

## 2. 通信路线

### 2.1 服务端进程 / 端口全表 `[确认]`

**VM 内 `tasklist` + `netstat` 实拍**（`analysis/sql-migration-20261220/incoming/vm-sql-inventory.txt`）：

| 进程 | 路径 | 监听端口（实拍） |
|---|---|---|
| `sqlservr` (PID 1684) | `C:\Program Files\Microsoft SQL Server\MSSQL12.MSSQLSERVER\...\sqlservr.exe` | **33578** |
| `ServiceManagerExD` (3280) | `D:\Server\ServiceManagerExD.exe` | **8501**（实拍）；配置声明还应有 8500/8510/8600/8650 |
| `DNLoginServerH64_TW` (2848) | `D:\Server\` | **14300** |
| `DNVillageServerRH64_TW` (768) | `D:\Server\` | **14400** |
| `DNGameServerH64_TW` (3156) | `D:\Server\` | **14500** |
| `DNMasterServer64_TW` (1708) | `D:\Server\` | 监听 8000/9000（由 `DNMaster.ini` 声明，实拍未列出该行） |
| `DNDBServer64_TW` (2728) | `D:\Server\` | 26000 |
| `DNCashServer64_TW` (2568) | `D:\Server\` | 12600 |
| `DNLogServer64_TW` (1900) | `D:\Server\` | 30000 |
| `NetLauncherD` (3136) | `D:\Server\NetLauncherD.exe` | 无（主动连 8500） |
| `mysqld` (3360) | `D:\phpStudy\MySQL\bin\mysqld.exe` | **3306**（phpStudy 残留，**与龙之谷业务无关**） |

**完整端口表**（`F:\game\dn\50\smex\srv\System\ServerStruct.xml` + 各 `*.ini`，`[确认]`）：

| 端口 | 配置键 | 协议 | 用途 |
|---|---|---|---|
| 14300 | `LoginClientPort` | TCP | 玩家 → 登录服（客户端 `/port:` 指这里） |
| 14400 | `VillageClientPort` | TCP | 玩家 → 村庄服 |
| 14500 | `GameClientPortTCP` | TCP | 玩家 → 游戏服（TCP 回退） |
| **15100–15103+** | `GameClientPortUDP` / `StartPort` | **UDP (RUDP)** | 游戏服战斗/同步主通道，多端口。`DNGame.ini`: `StartPort=15100` |
| 7000 | `LoginMasterPort` | TCP | Master → Login |
| 8000 / 9000 | `VillageAcceptPort` / `GameAcceptPort` | TCP | Master 接受 Village / Game 注册 |
| 12600 | `CashPort` | TCP | Cash 服 |
| 26000 | `DBPort` | TCP | DB 中间件服 |
| 30000 | `LogPort` | TCP | 日志服 |
| 8500 / 8501 / 8510 | `NetLauncherPort` / `ServicePort` / `ServicePatcherPort` | TCP | ServiceManager 控制面 |
| 8600 / 8650 | `GSMPort` / `MonitorPort` | TCP | 子服注册 / ServiceMonitor |
| **33578** | `[DB_*] DBPort` | TCP | **MSSQL** |

> **UDP 端口的坑** `[确认 + 推测]`：论坛实测日志里游戏服会打印 `Open RUDP Port 15100` … `15103`，且「UDP 端口按进图随机」；有人实测需放行 `15101-15110` 才能进全部地图。
> 见 [Lv80 Cap Archive p3](https://forum.ragezone.com/threads/dragon-nest-lv80-cap-archive-reupload.1218385/page-3)、[Need Help to Change DNVillage IP](https://forum.ragezone.com/threads/need-help-to-change-dnvillage-ip.1229088/)（后者提到 `UDP 14500-16000`）。
> **本端实际范围未实测**，`DNGame.ini` 只给了 `StartPort=15100`，没有给数量上限。

### 2.2 通道对比表

| 通道 | 鉴权 | 能力覆盖 | 实现成本 | 与 dnf-tw 路线的异同 |
|---|---|---|---|---|
| **A. 直连 MSSQL（33578）** | SQL 登录 `DragonNest` / `db_owner` | 账号、角色、物品、邮件、封禁、审计、日志、GM 权限 —— **覆盖绝大多数管理功能** | **低**。JDBC + MS SQL Driver，从 `dnf-tw` 抄 90% | **同构**。差异：SQL Server 而非 MySQL；5 个库而非 5 个；端口非默认；需 `sshTunnel` 或直连 |
| **B. 管理面 TCP（8500/8501/8510/8600/8650）** | 明文，无握手魔数；Monitor 侧用户名+固定口令 | 进程启动/停止/重启、公告、补丁、频道控制、`userban` —— **服生命周期与在线控制** | **中**。协议有现成 Python 实现；Java 侧要重写 | **dnf-tw 没有**。这是龙之谷独有的「服务端控制面」 |
| **C. 游戏协议（14300/14400/14500/UDP 15100+）** | 登录包 | 理论上一切 | **极高**。位流编码 + 分派只在运行期 + GameGuard | dnf-tw 也没走这条路。**不推荐** |
| **D. 游戏内 GM 指令（175 条）** | `AccountLevelCode=99` + GM 角色在线 | `/makeitem` `/makecoin` `/go` `/notice` `/userban` `/cheatset` … | **中**（需要「以 GM 身份发包」，即走 C 通道） | dnf-tw 同类需求走 DB；龙之谷有两条路 |
| **E. 服务端插件/DLL 注入** | 无 | 可加任意 HTTP 接口 | **极高**，且要改 2016 年的闭源 PE | dnf-tw 无此路（也没有必要） |

### 2.3 通道 A：直连 MSSQL

#### 2.3.1 连接参数 `[确认]`

`F:\game\dn\50\rev\share\DNDB.ini`（真实服务端配置，非教程）：

```ini
[Connection]
AcceptPort = 26000
[DB_DNMembership]
DBIP = 127.0.0.1
DBPort = 33578
DBID = DragonNest
DBName = DNMembership
[DB_DNWorld]
WorldID1 = 1
DBName1 = DNWorld
```

- 端口 **33578**（非 1433），SQL 登录名 **`DragonNest`**。
- 口令：`wine-docker/docker-compose.yml` 里作为可覆写默认值出现 `1Bd441a631s62ffd441a`，`docker/db-init.sh` 会把它设置给 `DragonNest` 登录 `[确认]`。
  原 VM 的口令与 `NetLauncherD.exe` 内的连接串口令不一致（见 §7 风险 R5），**上线前必须现场核实**。
- `ServerStruct.xml` 里还有 `DNGSM` 与 `DNStaging`，但 `DNLogin.ini`/`DNDB.ini` 只配了 Membership/World（GSM 由 ServiceManager 自己用）。

#### 2.3.2 库清单 `[确认]`

VM 内 `sys.databases` 实拍（`analysis/sql-migration-20261220/incoming/vm-sql-databases.txt`）：

| 库 | 兼容级别 | 数据文件 | 说明 |
|---|---|---|---|
| `DNMembership` | 100 | 3 × .ndf (104 MB each) | **账号**（含 `Characters` 影子表、付费、封禁、活动） |
| `DNWorld` | 100 | 3 × .ndf (64 MB each) | **角色世界**（物品、邮件、公会、PvP） |
| `DNGSM` | 100 | 224 MB | 原版 GSM 后台 schema（**57 表全空**） |
| `DNStaging` | 100 | 40 MB + ndf | 跑批/中间层 |
| `DNServerLog` | 100 | 40 MB | 服务端日志（按日分表） |
| `190acc/190bbg/190game/190pub/190web` | 100 | 4~57 MB | **与龙之谷无关**（`.mdf` 名与 DN 命名体系不符）。`190game` 有 9.6 GB 日志，但业务二进制不引用，判定为非 DN 库 `[推测]` |

> 只有 **5 个** DN 库参与备份/还原（`srvroot\D\shujuk\` 下恰好 5 个 `.bak`：`dngsm` / `dnmembership` / `dnserverlog` / `dnstaging` / `dnworld`）。`190*` 不在备份内 → 佐证其非 DN 业务库。

### 2.4 通道 B：管理面明文 TCP `[确认]`

**权威规格：`F:\game\dn\50\smex\docs\8500-protocol.md`（14 条指令 + 两张表复验通过）**

两层结构：

```
传输层  [u16 total_len][u16 cmd][payload]          ; 普通包，头 4 字节
组包    [u16 total_len][u8 mcmd][u8 scmd][u8 retcode][payload]  ; 头 5 字节
业务层  payload = ASCII 文本  msg=<类型>,<字段>,...
```

9 类业务消息：`PInfo` / `pInfo` / `SInfo` / `WInfo` / `NInfo` / `PatchFail` / `RequestFileList` / `ServiceClose` / `Farm`。

- **进程状态由 `msg=PInfo,<sid>,{Online|Offline|Terminated|Create}` 主动上报** —— 这天然是「服务端在线监控」的数据源。
- 87 条控制台命令（`start`/`stopall`/`notice*`/`userban*`/`channelcontrol`…）是**控制台命令行**，不是网络报文；能否用 `msg=` 复用**未确认**（同文档 §3、§6）。
- **可复用代码**：`F:\game\dn\50\wine-docker\smex\protocol.py`（`MainPacket` / `GroupPacket` / `decode_stream`）与 `registry.py`。

**重要修正**：早期 `服务端ServiceManagerEx逆向分析.md` 认为头是 `u16 wLen + u8 MCMD + u8 SCMD`（4 字节）；
`smex/docs/8500-protocol.md` 用 14 条指令复验后修正为**外层 `u16 cmd`**。
→ **以 `smex/docs/8500-protocol.md` 为准**，旧文档 §二 的 4 字节头结论对 8500/8501 不成立。

### 2.5 通道 C：游戏协议 `[确认]`

来自 `dn-client-debug` 技能（`references/capture.md`，反汇编实证 ★5）：

```
外层包:  +0 u16 wLen (含 3 字节头)   +2 u8 kind   +3 载荷（位流）
kind==2: 子帧容器，子帧 = [u16 子wLen(含5字节头)] + 载荷
```

- **明文，无加密**（`CCryptoPacket` 未实例化）。
- 分派：`0x790AA0` 收包入口 → 8 类「消息种类」表 `0x790D24` → 各 Task 的 vtable 槽。
- `CDnBridgeTask` 的 21 个 msgid 已被完整闭环（`addresses.md` §4.2）；Login/Party/Game/Village 的 msgid→槽号**只在运行期可确定**（三条静态路线全被排除，`addresses.md` §4.3）。
- **对 GM 插件的意义：这条路不划算。** 要做「以 GM 身份执行 `/makeitem`」，必须先完整实现登录握手 + 位流编码，成本远高于直接调 DB 过程。

### 2.6 dnf-tw 路线对照（关键）

> 源码仓库与主仓库同级：`D:\program\ai\gpm-workspace\plugin-dnf-tw\`（**不在主仓库内**，见主仓库 `AGENTS.md`）。
> 下引结论均取**源码**，非 jar 反编译。

`D:\program\ai\gpm-workspace\plugin-dnf-tw\src\main\java\com\gameplatform\plugin\dnftw\extension\DbProfileSpec.java`（`[确认]` 原文）：

```java
@Data
public class DbProfileSpec {
    private String  dbHost = "127.0.0.1";   // 直连=实际地址；隧道=SSH 远端目标（远端机视角）
    private Integer dbPort = 3306;
    private String  dbUser = "root";
    private String  dbPassword;
    private String  tunnelMode = "tunnel";  // tunnel（默认）| direct
    private String  sshHost;
    private Integer sshPort = 22;
    private String  sshUser;
    private String  sshPassword;
    private String  sshPrivateKey;
    private Long    linkedInstanceId;       // 关联后该实例请求一律走本档案（接管语义）
}
```

`gamedb\DbConnection.java` 是 **record**，三个静态工厂 + `signature()`（SHA-256 前 16 hex，作为连接池失效判据）：

| 工厂 | 语义 |
|---|---|
| `forInstance(instanceId, hostId, host, port, user, password)` | 自动解析，`tunnel=true`，走平台已登记主机的 SSH 隧道 |
| `forProfileTunnel(profileId, SshEndpoint, remoteHost, port, user, password)` | 连接档案 + 隧道（宿主未登记端点） |
| `forProfileDirect(profileId, host, port, user, password)` | 连接档案 + 直连 |

**结论：`plugin-dn` 应**原样复用**`DbProfileSpec` / `DbConnection` / `InstanceDbResolver` 三件套，只替换 datasource 构造与 SQL 方言。**

必须改的具体位置（逐个 bite-sized）：

| 位置 | dnf-tw 现状 `[确认]` | plugin-dn 需改成 |
|---|---|---|
| `GameDbManager.java:4` | `import com.mysql.cj.jdbc.MysqlDataSource;` | `com.microsoft.sqlserver.jdbc.SQLServerDataSource` |
| `GameDbManager.java:206-211` | `MysqlDataSource` + `jdbc:mysql://%s:%d/%s?useUnicode=...&useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai&rewriteBatchedStatements=true` | `SQLServerDataSource` + `jdbc:sqlserver://host:33578;databaseName=DNMembership;encrypt=false;trustServerCertificate=true` |
| `GameDbManager` 的 6 个 `JdbcTemplate` 方法 | `dTaiwan()` / `taiwanCain()` / `taiwanCain2nd()` / `taiwanBilling()` / `taiwanLogin()` | 换成 `dnMembership()` / `dnWorld()` / `dnGsm()` / `dnStaging()` / `dnServerLog()` |
| 各 `*Service.java` 分页 | `LIMIT ? OFFSET ?`（MySQL 方言，至少 7 处：`AccountService`/`RoleService`/`ActivityService`/`OnlineService`/`PvfDictionaryService`/`AuctionService`） | `ORDER BY ... OFFSET ? ROWS FETCH NEXT ? ROWS ONLY`（SQL Server 2012+） |
| `pom.xml` | shade `com.mysql:mysql-connector-j` | shade `com.microsoft.sqlserver:mssql-jdbc`（**注意 Microsoft 再分发许可**，见 R6） |
| 字符串拼接 | MySQL 默认不区分大小写 | SQL Server 的 `LIKE` 排序规则取决于列 collation，可能要显式 `COLLATE` |

**可以照抄、几乎不用改的部分**（这是 dnf-tw 最值钱的经验）：

1. **`DbConnection.signature()` 连接池失效判据** —— 改密码/端口/SSH 后自动重建池。注释里还留着一个坑：**不能用 `SshEndpoint.toString()`**（已脱敏，凭据变更不产生签名变化）。
2. **Hikari 池参数**：`connectionTimeout=30s`（隧道建连实测 ~5s）、`keepaliveTime=60s`、`maxLifetime=240s`（规避「取出即死」陈旧连接）。
3. **类加载器隔离坑**（`GameDbManager` 注释原文）：Hikari 由宿主提供，走 `DriverManager` 时看不到插件 shaded 的驱动会报 `No suitable driver`；**必须在插件自己的类里直接 `new XxxDataSource()` 交给 Hikari 包装**。这条对 `mssql-jdbc` 同样成立。
4. **`remoteHost` 语义**（`SshTunnelService` SDK 原文）：`openByHost(hostId, remoteHost, remotePort)` 的 `remoteHost` 是**从 SSH 主机视角可达**的地址。
   → **龙之谷的关键适配**：MSSQL 一般**不在** SSH 主机上（在 VMware 客户机 `192.168.200.168` 里，或 Wine 容器的 `db` 容器里）。
   `dbHost` 应填 **`192.168.200.168`**（VM 场景）或 **`127.0.0.1` / 容器名**（Wine 宿主机场景），**不能默认 `127.0.0.1`** —— 这是与 dnf-tw 最容易踩错的一处默认值。

| dnf-tw 有的 | plugin-dn 需要的差异 |
|---|---|
| 单一 MySQL 驱动 shade 进 jar | 换 `mssql-jdbc` + 改 `GameDbManager` 两处 |
| 5 个 MySQL 库（同实例 `taiwan_*`） | 5 个 SQL Server 库（同实例不同 DB name） |
| 连接档案可「关联实例即接管」 | **同样适用**，但 DN 的实例往往是 `external`（§5.4） |
| 无控制面 | **新增** 8500/8501 控制面客户端（服生命周期与在线状态） |
| 在线列表走 MySQL `accounts` 表 | **需要新方案**（见 §3.1） |

---

## 3. 功能落地清单

> 「通道」列用 §2.2 的 A~E 编号。**风险**列标注 `[确认]` 已实测 / `[推测]` 未实测。

| 功能 | 通道 | 具体表 / 过程 / 命令 | 风险 |
|---|---|---|---|
| **在线玩家 / 在线角色列表** | A（弱）+ B（强） | DB：`DNMembership.dbo.P_GetListConnectedCharacter`、`P_GetListCCU`、`P_GetListCUCount`、`P_CheckConnection`、`ClientIPConnectCounts`、`AccountLoginLogs0/1/2`（过程名 `[确认]` 存在，**参数签名未导出** `[推测]`）。控制面：`msg=PInfo,<sid>,Online,...` 拿到每进程在线数 | **高**。实拍做了大量「读」但**没有任何写，所以无法从库里静态判断哪个信号是真在线**。⚠ 不要直接 `SELECT * FROM DNWorld.dbo.Characters WHERE LastLoginDate>…` 当在线列表（含下线未更新） |
| **进程级在线数 / 房间数** | A | `DNWorld.dbo.GMServerState`（列 `UserCount`、`RoomCount`、`PStatus`、`SStatus`、`SID`、`ProcessType`），写入过程 `P_AddGMServerState` `[确认]` | **低**（纯读）。但该表依赖原版 GSM 上报，**本端是否有人在写未验证** |
| **角色查询** | A | `DNWorld.dbo.Characters`（`CharacterID`/`CharacterName`/`CharacterLevel`/`JobCode`/`AccountLevelCode`/`DeleteFlag`/`LastLoginDate`…）、视图 `V_Characters`、过程 `P_GetCharacter2` / `P_GetListCharacter2` / `P_GetListCharacterByAccount` | 低 |
| **封禁 / 解封（账号/角色）** | A | `DNMembership.dbo.P_AddRestraint`（`@inyRestraintTargetCode` 1=账号 2=角色；`@inyRestraintTypeCode` **1=登录阻断 2=聊天阻断 3=交易阻断**）、`P_CancelRestraint`、`P_GetListRestraintForAccount/ForCharacter`、`Restraints` 表 `[确认 定义]` | 中。**持久化写入未实测**；`DNGSM.dbo.RestraintReasons` 当前为空，需先备原因字典 |
| **封 IP** | A | `P_AddBlockedIP` / `P_DelBlockedIP` / `P_AddBlockedIPException` / `BlockedIPs` / `TemporaryBlock` / `TemporaryOpenedIPs` `[确认 定义]` | 中。`P_Login` 里 IP 拦截是**首道校验**，封错直接全服登不上 |
| **角色封禁（库级）** | A | `DNWorld.dbo.P_AddBlockedCharacter` / `P_DelBlockedCharacter` / `P_GetListBlockedCharacter`，表 `BlockedCharacters` `[确认]` | 中 |
| **踢下线** | **未查到可靠通道** | 库内无「会话终止」过程；游戏内 `/userban` 是封禁不是踢人；控制面有 `userban` 控制台命令但报文映射未确认 | **高 —— 见 §7 R1**。备选：改 `Accounts.LockFlag=1` 或加 Restraint，让**下次**登录被拒（等效「踢+封」） `[推测]` |
| **邮件发金币** | A | `DNWorld.dbo.P_SendDOLISMail` `@inyReceiverTarget=2` + `@vchCharacterIDs` + `@inbAttachCoin` **已实测 rc=0** `[确认]` | 低（有回滚实测） |
| **邮件发物品** | A | 同上，`@intItemID1..5` + `@insItemCount1..5`（最多 5 组，数量 0 → 返回 103407）**已实测生成 `Mails`+`MaterializedItems`+`MailAttachItems`** `[确认]` | 低-中。**客户端邮箱 UI 领取链路未端到端验证** |
| **商城礼物盒发物品** | A | `DNMembership.dbo.P_MakeGiftByGSM` → 写 `PurchaseOrders(GiftFlag=1)` / `PurchaseOrderDetails` / `SelectedItems` `[确认 定义]` | 中。该过程会在最后 `ROLLBACK TRANSACTION`，**不能再包外层事务**；持久化未实测 |
| **系统/定时/全员邮件** | A | `DNWorld.P_AddMailSchedules` / `P_AddMailSchedulesByDOLIS` / `P_SendDOLISMail@target=3` → 只入 `MailSchedules*` 表 | **高**。七服二进制与 SQL Agent **都没有消费者**，`[确认]` 只入队不会发出去 → 群发须**插件自己写调度器**（正好用 `ScheduledTaskHandler`） |
| **物品发放（GM 指令）** | C/D | 游戏内 `/makeitem (ItemIndex)(Count)(Enchant)(Potential)(Cash Period)`、`/makecitem`、`/makegitem`、`/cheatset <Section>` | 高（需实现登录协议）。**仅对在线角色、只进自己背包** |
| **物品改属性/找回** | A | `P_ModMaterializedItemByDOLIS`、`P_ModItemDurability`、`P_ModItemExpireDate`、`P_RecoverMissingItem2`、`P_RecoverCashItemForDolis` `[确认 存在]` | 中（均未实测） |
| **账号注册** | A | `DNMembership.dbo.__NX__CreateAccount @AccountName varchar(18), @NxLoginPwd varchar(18)`，**返回 0 成功 / 1 已存在 / 2 长度(6~18) 错 / 3 其他；已实测** `[确认]` | 低。⚠ 旧教程写的 `__CreateAccount`（无 `NX`）**现库不存在** |
| **密码哈希算法** | — | **大写 32 位十六进制 MD5**：`UPPER(substring(sys.fn_VarBinToHexStr(hashbytes('MD5', @pwd)),3,32))` → 写 `Accounts.NxLoginPwd` `[确认]` | 低。⚠ 注意 `@NxLoginPwd` 必须是 **varchar**（过程注释明示：用 nvarchar 会算错 MD5） |
| **改密码** | A | `DNMembership.dbo.__NX__ModPassword` `[确认 存在]`；另 `P_DRS_ModMobilePassPhase`、`SecondPassphrases` 表（二级密码，是另一套） | 中。**参数签名未导出**，需现场 `sp_helptext` 确认 |
| **点券查询** | A | `DNMembership.dbo.P_GetCashBalance @intAccountID, @nvcAccountName, @intCashBalance OUTPUT` **已实测读出 9,999,999** `[确认]` | 低。⚠ **`Accounts` 表没有 `cash` 列**；余额由 `CashIncome` / `CashOutgo` 汇总视图 `VIX_CashIncomeTotals`/`VIX_CashOutgoTotals` 算出 |
| **点券设置** | A | `P_ModCashBalance @nvcAccountName, @intCashBalance`（绝对值，**已实测**）；`__NX__UpdateCashBalance`（增量）；`P_AddCashIncome` | 低-中。**绝不要**照抄旧教程 `UPDATE Accounts SET cash=...`（会报列不存在） |
| **GM 权限授予** | A | `DNWorld.dbo.Characters.AccountLevelCode=99`（角色级，**生效的是这张**）；`DNMembership.P_ModAccountLevel` / `DNWorld.P_ModAccountLevel` | 低-中。`[确认]` 论坛实证：**改 `DNMembership` 只影响新建角色**，改 GM 必须改 `DNWorld.Characters` |
| **营收/经验倍率、掉落率** | B + 文件 | 服务端 XML/INI：`Server/System/ChannelInfo.xml`（`MeritBonusTable` 的 `BonusType="CompleteExp" ExtendValue` 就是经验倍率）、`Server/CheatSet.ini`、`GameRes` 下数据表；控制面 `channelcontrol` / `populationcontrol` / `worldmaxuser` 命令 `[确认]` | 中。**改 XML/INI 要重启对应服**；`ServiceManager` 有 `eventupdate` / `farm*` 等命令但报文映射未确认 |
| **公告** | B | 控制面控制台命令 `notice` / `noticeall` / `noticechannel` / `noticeserver` / `noticezone` `[确认 存在]`；预留公告文件 `Server/System/ReserveNotice.xml`（含 `Type/BeginTime/EndTime/Content`）`[确认]` | 中。控制台命令→网络报文映射**未确认**（`8500-protocol.md` §6 明说这是唯一缺口） |
| **活动配置** | A | `DNMembership` 有完整活动模型：`DNEvents`、`DNEventSchedules`、`DNEventDetails`、`EventRewards`、`EventRewardItems`、`EventRewardTargets`、`EventRewardReceivers`、`EventScheduleForPetal`、`EventScheduleDetailForPetal`、`DNEvent*` 过程族 `[确认 表/过程存在]` | **中-高**。表结构确认但**写入语义完全未验证**；这些是 Nexon 内部工具链的表 |
| **服务状态 / 启动停止重启** | B | `ServiceManagerExD`（`ServerStruct.xml` 的 `<ServerInfo SID Type ExcuteFileName>`，SID 1000=DB 1001=Login 1002=Master 1003=Village 1004=Game 1005=Log 1006=Cash）`msg=PInfo` 回报状态 | 中。已有 Python 重写（`smex/supervisor.py`）可对照；Java 侧需重写 |
| **日志查询** | A + 文件 | DB：`DNServerLog.dbo.CommonLogs<YYYYMMDD>`（按日分表）、`ServerPingLogs<YYYYMMDD>`、`ErrorLogs`、`LogTypes`、`SpeedHackLogs`；`DNWorld.dbo.ItemLogs0/1/2`、`CoinLogs0/1/2`、`CharacterLoginLogs0/1/2`、`TableAuditLogs`。文件：`D:\Server\Log\`（GBK/CP949 编码） | 低（读）。⚠ 日志库表按日新建，**查询要动态算表名** |
| **操作审计** | A + ExtensionClient | 各库 `P_AddAuditLog` → `TableAuditLogs`；另有 `DNGSM.AuditLogs`（空）。**建议插件自己用 `ExtensionClient` 记审计**，不依赖游戏库 | 低。`[确认]` `DNGSM.P_AddAuditLog` 指向的 `DNGSM.dbo.TableAuditLogs` **在现库不存在**，该副本不可用 |
| **备份** | A + 文件 | ① 5 个库 `BACKUP DATABASE ... TO DISK`（现成脚本：`smex/scripts/r2.sql`、`wine-docker/docker/db-init.sh` 的 `restore_db` 反向）；② 服务端目录 `D:\Server\{Config,System}\*.ini|*.xml` + `GameRes`（这个很大，~GB 级）；③ 客户端 pak（可选，极大） | 低-中。`GameRes` 体积需现场量；建议「配置+DB 必备，GameRes 快照式备」 |
| **在线人数上报宿主** | A + B | `InstanceInfoProvider`：从 `msg=PInfo` 或 `GMServerState.UserCount` 取 | 中（同「在线列表」） |

### 3.1 关于「在线玩家」的专项说明（最重要的未决点）

**已知可用的信号（按可信度排序）：**

1. `[推测-高]` **控制面 `msg=PInfo,<sid>,Online,...`** —— `8500-protocol.md` §2 明确 `PInfo` 是进程状态上报，`Online/Create` 会自动反填会话 `server_key`。这是「哪个服在线」。
2. `[推测-中]` **`DNWorld.dbo.GMServerState.UserCount` / `RoomCount`** —— 原版 GSM 的设计意图就是存这个（`P_AddGMServerState` 参数注释）。但需要确认本端有谁在写这张表。
3. `[推测-低]` **`DNMembership.dbo.P_GetListConnectedCharacter` / `P_GetListCCU`** —— 过程名非常对口，且该库有 `ClientIPConnectCounts`、`AccountLoginLogs0/1/2`、`LeavePreventionConnInfo` 等会话相关表。**但参数签名不在已导出清单里**（`gm-db-procs.csv` 108 条里没有它们，导出时可能是按"GM 相关"过滤掉了）。
4. `[不推荐]` `Characters.LastLoginDate` 推断 —— 下线不一定更新，会把掉线玩家算成在线。

**结论：离线无法定论。必须先做一次「在线 10 秒、下线 10 秒，各抓一次快照」的对照实验**，同时观察 `GMServerState` 行数变化、`P_GetListCCU` 返回、控制面 `PInfo` 流。这是插件开发前**唯一必须补的实测**。

---

## 4. 数据模型（能确认的表清单）

> 表名来源：`analysis/gm-audit-20261221/{DNMembership,DNWorld,DNGSM,DNServerLog}-objects.tsv`（从活动库 `sys.objects` 导出，`[确认]`）。
> 列名来源：存储过程头部注释里的 `result set :` / 参数注释（`sql-defs/*.sql`），`[确认]`。

### 4.1 规模总览 `[确认]`

| 库 | 用户表 | 视图 | 存储过程 |
|---|---:|---:|---:|
| `DNMembership` | **83** | 9 | ~290 |
| `DNWorld` | **282** | 33 | **863** |
| `DNGSM` | **57**（全部 0 行） | 0 | 45 |
| `DNServerLog` | 32（按日分表） | 0 | — |

### 4.2 `DNMembership` — 账号侧（83 表，节选关键）

| 表 | 用途 | 关键列（有据） |
|---|---|---|
| `Accounts` | 账号主表 | `AccountID`、`AccountName`、`NxLoginPwd`（**大写 MD5 32 位**）、`AccountLevelCode`、`Passphrase`、`JoinIP`、`LastLoginIP`、`LastSessionID`、`LastLoginDate`、`LastLogoutDate`、`RegisterDate`、`CharacterMaxCount`、`CharacterCreateLimit`、`LockFlag`、`GameOption` `[确认]`（`__NX__CreateAccount` INSERT 列 + `P_Login` SELECT 列） |
| `Characters` | **账号↔角色映射影子表** | `WorldID`、`CharacterID`、`CharacterName`、`DeleteFlag`、`DeleteDate`、`AccountID` `[确认]`（`P_GetListCharacterByAccount` result set） |
| `DeletedCharacters` | 已删角色 | — |
| `CashIncome` / `CashOutgo` | 点券流水 | 余额 = 两者汇总（视图 `VIX_CashIncomeTotals` / `VIX_CashOutgoTotals`） |
| `PurchaseOrders` / `PurchaseOrderDetails` / `SelectedItems` | 商城订单/礼物盒 | `GiftFlag`、`GiftReceiveFlag` |
| `Restraints` / `CanceledRestraints` | 封禁/解封 | 经 `P_AddRestraint`/`P_CancelRestraint` |
| `BlockedIPs` / `BlockedIPExceptions` / `TemporaryBlock` / `TemporaryOpenedIPs` / `ReleasedIPs` | IP 封禁 | 列 `StartIP`/`EndIP`/`IPBlockMethodCode`/`StartDate`/`EndDate` `[确认]`（`P_Login` 里读到） |
| `AccountLoginLogs0/1/2`、`AccountLogoutLogs0/1/2` | 登录/登出日志 | 3 路分片 |
| `ClientIPConnectCounts` | IP 并发连接数 | `IP`、`AccountID` |
| `GMAccountAccessIPs` | **GM 账号 IP 白名单** | `IP`（非空时，GM 只能从白名单 IP 登录）`[确认]` |
| `TestAccounts` / `ForbiddenCharacterNames` / `ReservedCharacterNames` | 测试号/禁名/保留名 | — |
| `DNEvents` / `DNEventSchedules` / `DNEventDetails` / `EventRewards*` / `EventPetal*` | 活动 | — |
| `WorldConfig` / `SimpleConfigValues` / `MaintenanceFlag` | 全局配置 / 维护开关 | `SimpleConfigCode=1` 是 IP 并发上限 `[确认]` |
| `MobileAuthentication` / `SecondPassphrases` / `SecondAuthLogs*` | 二级认证/二级密码 | — |
| `Employees` / `Introducers` / `VIPPoints` / `PCRoomIPs` | 员工/推荐/会员/网吧 IP | — |
| `DN50AuthTriggerAudit` / `DNAuth` | 本端特有的认证触发器审计 | `[确认 表存在]`，用途未展开 |

**过程（`DNMembership`，290 条，节选）** `[确认]`：
`__NX__CreateAccount`、`__NX__ModPassword`、`__NX__UpdateCashBalance`、`__NX__GetBalance`、
`P_Login`（版本 71，含 101101/101102/101108/101109/101110/101168/101194/101223 八类返回码）、`P_Logout`、
`P_GetConnectedCharacter*`、`P_GetListConnectedCharacter`、`P_GetListCCU`、`P_GetListCUCount`、`P_CheckConnection`、`P_HeartBeat`、
`P_AddAccount`、`P_GetAccountID`、`P_CheckAccountName`、`P_GetListCharacterByAccount`、`P_GetCharacterForGSM`、
`P_GetCashBalance`、`P_ModCashBalance`、`P_AddCashIncome`、`P_DeductCash`、
`P_AddRestraint`、`P_CancelRestraint`、`P_ModRestraint`、`P_GetListRestraint*`、
`P_AddBlockedIP`、`P_DelBlockedIP`、`P_AddTemporaryBlock`、`P_AddBlockedIPException`、
`P_MakeGiftByGSM`、`P_MakeGiftByCoupon`、`P_MakeGiftByDOLIS`、`P_SendGiftBySchedule`、
`P_ModAccountLevel`、`P_ModAccountName`、`P_ModCharacterMaxCount`、`P_DelCharacter`、`P_ReviveCharacter`、
`P_AddAuditLog`、`P_DLS_*`（GM 后台族）、`P_DRS_*`（数据服务族）。

### 4.3 `DNWorld` — 角色世界（282 表，节选关键）

| 表 | 用途 | 关键列 |
|---|---|---|
| `Characters` | **角色主表**（权威） | `CharacterID`(bigint)、`CharacterName`(nvarchar)、`CharacterLevel`(tinyint)、`CharacterExp`(int)、`JobCode`、`CharacterClassCode`、`Coin`(bigint)、`WarehouseCoin`、`Fatigue`/`WeeklyFatigue`、`RebirthCoin`、`GuildID`/`GuildName`/`GuildMemberRoleCode`、`AccountLevelCode`（**GM 权限实际生效处**）、`LastLoginDate`、`LastMapID`、`PositionX/Y/Z`、`DeleteFlag`、`CreateDate` `[确认]`（`P_GetCharacter2` 的 version 2~7 result set） |
| `V_Characters` | 角色视图 | — |
| `CharacterStatus` / `CharacterAbilities` / `Skills` / `SkillPresets` / `PresetSkills` / `QuickSlots` | 状态/属性/技能 | — |
| `MaterializedItems` | **实际物品实例** | `ItemRemainCount`、`EternityFlag`、`ItemMaterializeCode` `[确认]`（`P_SendDOLISMail` 实测生成） |
| `ItemLocationIndexes` / `ItemsForCount` / `ItemListForCount` / `LockedItems` | 背包位置/计数/锁定 | — |
| `Mails` | **邮件** | `MailID`(int)、`SenderCharacterID`/`SenderCharacterName`、`ReceiverCharacterID`/`ReceiverCharacterName`、`MailTypeCode`(**1=普通 2=任务奖励 3=管理员邮件**)、`DeliveryTypeCode`(**1=普通 2=高级**)、`Subject`、`Content`、`SendDate`、`ReadFlag`、`DeleteFlag`、`AttachCoin`(bigint)、`AttachCoinReceiveFlag`、`SenderName`、`SystemMailFKey`、`AttachItemFlag`、`DeleteDate` `[确认]`（`P_GetListMailForGSM` result set） |
| `MailAttachItems` | 邮件附件 | `FirstAttachItemFlag`、`ReceiveFlag` `[确认]`（实测生成） |
| `MailSchedules` / `MailSchedulesTarget` / `AttachItemsForMailSchedule` | 定时/群发邮件队列 | **无消费者**（见 §3） |
| `SendedMails` / `ServerSendMails` | 已发/服务器通知 | — |
| `Guilds` / `GuildMembers` / `GuildMemberRoles` / `GuildDepots` / `GuildHistory` / `GuildWar*` | 公会/公会战 | — |
| `Trade` / `TradeItems` / `Auctions` / `AuctionItems` / `AuctionBidding` / `WishAuctions` | 交易/拍卖 | — |
| `BlockedCharacters` | 角色封禁 | 经 `P_AddBlockedCharacter` |
| `ItemLogs0/1/2`、`CoinLogs0/1/2`、`CharacterLoginLogs0/1/2`、`CharacterLogoutLogs0/1/2`、`CharacterLevelLogs0/1/2`、`StageEndLogs0/1/2`、`PVPStartLogs*`、`PVPEndLogs*`、`SkillLogs*`、`FatigueLogs*`、`MapStayLogs*`、`NestGateClearLogs*` | **全部日志都 3 路分片** | 查询必须 `UNION ALL` 3 张 |
| `GMServerState` | 服务器状态（UserCount/RoomCount） | 列见 §3 |
| `Quests` / `CompleteQuests` / `PeriodicQuests` / `AchieveMissions` / `AssignQuests` | 任务/成就 | — |
| `Parties` / `PartyJoins` / `Friends` / `BestFriends` | 组队/好友 | — |
| `Farms` / `FarmInspect` / `PetEquipments` / `Fairies` / `DNGirl*` | 农场/宠物/精灵 | — |
| `PVPLadderRanking` / `PVPScores` / `DWCRanking` / `ChartStatRanking` 等 | PvP/排行 | — |
| `TableAuditLogs` | 审计 | — |

**过程（`DNWorld`，863 条，节选）** `[确认]`：
`P_SendDOLISMail`（**核心发邮件**）、`P_SendSystemMail`（需已存在 `ItemSerial>0`，不能凭空造物）、`P_SendMail2`、`P_DLS_SendDOLISMailWithXML`、
`P_AddMailSchedules` / `P_AddMailSchedulesByDOLIS` / `P_GetListMailSchedules` / `P_DelMailSchedules` / `P_DelMail`、
`P_GetListMailForGSM` / `P_GetListMailAttachItemForGSM` / `P_ReadMail` / `P_TakeMailAttachItem2` / `P_TakeMailAttachCoin`、
`P_AddCharacter` / `P_DelCharacter` / `P_LoginCharacter2` / `P_LogoutCharacter` / `P_GetCharacter2` / `P_GetListCharacter2` / `P_GetCharacterPartialy`、
`P_ModCharacterName` / `P_ModCharacterLevel` / `P_ModCharacterExp` / `P_ModCharacterStatus` / `P_ReviveCharacter` / `P_ModCoin`、
`P_ModSkillLevel` / `P_ResetSkillFromGSM`、`P_ModFatigueForGSM` / `P_InitFatigueForGSM`、`P_ModRebirthCoinForGSM`、
`P_ModGuildLevel` / `P_ModGuildMaxMemberCount` / `P_ModGuildMemberRoleCode` / `P_ModGuildCoin` / `P_ModGuildEXP`、
`P_AddBlockedCharacter` / `P_DelBlockedCharacter` / `P_GetListBlockedCharacterForGSM`、
`P_AddGMServerState` / `P_ModGMServerState` / `P_GetListGMServerState`、`P_AddAuditLog`、`P_AddGMPatchHistory`、`P_ModNoticeContent`。

### 4.4 `DNGSM` — 原版 GSM 后台 schema（57 表，**全部 0 行**）`[确认]`

`GMUser`、`Roles`、`Menus`、`UsedMenuByRole`（管理员/RBAC/菜单）、`GMNotice`（公告）、`SendMailLog`/`MailAttachItems`/`MailServerConfig`（批量邮件/SMTP）、
`GMItem`/`ExtItem`/`ExtItemOption`/`ExtEnchant`/`ExtCash*`（物品/附魔/商城）、`AccountMemo`/`MemoTemplates`、`AuditLogs`/`GMCopyLog`/`GMPatchHistory`/`GMError`、
`ServerStatus`、`RestraintReasons`、`BoardMain`/`BoardComments`/`BoardAttachment`、`ItemGroupsForGiving`/`ItemGroupForGivingDetails`、`Extended*`。

> **这张 schema 是给 `plugin-dn` 最好的「功能清单参考」** —— 原版 Nexon GSM 后台想做什么，全在这里列出来了。
> 但它**是空壳**，不能当成「现成后台」。`dngsm-schema.txt` 里每张表行数都是 0。

### 4.5 `DNServerLog` — 日志库 `[确认]`

| 表 | 说明 |
|---|---|
| `CommonLogs<YYYYMMDD>` | 按日分表（实测有 `20261210`~`20261221`） |
| `ServerPingLogs<YYYYMMDD>` | 按日分表 |
| `SpecificLogs01` | — |
| `SpeedHackLogs<YYYYMMDD>` + `SpeedHackLogs` | 加速外挂检测（有 2013 年历史数据） |
| `ErrorLogs` / `LogTypes` / `TableAuditLogs` / `Tally` / `DatabaseVersion` | 通用 |

### 4.6 密码与账号能力矩阵 `[确认]`

| 能力 | 实现 | 备注 |
|---|---|---|
| 注册 | `__NX__CreateAccount` | `Accounts.NxLoginPwd` = `UPPER(MD5(pwd))`，`PublisherCode=4`(TW)、`AccountLevelCode=0`、`CharacterCreateLimit=7`、`CharacterMaxCount=4` |
| 登录校验 | `P_Login` | 内部用 `dbo.FN_HashPassphrase2(@vchPassphrase, @intAccountID)` 比对 `Accounts.Passphrase`（**这是另一套加盐哈希**，`[确认]` 函数存在但算法未反编译） |
| 改密码 | `__NX__ModPassword` | 参数未导出 |
| 二级密码 | `SecondPassphrases` + `P_ValidateSecondAuthPassphrase` | 与登录密码不同 |

> ⚠ **两套哈希并存**：`NxLoginPwd` = 大写 MD5（无盐）；`Passphrase` = `FN_HashPassphrase2(pwd, AccountID)`（加盐，疑似 `HASHBYTES('MD5', pwd)` 再处理，`__NX__CreateAccount` 里那行被注释掉的 `UPDATE ... SET Passphrase = HASHBYTES('MD5', @vchPassphrase)` 暗示了历史做法，但 `[推测]`）。
> **插件只应通过过程改密码，不要自己算哈希。**

---

## 5. 部署与平台适配

### 5.1 现实：服务端跑在哪 `[确认]`

| 场景 | 形态 | 证据 |
|---|---|---|
| 原始形态（本机） | **VMware Workstation 里的 Windows Server 2008 R2 虚拟机**，NAT `192.168.200.168` | `.vmx`、`部署说明.md` |
| 社区通用形态 | **Windows Server 物理机/VPS**，`D:\Server\` + 本机 SQL Server | 各类安装教程（`523.games`、`wandanji.com` 等） |
| **本项目已验证的现代化形态** | **Linux + Wine + MSSQL(Linux) + Docker**，两容器 | `F:\game\dn\50\wine-docker\docker-compose.yml`（`db` + `dndb`，7 服在 `dndb` 内由 `smex` 拉起） |

→ **服务端天然是 Windows 程序，但已经能用 Wine 在 Linux 上跑通。** 这决定了插件不能假设「Linux 原生进程」。

### 5.2 受管主机（SSH）时需要打通的端口 `[确认]`

| 端口 | 协议 | 必要性 | 说明 |
|---|---|---|---|
| **33578** | TCP | **必须** | MSSQL。插件的主力通道。**若服务端在 VM 内，宿主机还需 VMware NAT 端口映射或改用隧道** |
| 22 | TCP | 必须 | SSH（`SshTunnelService` 用） |
| 14300 / 14400 / 14500 | TCP | 玩家侧必需，**插件不需要** | 客户端连服 |
| **15100–15103+** | **UDP** | 玩家侧必需，**插件不需要** | RUDP，端口按进图随机，范围未实测（见 §2.1） |
| 8500 / 8501 | TCP | 可选（做进程控制时需要） | ServiceManager 控制面，**仅本机 `127.0.0.1`** —— 跨机访问需额外处理 |
| 8650 | TCP | 可选 | ServiceMonitor |
| 18650 | TCP | 仅当部署 `smex` 时 | smex 自带面板（避让 8650） |

> **关键限制**：`DNNetLauncher.ini` 写死 `[ServiceManager] IP=127.0.0.1 Port=8500`。
> → **控制面通道天然只能从服务端本机访问**。跨机要用，必须经 SSH 隧道 + 本机 SOCKS/端口转发，或部署一个本机 agent。
> 这正是 `SshTunnelService` 的用途，但它默认转的是「远端端口 → 本地端口」，用于 MSSQL 很顺，用于 8500 也可以。

### 5.3 平台现有 4 种部署方式为何都不适配 `[确认]`

| 现有方式 | 为什么不适配龙之谷 |
|---|---|
| `linuxgsm` | LGSM 只覆盖它支持的游戏（L4D2 等），且假设 Linux 原生二进制 + 固定配置布局 |
| `docker` | 单容器，但龙之谷要 **7 个进程 + 一个外部 MSSQL 实例** 编排 |
| `docker-compose` | 理论上最接近（`wine-docker/docker-compose.yml` 就是 compose），但 compose 文件/卷名(7 个 external volume)是**该端特有**，无法作为平台通用模板 |
| `linuxgsm-docker` | 组合，同样是 LGSM 假设 + 容器假设，都不成立 |

**根本矛盾**：这 4 种方式都假设「平台**创建**实例」。龙之谷的真实情况是「实例**早就存在**（VM / Windows VPS / Wine 栈），平台只是**接管管理**」。

### 5.4 插件侧建模建议：`external`（外部已存在实例）

新增一种部署形态 `deploymentKind = external`，语义是「由用户手工登记、平台只做连接与读写，不做安装」。

**实例记录的核心字段（建议，对应 `plugin-dn` 的 `ExtensionClient` 宽表 / JSON）：**

| 分组 | 字段 | 说明 |
|---|---|---|
| 标识 | `instanceName`、`gameCode="dn"`、`region`（TWN/CHN…，取自 `DNServiceManager.ini` 的 `RegionInfo`）、`version`（`Version.cfg`） | |
| 宿主 | `hostKind` ∈ {`vmware-local`, `windows-ssh`, `linux-wine-ssh`, `local-docker`} | 决定用哪套探测与启动逻辑 |
| DB | `dbHost`、`dbPort`(默认 33578)、`dbUser`、`dbPassword`、`dbName`(默认 `DNMembership`)、`dbDriver="mssql"` | 直接映射到 `DbProfileSpec` |
| 隧道 | `tunnelMode` ∈ {`direct`, `ssh`}、`sshHost`、`sshPort`、`sshUser`、`sshPassword`/`sshPrivateKey` | **完全复用 dnf-tw 的 `DbProfileSpec`** |
| 服务端目录 | `serverRoot` = `D:\Server`（Windows）/ `/srv`（Wine 容器） | 用于读 `Config/*.ini`、`System/*.xml`、`Log/` |
| 控制面 | `controlMode` ∈ {`none`, `smex-http`, `native-8500`}、`controlEndpoint` | 一期建议填 `none` |
| 连通性 | `lastProbeAt`、`probeResult`（`dbOk` / `filesOk` / `controlOk`） | 落在宽表，仪表盘直接用 |
| 实例↔主机 | `linkedInstanceId` / `linkedHostId` | **复用 dnf-tw 的 `InstanceDbResolver`**：从 `InstanceQueryService.getInstanceById(...)` 拿 `hostId` |

**为什么这样建模能落地：**

1. `InstanceInfoProvider` 只要求「在线人数」这类实时信息，`external` 实例照样能提供（从通道 B 或 `GMServerState` 取）。
2. `InstanceFileService` 对 `external` 实例**天然不适用**（没有实例目录概念）→ 用 `SshTunnelService` + `HostToolingService` 代替读 `D:\Server\Config`。
3. `DbProfileSpec` 已有 `linkedInstanceId` 且 `InstanceDbResolver` 已实现「实例→hostId」，**不需要改宿主 SDK**。
4. 备份通过 `HostToolingService` 远程执行 `BACKUP DATABASE` + 打包 `D:\Server` 配置，走 `CloudDriveService` 落盘。

**需要向平台方确认的 SDK 缺口**（见 §7 Q2）：
- 是否允许插件自己声明新的 `deploymentKind`，还是必须复用现有 4 种之一（例如把 `external` 伪装成 `docker-compose` 但不下发 compose）。

### 5.5 与 `wine-docker` 栈的关系

本机已经有**可直接验证的环境**：`F:\game\dn\50\wine-docker\`。
如果只是要给 `plugin-dn` 一个可测试目标，**不必启 VM** —— 起两个容器即可：

```powershell
# 仅示意（本次未执行；.env 需先填 SA_PASSWORD）
# cd F:\game\dn\50\wine-docker; docker compose up -d
# DB: 127.0.0.1:33579（注意是 33579，不是 33578！）
# 面板: http://127.0.0.1:18650/api/state
```

> ⚠ **端口差异**：Wine 栈把 MSSQL 映射到 **33579**（`"127.0.0.1:33579:1433"`），而原 VM 内是 **33578**。插件配置里不要把端口写死。
> 容器内 `dn-entrypoint` 启动 7 服，`smex/panel.py` 暴露 `/api/state`、`/api/proc/<key>/log`、`/api/start-all` 等。
> 注意 `panel.py` 的 `/gsm/...` **只是返回 JSON 探活，不是 GM 后台**（`GM与注册能力排查.md` §2）。

---

## 6. 第三方参考

### 6.1 国内私服圈现状

| 类型 | 现状 | 证据 |
|---|---|---|
| **GM 工具（成品）** | 圈内流传的「一键端」多带**网页 GM 后台**：常见形态是 `phpStudy`/`xampp` + `http://<ip>:81/index.php` 或 `:8080/gm`，功能=查角色、发物品、发邮件、改等级、点券 | [CSDN 搭建教程](https://blog.csdn.net/qq_37258192/article/details/98470361)（`http://192.168.99.99:81/index.php`，GM 认证码 123456）、[523 游戏站 335 端](https://www.523.games/forum.php?mod=viewthread&tid=4358)（`[2]网站服务`占 80 端口） |
| **教程里的 GM 做法** | **90% 是「直接拿 SSMS 跑 SQL」**：`__NX__CreateAccount`、`P_ModCashBalance`、`UPDATE DNWorld.dbo.Characters SET AccountLevelCode='99'` | 本机 `龙之谷50期魔端.../龙之谷通用GM命令.txt`、`rev/vm_snapshot/脚本命令.txt`、`GM与注册能力排查.md` §7（GM 视频里演示的就是 SSMS） |
| **原版自带后台** | **没有**。全盘 MFT 筛查无 `adminrequest.aspx`、无 GM 站点；`DNGSM` 57 表全空 | `GM与注册能力排查.md` §7 |
| **服务端控制台** | 原版有 `ServiceManagerExD` 的 GUI 控制台 + 87 条命令（含 `notice*`/`userban*`/`channelcontrol`） | `smex/docs/8500-protocol.md` §3 |

> **对本项目最有价值的判断**：国内成品 GM 工具都是**外部第三方写的 PHP/ASP 页面直连 MSSQL**，没有一家是基于「服务端内建 API」的 —— 因为它们根本没有可用的内建 API。这与我们选「直连 DB」的判断一致。

### 6.2 国际社区（RaGEZONE 等）

| 资源 | 内容 | 对本项目的用处 |
|---|---|---|
| [Dragon Nest Full Server + Database 70LVL + Tools + mini Guide](https://forum.ragezone.com/threads/dragon-nest-full-server-database-70lvl-tools-client-mini-guide.969500/) | 标准 5 库还原 + `ServerStruct.xml` 写法 + `AccountLevelCode` 含义（0/10/20/30/99/100） | **`AccountLevelCode` 权威枚举**，与本机 `__NX__CreateAccount` 注释一致 |
| [SQL Edits Not Applying In-Game (574)](https://forum.ragezone.com/threads/sql-edits-not-applying-in-game-dragon-nest-574-%E2%80%94-sloved.1256691/) | 改 GM 等级必须改 `DNWorld.Characters`；改 `DNMembership` 只影响新建角色 | **关键坑，已复现于本机过程注释** |
| [Dragon Nest v574](https://forum.ragezone.com/threads/dragon-nest-v574.1267082/) | `BlockedCharacters` 导致「IP 被限制」报错的排查 | 封禁排查清单 |
| [Lv80 Cap Archive p3](https://forum.ragezone.com/threads/dragon-nest-lv80-cap-archive-reupload.1218385/page-3) | **UDP 15100–15103 必须全开**，`/Log/GameServer*.log` 有 `Open RUDP Port` 日志 | 端口确认 + 日志位置确认 |
| [Need Help to Change DNVillage IP](https://forum.ragezone.com/threads/need-help-to-change-dnvillage-ip.1229088/) | GameServer 用 RUDP，需 `KM-TEST Loopback Adapter` 绑公网 IP | 部署形态佐证 |
| [Dragon Nest Web Panel/Admin](https://forum.ragezone.com/threads/dragon-nest-web-panel-admin.1251165/) | 有人在做 Web 面板；Coupon 走 `P_DLS_AddCoupon`（**旧端没有**） | 说明「Web GM 面板」是公认需求 |
| [Dragon Nest source code](https://forum.ragezone.com/threads/dragon-nest-source-code.1203657/page-30) | 泄漏的服务端源码（2013 初版 / 2016 改版），含 `DNCheatCommand.cpp`；提到有后门命令 | **研究用**，不要直接用于生产（可能含后门） |

### 6.3 开源替代品

| 项目 | 说明 | 能否用作插件落点 |
|---|---|---|
| **[IrineCore/IrineCore](https://github.com/IrineCore/IrineCore)** | C++ 的**跨平台（Windows+Linux）龙之谷服务端模拟器**，模块化（`modules/`），有 Docker 全套 + `msodbcsql18` + module manager；另有 `Cap-60` 分支；含 GM/QA/Bot 命令指南 | **理论上是最干净的「给服务端加 HTTP 接口」落点**，但它是**替代实现**而非原版服务端 —— 换用它等于换整个服务端，与本机 50 附魔端不兼容。**不建议** |
| `donikrniwantt/Spiral-DNM` | 龙之谷**手游**服务端，MySQL 8 | 与 PC 端无关 |
| `moto2002/dragonnest_src` | 反编译源码（存疑） | 仅研究 |

### 6.4 结论：插件应自建管理台，而非依赖任何第三方后台

三方面证据一致（国内成品工具、国际社区、原版镜像本身）：
**不存在一个「标准 GM 后台」可以对接。** 所以 `plugin-dn` 自己就是那个后台 —— 这恰好是 GPM 插件的价值所在。

---

## 7. 风险与未决问题

### 7.1 技术风险（按严重度）

| # | 风险 | 等级 | 说明与缓解 |
|---|---|---|---|
| **R1** | **「在线列表 / 踢下线」通道未确认** | 🔴 高 | 见 §3.1。**必须在开发前补一次实测**（在线/下线对照快照）。若最终确认无 DB 通道，则「踢人」降级为「封禁+下次登录拦截」，并在 UI 上明确标注语义。 |
| **R2** | **协议/表结构随端版本漂移** | 🔴 高 | 本端是 50 级附魔端；社区主流已到 556/574/80 级。表结构与过程参数**不同版本不同**（如 `P_DLS_AddCoupon` 旧端根本没有）。缓解：**插件启动时做「能力探测」**——查 `sys.objects` 是否存在目标过程/表，不支持就隐藏对应功能。 |
| **R3** | **直改库绕过业务逻辑，数据一致性风险** | 🟠 中高 | `[确认]` `Accounts` 无 `cash` 列；`Mails` 需 `MaterializedItems`+`MailAttachItems` 三表联动；物品需要 `ItemSerial` 生成。缓解：**只用存储过程，禁止直接 INSERT/UPDATE 业务表**；写操作全部要求在事务里并记录返回码。 |
| **R4** | **控制面只能本机访问 + 明文无鉴权** | 🟠 中高 | `DNNetLauncher.ini` 写死 `127.0.0.1:8500`，且协议**明文、无握手校验**。缓解：一期不做控制面；若要做，`HostToolingService` 在本机跑 agent。 |
| **R5** | **数据库口令来源不一致** | 🟠 中高 | `docker-compose.yml` 默认口令是 `1Bd441a631s62ffd441a`，而 `NetLauncherD.exe` 内嵌连接串是 `dnaccount$dnest7h.o.t.44_2` 等（`服务端ServiceManagerEx逆向分析.md` §10.4）。**现场核实真实口令**，不要照抄任何文档。 |
| **R6** | **SQL Server 而非 MySQL，且端口非标准** | 🟡 中 | dnf-tw 的驱动/JDBC URL/分页语法（`LIMIT ? OFFSET ?` 至少 7 处）/`nvarchar` 处理都要改。shade 进 jar 的是 `mssql-jdbc`，注意 **Microsoft 许可**（再分发限制）。具体改动点见 §2.6。 |
| **R11** | **`dbHost` 默认值 `127.0.0.1` 在 DN 场景下是错的** | 🟠 中高 | `DbProfileSpec.dbHost` 默认 `127.0.0.1`（dnf-tw 的 MySQL 就在 SSH 主机上）。但 DN 的 MSSQL 常在 VM 客户机（`192.168.200.168`）或容器 `db` 里，**不在 SSH 主机上**。直接沿用默认值会连到 SSH 主机的 33578（通常什么都没有）。缓解：新建档案时强校验 + 向导里显式提示「MSSQL 所在位置」。 |
| **R7** | **日志表按日分表 + 3 路分片** | 🟡 中 | `CommonLogs<YYYYMMDD>` 与 `*Logs0/1/2`。查询要动态拼表名并对 3 片 `UNION ALL`，否则漏数据/报错。 |
| **R8** | **GameRes / 客户端体积巨大** | 🟡 中 | `Resource00..09.pak` ~5.36 GB，`GameRes` 未量。备份策略要分层，不能全量。 |
| **R9** | **反作弊 nProtect** | 🟢 低 | 只影响客户端调试，**不影响插件走 DB**。 |
| **R10** | **本机当前无运行中的服务** | 🟡 中 | 本次无法动态验证任何未决项。开发前需先起一个可测目标（VM 或 `wine-docker`）。 |

### 7.2 未决问题清单（开发前必须回答）

| # | 问题 | 怎么答 |
|---|---|---|
| U1 | 「在线」的真信号是哪个？（`P_GetListConnectedCharacter` 参数？`GMServerState.UserCount`？`msg=PInfo`？） | 在线/下线对照快照实验 |
| U2 | `__NX__ModPassword` 的参数签名？ | `sp_helptext __NX__ModPassword` |
| U3 | `P_GetListCCU` / `P_GetListCUCount` / `P_CheckConnection` 的参数与语义？ | 同上 |
| U4 | 本端 `DNGame.ini` 的 `StartPort=15100` 实际开多少个 UDP 端口？ | `netstat -ano | findstr 151` 或看 `D:\Server\Log\GameServer*.log` 的 `Open RUDP Port` |
| U5 | 真实 MSSQL 口令 | 现场讯问 / 查 `ServiceManagerExD` 配置面板 |
| U6 | `P_SendDOLISMail` 发出的物品，客户端邮箱能否正常领取？ | 端到端 E2E |
| U7 | 本端是否有任何进程在写 `DNGSM.*` 与 `GMServerState`？ | 起服后查行数变化 |
| U8 | 87 条控制台命令能否用 `msg=` 走网络？ | 抓 8500/8650 真实流量（`smex` 的 Protocol Observations 已为此准备） |
| U9 | `190acc/190game/190pub/190web` 是什么？ | 与 DN 无关则忽略；需确认不是本端自定义业务库 |

---

## 8. 证据与参考链接

### 8.1 本地路径（本机 `F:\game\dn\50`）

**项目自带文档**
- `F:\game\dn\50\00-总览.md` — 项目目标与阶段
- `F:\game\dn\50\部署说明.md` — 架构与部署（端口 14300、IP、账号体系）
- `F:\game\dn\50\配置文件说明.md` — 逐字节读出的全部配置项（客户端/VM/服务端业务配置）
- `F:\game\dn\50\docs\项目整理索引.md` — 目录职责权威说明
- `F:\game\dn\50\docs\项目经验与避坑.md`

**逆向结论**
- `F:\game\dn\50\客户端通信逆向分析.md` — 客户端协议总览（54 KB）
- `F:\game\dn\50\服务端ServiceManagerEx逆向分析.md` — 管理面协议（**注意 §二 的 4 字节头结论已被 `smex/docs/8500-protocol.md` 修正**）
- `F:\game\dn\50\登录器逆向分析.md`、`F:\game\dn\50\pak格式逆向分析.md`、`F:\game\dn\50\版本编辑器逆向分析.md`
- `C:\Users\haki\.agents\skills\dn-client-debug\SKILL.md` — 动态调试方法论（观测优先 / 探针选择 / 陷阱）
- `C:\Users\haki\.agents\skills\dn-client-debug\references\addresses.md` — 全部地址与 vtable 槽（VA 基准 `0x400000`）
- `C:\Users\haki\.agents\skills\dn-client-debug\references\capture.md` — **包格式权威结论**（3 字节头 + 位流 + `kind==2` 子帧）
- `C:\Users\haki\.agents\skills\dn-client-debug\references\toolchain.md` — 工具链现状

**服务端真实配置（从客户机取出，最可信）**
- `F:\game\dn\50\rev\share\DNServiceManager.ini` — 8500/8501/8510/8600/8650 + `RegionInfo=TWN`
- `F:\game\dn\50\rev\share\DNLogin.ini` — `ClientAcceptPort=14300`、`DBPort=33578`、`DBID=DragonNest`、`DBName=DNMembership`
- `F:\game\dn\50\rev\share\DNDB.ini`、`DNGame.ini`、`DNVillage.ini`、`DNMaster.ini`、`DNCash.ini`、`DNLog.ini`、`DNNetLauncher.ini`、`DNLauncherPatcher.ini`
- `F:\game\dn\50\smex\srv\System\ServerStruct.xml` — **端口与 7 个服 SID/Type/ExeName 的权威表**
- `F:\game\dn\50\smex\srv\System\ChannelInfo.xml` — 频道/地图/经验加成 `MeritBonusTable`
- `F:\game\dn\50\smex\srv\System\ReserveNotice.xml` — 预留公告
- `F:\game\dn\50\smex\srv\System\MonitorUser.xml` — ServiceMonitor 账号（`monitor_`/`admin_`/`super_`）
- `F:\game\dn\50\rev\vm_snapshot\脚本命令.txt` — **客户机里作者留下的建号/点券/邮件 SQL 原样**
- `F:\game\dn\50\rev\vm_snapshot\server__1.start_M.bat` — 启动脚本（`NetLauncherD` → `ServiceManagerExD`）

**GM 命令与能力**
- `F:\game\dn\50\龙之谷50附魔端安装和GM教学\龙之谷50附魔端安装和GM教学\龙之谷通用GM命令.txt` — **作者原始 GM 命令清单**（含 `/makeitem` 物品 ID 表）
- `F:\game\dn\50\analysis\gm-audit-20261221\GM与注册能力排查.md` — **本次调研引用的核心报告**（544 行）
- `F:\game\dn\50\analysis\gm-audit-20261221\ingame-commands.csv` — 175 条游戏内命令 + 作用域 + 帮助文本
- `F:\game\dn\50\analysis\gm-audit-20261221\cheatset-index.csv` — 337 个 `CheatSet.ini` 预设索引
- `F:\game\dn\50\analysis\gm-audit-20261221\gm-db-procs.csv` — 108 条 GM 相关过程签名
- `F:\game\dn\50\analysis\gm-audit-20261221\dngsm-schema.txt` — `DNGSM` 57 表 + 行数（全 0）
- `F:\game\dn\50\analysis\gm-audit-20261221\sql-defs\` — **关键过程原始定义**（`DNWorld.P_SendDOLISMail.sql`、`DNMembership.__NX__CreateAccount.sql`、`DNMembership.P_AddRestraint`、`DNWorld.P_GetCharacter2.sql` 等）
- `F:\game\dn\50\analysis\gm-audit-20261221\*-objects.tsv` — 各库全对象清单（表/视图/过程名 + 创建/修改时间）

**库结构证据**
- `F:\game\dn\50\analysis\P_Login.sql` — **`P_Login` 全文**（账号校验、IP 封禁、GM 白名单、返回码、Petal 发放）
- `F:\game\dn\50\analysis\sql-migration-20261220\incoming\vm-sql-databases.txt` — **VM 内 `sys.databases` 实拍**
- `F:\game\dn\50\analysis\sql-migration-20261220\incoming\vm-sql-inventory.txt` — **VM 内 `tasklist` + `netstat` 实拍（进程/端口）**
- `F:\game\dn\50\analysis\sql-migration-20261220\restore-vm-into-wine.sql`、`RESULT.md`

**部署/迁移**
- `F:\game\dn\50\wine-docker\docker-compose.yml` — **已验证的 MSSQL+Wine 两容器编排（33579 / 18650）**
- `F:\game\dn\50\wine-docker\docker\db-init.sh` — 5 库还原 + `DragonNest` 登录创建
- `F:\game\dn\50\wine-docker\migration.case.md` — 迁移全过程（24 KB）
- `F:\game\dn\50\wine-docker\smex\protocol.py` — **管理面协议 Python 实现（可直接翻译成 Java）**
- `F:\game\dn\50\wine-docker\smex\panel.py` — 面板 HTTP 路由（`/api/state` 等）
- `F:\game\dn\50\wine-docker\smex\supervisor.py` — 进程管理实现
- `F:\game\dn\50\smex\docs\8500-protocol.md` — **管理面协议规格（14 条指令复验）**
- `F:\game\dn\50\smex\docs\Docker-迁移清单.md`、`Windows-容器部署.md`
- `F:\game\dn\50\srvroot\D\shujuk\*.bak` — 5 个数据库备份（`dngsm`/`dnmembership`/`dnserverlog`/`dnstaging`/`dnworld`）

**流量证据**
- `F:\game\dn\50\analysis\vm-live-20261220\vm-account666b.pcapng` — 真实客户端登录流量
- `F:\game\dn\50\analysis\vm-live-internal-20261220\vm-internal.pcap`、`control-lengths.tsv` — 控制面端口流量与包长序
- `F:\game\dn\50\analysis\tcp-compare-20261214\` — VM vs Docker 逐包对照（含进频道全流程）

**GPM 侧参考实现（源码仓库，不在主仓库内）**

> 主仓库 `AGENTS.md` 明确：**所有游戏插件都不在本仓库内**，四个插件为同级的独立 git 仓库。
> `plugin-dnf-tw` 源码：`D:\program\ai\gpm-workspace\plugin-dnf-tw\`

- `D:\program\ai\gpm-workspace\plugin-dnf-tw\src\main\java\com\gameplatform\plugin\dnftw\extension\DbProfileSpec.java` — **可直接复用的连接档案模型**（11 字段，含 `tunnelMode` / `ssh*` / `linkedInstanceId`）
- `D:\program\ai\gpm-workspace\plugin-dnf-tw\src\main\java\com\gameplatform\plugin\dnftw\gamedb\DbConnection.java` — record + 3 个工厂 + `signature()`
- `D:\program\ai\gpm-workspace\plugin-dnf-tw\src\main\java\com\gameplatform\plugin\dnftw\gamedb\GameDbManager.java` — **`MysqlDataSource` 与 JDBC URL 在第 206–211 行；类加载器隔离坑的注释也在这里**
- `D:\program\ai\gpm-workspace\plugin-dnf-tw\src\main\java\com\gameplatform\plugin\dnftw\gamedb\GameDatabases.java` — 5 库统一访问接口（`dTaiwan()` 等 6 个 `JdbcTemplate` 方法）
- `D:\program\ai\gpm-workspace\plugin-dnf-tw\src\main\java\com\gameplatform\plugin\dnftw\gamedb\InstanceDbResolver.java` — `InstanceQueryService.getInstanceById(...).getHostId()`
- `D:\program\ai\gpm-workspace\plugin-dnf-tw\pom.xml` — shade `com.mysql:mysql-connector-j`（第 95/135 行）
- `D:\program\ai\gpm-workspace\game_platform_manger\backend\plugin\src\main\java\com\gameplatform\plugin\service\SshTunnelService.java` — **SDK 契约原文**：`openByHost` / `openWithCredentials` / `close`；`remoteHost` 是「从 SSH 主机视角可达」的地址；去重键 `(ownerPluginId, 凭据来源, remoteHost, remotePort)`
- `D:\program\ai\gpm-workspace\game_platform_manger\backend\plugins\plugin-dnf-tw-1.0.0-SNAPSHOT.jar` — 打包产物（`plugin.properties` / `META-INF/extensions.idx`）
- `D:\program\ai\gpm-workspace\game_platform_manger\docs\plugins.md` — **「游戏 ↔ 插件」权威映射表**
- `D:\program\ai\gpm-workspace\game_platform_manger\AGENTS.md` — 「插件仓库分布」与「四条通信路线」说明

### 8.2 外链（访问日期 2026-12-24）

1. [Dragon Nest Full Server + Database 70LVL + Tools + Client + mini Guide — RaGEZONE](https://forum.ragezone.com/threads/dragon-nest-full-server-database-70lvl-tools-client-mini-guide.969500/) — 5 库、`ServerStruct.xml`、`AccountLevelCode` 枚举
2. [SQL Edits Not Applying In-Game (Dragon Nest 574) — RaGEZONE](https://forum.ragezone.com/threads/sql-edits-not-applying-in-game-dragon-nest-574-%E2%80%94-sloved.1256691/) — `dnmembership=account / dnworld=character`；改 GM 必须改 `DNWorld.Characters`
3. [Dragon Nest v574 — RaGEZONE](https://forum.ragezone.com/threads/dragon-nest-v574.1267082/) — `BlockedCharacters` 与 IP 限制排查
4. [Dragon Nest Lv80 Cap Archive (Reupload) p3 — RaGEZONE](https://forum.ragezone.com/threads/dragon-nest-lv80-cap-archive-reupload.1218385/page-3) — **UDP 15100–15103 必须全开**；`/Log/GameServer*.log` 的 `Open RUDP Port`
5. [Need Help to Change DNVillage IP — RaGEZONE](https://forum.ragezone.com/threads/need-help-to-change-dnvillage-ip.1229088/) — GameServer 用 RUDP；`KM-TEST Loopback Adapter`
6. [Help [Empty Channel List] — RaGEZONE](https://forum.ragezone.com/threads/help-empty-channel-list.990515/) — `ServerStruct.xml` 实例（含 1433 缺省配置对照）
7. [Dragon Nest Web Panel/Admin — RaGEZONE](https://forum.ragezone.com/threads/dragon-nest-web-panel-admin.1251165/) — 社区 Web 面板现状；`P_DLS_AddCoupon` 仅新端有
8. [Dragon Nest source code — RaGEZONE](https://forum.ragezone.com/threads/dragon-nest-source-code.1203657/page-30) — 泄漏源码（含 `DNCheatCommand.cpp`，**注意后门风险**）
9. [IrineCore/IrineCore — GitHub](https://github.com/IrineCore/IrineCore) — 跨平台 C++ 龙之谷服务端模拟器（模块化、Docker、GM 命令指南）
10. [IrineCore PR #3](https://github.com/IrineCore/IrineCore/pull/3) — Docker 全套 + `msodbcsql18` + module manager
11. [龙之谷私服源码+搭建教程 — CSDN](https://blog.csdn.net/qq_37258192/article/details/98470361) — 国内私服形态：`phpStudy` + `:81/index.php` GM 后台、GM 命令、`/register/`
12. [龙之谷v335手工启动服务端（523.games）](https://www.523.games/forum.php?mod=viewthread&tid=4358) — `[2]网站服务` 占 80 端口、`__NX__CreateAccount` 建号
13. [龙之谷233局域网联机问题（t9nuoya）](https://t9nuoya.com/forum.php?mod=viewthread&tid=4179) — 「GM 工具连接账号密码 `DragonNest` / 端口 1433」的社区说法（**本端是 33578，不完全适用**）
14. [踏月传奇诛仙与龙之谷GM工具操作全解（145z）](http://www.145z.com/html/rexuechuanqi/jishujiaocheng/196313.html) — 龙之谷 GM 网页后台形态（`http://192.168.99.99:8080/gm`）
15. [龙之谷V439完美一键端（wandanji）](https://wandanji.com/2022/09/01/21062.html) — 一键端形态、`UPDATE [DNWorld].[dbo].[Characters] SET [AccountLevelCode]='99'`

> ⚠ 外链注意：第 1 条帖子里「SQL Server 2008」「端口 1433」是**该版本**的配置；本机 50 附魔端是 **SQL Server 2014 + 33578**。以本地配置为准。

---

## 附：本次调研未做的事（边界声明）

1. **未启动任何服务/虚拟机**，未做动态验证。所有「实测」结论均转引自既有分析产物。
2. **未读取 `.bak` 二进制内容**（未做页级解析，表/列结论全部来自已导出的 `sys.objects` 清单与过程源码注释）。
3. **未反编译 `DNGameServerH64_TW.exe`** 以确认「踢人」命令是否存在对应网络包。
4. **未验证** `IrineCore` 与本端（50 附魔端）的兼容性 —— 仅记录其存在。
5. **未实测 `190acc/190bbg/190game/190pub/190web` 的业务归属**（判定「非 DN 业务库」是推测，依据是不在 5 库备份内）。
6. **未验证 `P_SendDOLISMail` 的客户端领取链路**（只验证了 DB 侧 rc=0 与三表生成）。
7. **外链内容为第三方页面**，其版本配置（如「SQL Server 2008 + 1433」）与本机（SQL Server 2014 + 33578）不同，**一律以本地配置为准**。
