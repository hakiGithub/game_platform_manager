# ADR-0033: 容器身份与容器状态映射的单一所有者

| 字段 | 值 |
|------|----|
| 状态 | Accepted |
| 日期 | 2026-11-08 |
| 决策者 | User（架构评审 2026-11-07 票 07 实施） |
| 关联 | [ADR-0005](0005-run-status-vocabulary-unification.md)（状态词汇表）、[ADR-0002](0002-main-app-plugin-scope-isolation.md)（模块依赖方向）、[ADR-0023](0023-container-adoption.md)（容器认领） |
| Supersedes | 无 |

## 背景（Context）

「这个实例的容器是谁」是一条承重规则：控制台 `docker exec`、文件路由、重启、状态同步、容器认领全都依赖它。但它没有 owner，四个读者各写一份阶梯：

| 读者 | 阶梯 |
|---|---|
| `ContainerIdResolver`（core） | `configInfo.containerId` → 实时 `docker ps` 按名匹配 → `runtimeMetadata.containerId` |
| `DockerInstanceSyncStrategy`（core） | `runtimeMetadata.containerId` → `installPath` 猜 ID → 容器名 → 项目前缀 → 多字段 |
| `ContainerAdoptionServiceImpl`（core） | **相反**：live 优先 → `runtimeMetadata` → `configInfo`，再写回 |
| `RestartService`（plugin-l4d2） | 又一次自己拼 `runtimeMetadata.containerId` → `configInfo` 容器名 |

同一商品字段还漂了三种拼法：`containerName`（seam 约定）、`CONTAINER_NAME`（compose 模板变量）、`container_name`（compose 原生）。四个读者各带一条兜底链在猜。

更严重的是「容器状态 → 实例状态」这条第二条规则，已经分叉成互相矛盾的两份：

| live status | `DockerInstanceSyncStrategy` | `ContainerAdoptionServiceImpl` |
|---|---|---|
| `paused` | `RUNNING` | `STOPPED` |
| `dead` | `STOPPED` | `RUNNING` |

后果不是风格问题：**认领一个已死的容器会得到 RUNNING**，而同一个容器在同步任务里被显示为「已停止」。

## 决策（Decision）

### 决策 1：容器身份归 `ContainerIdentity`（住在 `api` 模块）

`com.gameplatform.common.container.ContainerIdentity` 是「这个实例的容器是谁」的唯一所有者，阶梯固定为：

1. `runtimeMetadata.containerId`
2. 容器名（三种拼法归一）
3. `docker` 类默认命名 `game-instance-{id}`
4. `docker-compose` 项目名前缀 `{projectName}_`

**为什么住在 `api` 而不是 `core`**：插件侧（`RestartService`）也要用这条阶梯，而插件不能依赖 `core`（ADR-0002）。因此本类**只做纯计算**，不碰 SSH/数据库；需要远端查询的部分（`docker ps`）留在调用方，查询结果作为入参传进来。

提供的纯函数：

```java
String  containerNameOf(metadata)                          // 三种拼法归一（全仓库唯一一处）
String  containerNameOf(metadata, deployType, instanceId)  // 加默认命名兜底
String  recordedContainerId(metadata)                      // runtimeMetadata.containerId
boolean containerIdMatches(expected, actual)               // 短/长 ID 互为前缀
boolean looksLikeContainerId(value)                        // installPath 存 ID 的历史写法
boolean matchesContainer(...)                              // 容器列表 ↔ 实例 反查
String  projectNameOf(metadata, prefix, instanceId)        // compose 项目名
```

`ContainerIdResolver` 保留为**远端查询的唯一入口**（`docker-compose` 容器重建后 ID 会变，必须实时查），但阶梯委托给 `ContainerIdentity`，不再自带副本。

### 决策 2：容器状态映射归 `ContainerStatusMapping`（住在 `core`）

`com.gameplatform.service.docker.ContainerStatusMapping.of(liveStatus)` 是唯一映射。裁决：

| live status | InstanceStatus | 理由 |
|---|---|---|
| `running` | `RUNNING` | — |
| `restarting` | `STARTING` | 重启中尚未可服务 |
| `removing` | `STOPPING` | — |
| `paused` | **`STOPPED`** | 进程被冻结、游戏不可服务。原同步判 `RUNNING` 是错的 |
| `exited` / `terminated` / `created` | `STOPPED` | — |
| `dead` | **`ERROR`** | 容器已死且不可恢复，需人工介入；与「用户主动停止」区分。原认领判 `RUNNING` 是错的，原同步判 `STOPPED` 抹掉了故障 |
| null / 空 / 未知 | `ERROR` | 观测失败 ≠ 运行中 |

**为什么住在 `core`**：依赖 `DeployAdapter.InstanceStatus`，而该枚举住在 `core`。若要让插件也用，需先把 `InstanceStatus` 上提到 `api`——那是一次独立的词汇表迁移（ADR-0005 的后续），不塞进本次改造。

### 决策 3：`dead` 判 `ERROR` 而不是 `STOPPED`

`dead` 表示 Docker 已判定该容器不可恢复，人工介入前不会自己好。归为 `STOPPED` 会让运维以为「点一下启动就行」，而归为 `RUNNING` 更是直接说假话。判 `ERROR` 才能触发异常态的运维动作。

`paused` 与之相对：容器健康、进程被管理员主动冻结，判 `STOPPED`（可恢复），不是 `ERROR`。

## 后果（Consequences）

**收益**

- 「修一次日志取回只到达一种部署类型」这类漂移在容器身份上不再可能：阶梯只有一份。
- 认领一个 `dead` 容器不再谎报 RUNNING；同步与认领对同一容器给出同一个 `InstanceStatus`。
- 容器名的三种拼法只在一处归一，新增读者不会再造第四条兜底链。

**代价**

- 两条规则分居两个模块（`api` / `core`），因为依赖方向相反。已在两个类的 javadoc 里互相指路。
- `InstanceStatus` 仍住 `core`，插件侧暂时无法直接用 `ContainerStatusMapping`；若将来需要，是一次独立的词汇表上提。

## 验证

- `ContainerIdentityTest`（10 例）：`dead`/`paused` 裁决、三拼法归一、短长 ID、项目名、反查阶梯。
- `DockerInstanceSyncStrategyTest`、`ContainerAdoptionServiceTest`、`ContainerIdResolverTest`、`RestartServiceTest` 全绿。
- 全量后端测试：`api` 10 + `core` 885 例 0 失败（`plugin-l4d2` 的 `SourceModCfgServiceCandidatesTest` 有 1 例在 HEAD 上即失败的既有用例，与本 ADR 无关，已在票 07 记录）。
