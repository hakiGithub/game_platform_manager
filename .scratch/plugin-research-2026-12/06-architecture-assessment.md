# 架构评估：GPM 作为「平台」而非「四游戏专用应用」

> 评估日期：2026-12-24 ｜ 触发：用户明确 GPM 的正确定位
> 方法：读 `backend/core` 源码，量化「新增部署方式」与「基础运维操作」两条路径上硬编码的分布与封堵点。

---

## 0. 用户定位（原文要点）

> 「我希望 gpm 这个是一个平台，可以支持通过插件新增新的部署方式，以及可以通过平台来管理基本的操作，例如启动，查看日志，进入终端里面等等，具体额外的操作就应该通过插件自己独立实现，例如 l4d2 插件就是实现独有的功能。」

拆成三条可验收的目标：

| # | 目标 | 现状 | 差距 |
|---|---|---|---|
| **G1** | 插件能新增**部署方式**（不止 4 种内置） | ❌ `DeployType` 是 Java enum，闭合 4 值 | 需改成可扩展的部署类型注册表 |
| **G2** | 平台统一提供**基础运维**：启停/日志/终端 | ⚠️ 部分成立，但按部署方式分叉 | 需把基础能力做成部署方式的**契约**，插件只补充特有能力 |
| **G3** | 插件实现**独有功能**（如 l4d2 的重启管理、地图中心） | ✅ 已成立 — 21 个 Controller、菜单、任务、定时器 | 需要守住边界，别把基础能力沉进插件 |

**结论：G3 已经做到了，缺的是 G1；G2 是 G1 完成后自动获得的能力。**

---

## 1. 真正封堵 G1 的东西：`DeployType` 枚举

`DeployAdapter.DeployType`（`core/.../adapter/DeployAdapter.java:20-80`）是 `java enum`，**闭合四值**：

```java
LINUX_GSM("linuxgsm"), DOCKER("docker"), DOCKER_COMPOSE("docker-compose"), LINUX_GSM_DOCKER("linuxgsm-docker")
```

`[事实]` 下面这些语义**直接挂在枚举方法上**，而不是挂在部署方式实现上：

| 枚举方法 | 语义 | 谁在用 |
|---|---|---|
| `isDockerLike()` | 「控制台走 docker exec 还是宿主机 shell」「文件路由走容器还是宿主机」「资源限制是否生效」 | `DeploymentAccess`、`ContainerIdResolver`、`DeployService`、`InstanceSyncServiceImpl` 等 17 个文件 |
| `isAdoptable()` | 能否「认领」已存在容器 | `ContainerAdoptionServiceImpl`（直接 `Arrays.stream(DeployType.values())`） |
| `supportsComposeVariables()` | 是否消费 `variables` / 生成 `.env` | `DeployService.getDeployConfig` 等 |

> `[事实]` 这三个方法的 javadoc 明确写着「这是**部署方式的属性**，因此归属枚举本身」——设计意图是对的，
> **错在把属性挂在了 Java 枚举上**，导致新增部署方式 = 改 Java 源码 = 不可插件化。

---

## 2. 封堵点清单（改插件化时必改）

| # | 位置 | 现状 | 影响 |
|---|---|---|---|
| B1 | `DeployAdapter` 接口 | 方法签名全是 `DeployType` / `Long instanceId` / 原始 `String command` | 插件实现不了——`DeployType` 在 `core` 包里，`plugin` 模块看不到 |
| B2 | `DeployAdapterFactory` | `@PostConstruct` 一次性快照 `List<DeployAdapter>`（**在主容器**） | 插件适配器在**子容器**里，`DeployAdapterFactory` 看不到 |
| B3 | `AbstractDeployAdapter` | 863 行，用 `@Autowired HostMapper` / `GameInstanceMapper` | 这些是 `core` 的 Mapper，插件拿不到，没法继承 |
| B4 | `DeployType.fromCode()` | 未知 code 返回 `null` | 玩家 DB 里存了 `"external"`，插件卸载后所有实例解析失败 |
| B5 | `DeploymentAccess.classify()` | 未知非空值**快速失败**（`BusinessException`） | `[事实]` 这是**最大的单点封堵**：插件部署方式写进库后，主应用任何一次 `classify` 都会炸 |
| B6 | `games/*.yml` 的 `deployTypes` | `List<String>`（只要字符串） | 这一条**已经是开放的**——插件完全可以用自定义 code |
| B7 | `GameYamlConfig.supportsDeployType()` | `game.getDeployTypes().contains(deployType)` | **无调用方**，死代码，可直接利用 |
| B8 | 前端 `components.d.ts` / 部署页 | 无 `linuxgsm/docker` 硬编码 | `[事实]` 前端**已经是数据驱动**：`GET /games/{id}/deploy-config/{deployType}` 返回 `DeployConfigVO` |

### 2.1 已经做对的部分（不要重做）

| 能力 | 现状 | 证据 |
|---|---|---|
| 前端部署方式选项 | **数据驱动**，来自 `supportedDeployTypes` | `components/docker/AdoptInstanceDialog.vue`、`views/deploy` 都读元数据 |
| 部署配置模板 | **数据驱动 + 插件可覆盖** | `DeployConfigDeclaration` 已支持插件声明并**整节替换** `games/*.yml` 的部署配置 |
| 实例文件读写 | **已有宿主能力** | `InstanceFileService.readTextFile/writeTextFile/tailText/listFiles/downloadFileToMemory` 等 |
| 实例启停/日志/命令 | **已有宿主 API** | `InstanceQueryService.startInstance/stopInstance/restartInstance/getInstanceLogs/executeCommand` |
| 插件启停实例 | **已开放** | `InstanceQueryService` 已注入到插件子容器 |

---

## 3. 两条路径的改造成本

### 3.1 路径 A：最小可用（不动 SDK 接口，插件只「声明配置」）

| 改动 | 位置 | 成本 |
|---|---|---|
| `classify()` 对未知 code 不再抛错，改为返回一个 `CUSTOM(code)` 兜底 | `DeploymentAccess` | 2 行 |
| `fromCode()` 未知返回 `CUSTOM` 而非 null | `DeployType` | 小 |
| `isDockerLike()` 对 CUSTOM 能表达 | 枚举 | 需改成可比较的位标志 |
| 前端部署选项 | **不用改**（已数据驱动） | 0 |

**能实现的效果**：插件在 `games/*.yml` 或 `DeployConfigDeclaration` 里声明 `deployType: "external"`，向导能选、能填配置；
但**部署/启停/日志还是走内置适配器**——所以这条路**只够做「外部实例登记」**（龙之谷那种只连不管进程的场景）。

### 3.2 路径 B：完整平台化（部署方式成为插件可实现的扩展点）

需要（按依赖顺序）：

1. **把 `DeployType` 从 enum 提升为 SDK 接口** → `<T extends DeployTypeSpec>` 或 `interface DeployType`，内置 4 个作为 `BuiltinDeployType` 常量；
2. **把 `DeployAdapter` 接口迁到 `backend/plugin` 模块**，方法签名去 `Long instanceId`（换成 `InstanceContext`），去 `Map<String,Object>` 魔法键（换成强类型 `DeployConfig`）；
3. **插件子容器注册进工厂**：`DeployAdapterFactory` 增加 `registerPluginAdapter(pluginId, adapter)` / `unregister(pluginId)`，插件加载/卸载时联动；
4. **卸载后的实例处置**：插件卸载 → 该部署方式的实例需要「只读降级」而不是全部报错（依赖 B4/B5 的兜底）；
5. **基础运维契约**：插件适配器必须实现 `start/stop/restart/getLogs/getStatus`，**终端**单独抽象（见 §4）。

口径建议：**路径 B 拆成两期**。一期做 1+2+3+4（部署方式可插件化），二期做终端与控制台抽象。

---

## 4. 关于「进入终端」——现有 SDK 的真实覆盖度

| 目标能力 | 现有宿主能力 | 结论 |
|---|---|---|
| 看日志 | `InstanceQueryService.getInstanceLogs(id, lines)` + `InstanceFileService.tailText` | ✅ 已覆盖 |
| 启动/停止/重启 | `InstanceQueryService.startInstance/stopInstance/restartInstance` | ✅ 已覆盖 |
| 执行单条命令 | `InstanceQueryService.executeCommand` | ✅ 已覆盖（一次性，非交互） |
| **交互式终端（web shell）** | ❌ **插件拿不到** | 宿主 WS `/ws/instance/{id}/console`、`/ws/ssh/{hostId}` 均**未对插件开放** |
| 游戏控制台（RCON 式） | `RconService.execute` | ✅ 已覆盖（但仅 Source 系） |

> `[事实]` WebSocket 在 `WebSocketConfig` / `WebSocketHandlerConfig` 里**静态注册**，插件子容器没有注册入口。
> 这意味着「进入终端」目前**只能是平台内置页面的特权**，插件只能做到「发一条命令、拿回文本」。
>
> 若要满足「平台的终端对任何部署方式都可用」，需要新增一个 WebSocket 注册扩展点（或让宿主提供一个「绑定到实例的 PTY 代理」WS，插件声明如何拉进程即可）。

---

## 5. 对四款新插件的直接结论

| 游戏 | 走路径 A 够吗 | 说明 |
|---|---|---|
| **我的世界** | ❌ 需要路径 B | 要用 PaperMC API 装服务端、要管 `plugins/`、要在容器里进终端 |
| **FiveM** | ⚠️ A 够一半 | LinuxGSM 有 `fivemserver`（可直接用内置 linuxgsm 适配器）；但 GSP 托管的服必须 `external` |
| **龙之谷** | ✅ 路径 A 就够 | 天然是「外部实例」：只连 MSSQL，不管进程。**这正是先做 A 的最好理由** |
| **FreeKill** | ❌ 需要路径 B | 官方无 systemd/Docker，要插件自己定义启动方式（tmux + 工作目录 + `-p` 参数） |

**建议排期：先做路径 A（一周内），拿龙之谷验证「external」模型；同时启动路径 B 的设计（不动代码，先出 ADR）。**

---

## 6. 需要用户拍板

1. **路径 A 先做，还是 A+B 一起上？**（A 是一周量，B 是 3~4 周量且要动 SDK，会影响已有 5 个插件）
2. **`external` 是内置第 5 种部署方式，还是第一个「插件定义的部署方式」？**（前者快，但会让「外部实例」特判继续变多；后者是平台化的试金石）
3. **交互式终端要不要对插件开放？**（开放 = 新的 WS 扩展点 + 安全边界；不开放 = 插件只能发命令拿文本）
4. **插件卸载后，它创建的实例怎么办？**（只读降级 / 禁止卸载 / 强制迁移）

---

## 7. 证据索引

| 文件 | 关键行 |
|---|---|
| `core/.../adapter/DeployAdapter.java` | L20-80 `DeployType` 枚举 + 三个语义方法 |
| `core/.../adapter/DeployAdapterFactory.java` | L28-34 `@PostConstruct` 快照 |
| `core/.../adapter/AbstractDeployAdapter.java` | L29-36 `@Autowired` core Mapper（插件无法继承） |
| `core/.../deploy/DeploymentAccess.java` | L60-72 `classify()` 未知值快速失败 |
| `core/.../service/docker/impl/ContainerAdoptionServiceImpl.java` | L41-45 `Arrays.stream(DeployType.values())` |
| `core/.../plugin/context/PluginSpringContextFactory.java` | L117-169 子容器只注册了宿主**服务接口**，无适配器注册入口 |
| `plugin/.../extension/DeployConfigDeclaration.java` | 插件已能声明部署配置（整节替换） |
| `core/.../config/GameYamlConfig.java` | L711 `supportsDeployType` 无调用方 |
| `plugin/.../service/InstanceQueryService.java` | L66-100 启停/日志/命令已开放 |
| `plugin/.../service/InstanceFileService.java` | L24-132 文件能力已开放 |
| `core/.../config/WebSocketConfig.java` | L39-59 WS 静态注册，无插件入口 |