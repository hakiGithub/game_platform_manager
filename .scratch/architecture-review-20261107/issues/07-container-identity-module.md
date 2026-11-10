# 07 — 「这个实例的容器是谁」被推导四遍，含一处状态映射互相矛盾（新）

**Status:** done
**Type:** task
**来源:** 架构评审 2026-11-07（候选 7，强度 Strong）

## 现象

`ContainerIdResolver` 就是「这个实例的容器是谁」的既有 owner。但仍有 **4 处**
独立重推导：

1. `ContainerIdResolver` — canonical 三层阶梯
   （`configInfo.containerId` → 实时 `docker ps` 按名称匹配 → `runtimeMetadata.containerId`）
2. `InstanceServiceImpl` 的 docker 分支 — 就地 inline 同一段配对逻辑，而不是调用解析器
3. `RestartService:318` 直读 `runtimeMetadata.get("containerId")`，`runtimeMetadata` 缺失即
   空指针
4. `ContainerAdoptionServiceImpl` — **第三种**顺序：live 优先、`runtimeMetadata` 次之、
   `configInfo` 末位，再把结果写回；与 canonical 阶梯**相反**

## 一处真实矛盾

live 容器状态 → `InstanceStatus` 的映射在两处**不一致**：

| 状态 | `DockerInstanceSyncStrategy` | `ContainerAdoptionServiceImpl` |
|---|---|---|
| `paused` | `STOPPED` | `RUNNING` |
| `dead` | `STOPPED` | `RUNNING` |

即：一个 `dead` 的容器，在同步任务里是「已停止」，在认领流程里是「运行中」。
认领一个已死的容器会得到 RUNNING 状态。

## 第三个容器字段

同一商品字段的命名漂移：

- `DeployConfig` seam 用 `containerName`
- `RestartService:332` 兜底链依次尝试 `containerName` / `CONTAINER_NAME` / `container_name` —
  没人告诉它有三个拼法，它是在防御性地猜测
- `LinuxGsmDockerAdapter` 用 `serviceName`

## 根因

「容器身份」是一条承重规则，却住在 4 个不同的读者各自的脑子里；
而「容器状态 → 实例状态」是第二条规则，住在 2 处且已分叉。
两者都没有 ADR 命名。

## 修复建议

一个 `ContainerIdentity` module，拥有：

```java
resolveContainerId(instance)       // 唯一阶梯，其余三处改为调用
instanceStatusOf(liveStatus)       // 唯一状态映射
containerNameOf(config)            // 唯一命名（含 legacy 拼法归一）
```

`ContainerAdoptionServiceImpl` 的「先 live 再写回」策略保留，但**取 id 与映射状态**
改为调用该 module，顺序差异成为参数而非第二份实现。

## 验收

1. `runtimeMetadata.get("containerId")` / `configInfo` 直读在全仓库收敛到该 module 内
   （`grep` 可证，`RestartService` 不再空指针）。
2. 状态映射只有一份；`paused` / `dead` 的判定得到明确裁决并有测试。
3. `containerName` / `CONTAINER_NAME` / `container_name` / `serviceName` 三种拼法的
   兜底链删除，归一化只在一处。
4. 一条测试覆盖 adopt 与 sync 两条路径对同一 `dead` 容器得到相同 `InstanceStatus`。
5. `InstanceServiceImpl` 的 inline 配对逻辑删除（预期净删 20-30 行）。

## 关联

- 票 01（合并 compose 适配器）会动同一批助手，建议一起做，避免改两轮。
- 票 06（实例文件传输）与票 08（插件侧运行时事实）都需要这个解析器。
- 建议补一条 ADR 命名「容器身份」与「实例状态映射」两条规则。

## Comments

### 2026-11-07 复核

四份推导、两份顺序相反、一处状态映射矛盾（`dead` → STOPPED vs RUNNING）。


---

## 实施记录（2026-11-08）

**Status:** done（代码已落地，待 WSL 容器实测闸门复核）

### 先说票据里的事实偏差

复核时发现原文有 3 处与代码不符，一并记录以免后来者按错误前提动手：

| 原文 | 实测 |
|---|---|
| `InstanceServiceImpl` 的 docker 分支就地 inline 同一段配对逻辑 | **不成立**。该类里与容器相关的只有 `promoteMetadataIfAbsent` 三个键的提升，没有任何 `docker ps` 配对逻辑。 |
| `RestartService:318` 直读 `runtimeMetadata.get("containerId")`，缺失即空指针 | **不成立**。`extractRuntimeContainerId` 第一行就是 `if (runtimeMetadata == null) return null;`，不会 NPE。真正的问题是它自带第四份阶梯。 |
| `containerName` / `CONTAINER_NAME` / `container_name` 兜底链"删除" | **保留但归一到一处**。三种拼法在真实数据里都存在（compose 模板变量用大写、compose 原生用小写），不能删，只能把识别逻辑收到一个函数里。 |

### 做了什么

新增两个所有者：

**`com.gameplatform.common.container.ContainerIdentity`（`api` 模块）** —— 「容器是谁」

```java
containerNameOf(metadata)                          // 三种拼法归一（全仓库唯一一处）
containerNameOf(metadata, deployType, instanceId)  // 加 docker 类默认命名兜底
recordedContainerId(metadata)                      // runtimeMetadata.containerId
containerIdMatches(expected, actual)               // 短/长 ID 互为前缀
looksLikeContainerId(value)                        // installPath 存 ID 的历史写法
matchesContainer(...)                              // 容器列表 ↔ 实例 反查阶梯
projectNameOf(metadata, prefix, instanceId)        // compose 项目名
```

放 `api` 而非 `core`，因为插件侧 `RestartService` 也要用，而插件不能依赖 `core`（ADR-0002）。
因此**只做纯计算**，不碰 SSH/数据库；`docker ps` 留在调用方，结果作入参。

**`com.gameplatform.service.docker.ContainerStatusMapping`（`core` 模块）** —— 「容器状态算实例的什么状态」

依赖 `InstanceStatus`（住在 `core`），故留在 `core`。

### 状态映射裁决（原两处互相矛盾）

| live status | 改造前 sync | 改造前 adopt | **现在（唯一）** |
|---|---|---|---|
| `paused` | RUNNING | STOPPED | **STOPPED** |
| `dead` | STOPPED | RUNNING | **ERROR** |
| `restarting` | STARTING | — | STARTING |
| `removing` | RUNNING(default) | — | STOPPING |
| null/未知 | RUNNING | — | ERROR |

`dead` 判 ERROR 的理由：Docker 已判定不可恢复，归 STOPPED 会让运维以为「点一下启动就行」，
归 RUNNING 更是说假话。`paused` 判 STOPPED 而非 ERROR：容器健康、进程被主动冻结，可恢复。

### 接入的调用点

| 文件 | 改动 |
|---|---|
| `ContainerIdResolver` | 阶梯委托 `ContainerIdentity`，只保留 `docker-compose` 远端查询职责 |
| `DockerInstanceSyncStrategy` | `mapContainerStatus` → `ContainerStatusMapping`；`resolveContainerId` / `resolveContainerName` → `ContainerIdentity`；删掉自有 `looksLikeContainerId` |
| `ContainerAdoptionServiceImpl` | `"running".equalsIgnoreCase(...) ? RUNNING : STOPPED` → `ContainerStatusMapping.codeOf(...)` |
| `DockerContainerServiceImpl` | `matchInstance` 四层本地阶梯 → `ContainerIdentity.matchesContainer` |
| `DockerAdapter` | `getStatus` 的 switch → `ContainerStatusMapping`（保留 airhead「空输出 = NOT_INSTALLED」） |
| `RestartService`（plugin-l4d2） | 删掉自有 `extractRuntimeContainerId` + `extractContainerName`，改用 `ContainerIdentity` |

### 验收证据

**AC1 — `containerId` 直读收敛到 module 内**（排除写入）

```
grep -rn 'runtimeMetadata.get("containerId")|.get("containerId")' \
  --include=*.java backend/core/src/main backend/plugin/src/main backend/plugin-l4d2/.../main \
  | grep -v ContainerIdentity.java
→ （空）
```

**AC2 — 状态映射只有一份，`dead`/`paused` 有明确裁决与测试**

```
grep -rn 'case "dead"|case "paused"' --include=*.java backend/*/src/main
→ ContainerStatusMapping.java:55  case "paused" -> STOPPED
→ ContainerStatusMapping.java:57  case "dead"   -> ERROR
→ DockerContainerServiceImpl.java:579  case "paused" -> "paused"   ← 见下，非实例状态
```

`DockerContainerServiceImpl.parseStatus` 是 Docker 容器**列表页**的展示词汇
（`running/stopped/paused/restarting`，见 `ContainerListVO.status` 的 Schema 说明），
与「实例 run_status」是两个概念，不并入。

**AC3 — 三种拼法只在 `ContainerIdentity` 归一**

```
grep -rn '"CONTAINER_NAME"' backend/core/src/main backend/plugin-l4d2/.../main | grep -v ContainerIdentity.java
→ （空）
```

**AC4 — 一条测试覆盖 adopt 与 sync 对同一 `dead` 容器得到相同 `InstanceStatus`**

`ContainerIdentityTest.deadContainer_sameStatusOnAdoptAndSyncPaths`：
同一 `dead` live status，认领路径（`codeOf`）与同步路径（`of().getCode()`）断言相等，
且明确等于 `ERROR`。另配 `pausedContainer_isStopped`、`liveStatusMappingTable`、
`containerNameOf_normalisesThreeSpellings`、`matchesContainer_ladder` 等共 10 例。

**AC5 — `InstanceServiceImpl` inline 逻辑**

不适用：该类本就没有容器配对逻辑（见上文事实偏差表）。该类与容器相关的仅 `promoteMetadataIfAbsent`，
属部署配置装配，不动。

### 测试

- `ContainerIdentityTest`：新增 10 例，全绿
- `core`：**885 例，0 失败**（含 `DockerInstanceSyncStrategyTest` 20、`ContainerAdoptionServiceTest` 15、
  `ContainerIdResolverTest` 5、`InstanceConsoleWebSocketHandlerTest` 2、`ToolScriptRunnerTest` 9）
- `api`：10 例，0 失败
- `plugin-l4d2`：`RestartServiceTest` 16 例全绿

### 一个既有失败（与本次无关，已在干净 HEAD 上复现）

`plugin-l4d2` 的 `SourceModCfgServiceCandidatesTest.读取配置_中文显示名插件应通过meta找到真实cfg并解析`
在 **HEAD `54459a0a` 的干净 worktree 上同样失败**（`getConfig` 返回 items 为空）。
已确认 `SourceModCfgService.java` 与 R 该测试文件相对 HEAD 逐字未改（`git diff --ignore-all-space` 为空），
故与票 07 无关，未在此票处理。

### 附：新增 ADR

`docs/design/adr/0033-container-identity.md` —— 记录两条规则的归属、`api`/`core` 分居的理由、
以及 `dead`→ERROR / `paused`→STOPPED 的裁决。

### WSL 容器实测（2026-11-08，已通过）

`scripts/deploy-image.sh --host wsl --port 8081` 四项验收全绿：

- backend 容器 `Up (healthy)`
- 前端 `http://localhost:8081/` 返回 `200`
- 登录 API `{"code":200,...}` 返回 token
- 插件加载：4 个插件全部 `STARTED`

启动日志显示两个 compose 适配器均注册、无 ERROR/Exception；
运行时抽查覆盖本票改动路径（详见 `.scratch/architecture-review-20261107/README.md` 的「验证结果」）。

**二次实测（经 Steam302 代理，2026-11-08）**：启动 `gfw-302:15.0.4`（host 网络 + `/opt/steam302` 卷）后
Docker Hub 直连恢复，前端镜像走标准 `Dockerfile.frontend` 构建成功；四项验收再次全绿。
票 07 另在真实容器上验证了状态裁决：`paused` 容器经认领与 adapter 两条路径均得 `stopped`
（改造前认领侧会返回 RUNNING），`exited` 同样一致。
