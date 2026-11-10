# 04 — 部署方式能力表在四处重述，已漂成三种显示名（重开）

**Status:** done
**Type:** task
**来源:** 架构评审 2026-11-07（候选 4，强度 Strong）
**前身:** `.scratch/architecture-review-20261021/issues/02-deploy-type-vocabulary-owner.md`（标为 done，实际未落地）

## 现象

`'linuxgsm-docker'` 字面量在前端仍有 **22 处**；后端 9 个文件用字符串比较，
不存在任何 deployType module。

同一个 `linuxgsm-docker` 在前端已有 **三种不同的用户可见显示名**：

| 位置 | 显示名 |
|---|---|
| `views/instance/detail.vue:229-260` | `LinuxGSM Docker 部署` |
| `views/game/index.vue:341-350` | `LinuxGSM Docker` |
| `detail.vue` 第三张表 | `LGSM Docker` |

四处各自维护「这个部署方式是不是 docker 类 / 能不能被认领」：

- `views/instance/detail.vue:229-260` — 三张标签表
- `views/instance/deploy.vue:68-70,243,713,1332,1626` — 5 个字面量数组（其中 docker 家族判断内联 3 次）
- `views/game/index.vue:341-350` — 5 项表，含 `native`；detail.vue 的表只有 4 项
- `components/docker/AdoptInstanceDialog.vue:144` — `ADOPTABLE` 列表

## 顺带暴露的真实不一致

`game/index.vue` 知道 5 种部署类型（含 `"native"`），而 `detail.vue` 的映射表只有 4 种，
缺失时回退为 `"-"`。合并时必须就「到底几种」做出裁决。

## 根因

部署方式是一个闭集枚举，但它的能力（是否 docker 类、是否可认领、标签名、tag 类型）
和展示名被分散在四个视图里各自重述。ADR-0010 决策 6 与 ADR-0023 都已命名过这些能力，
却没有一个 module 拥有它们。

## 修复建议

照抄 `utils/instanceStatus.js` 的既有先例，新建 `utils/deployType.js`（或等价 module），
导出一张表 + 谓词：

```js
// 一张表，能力作为列
[{ type: 'docker',           label: 'Docker',           tag: 'primary', adoptable: true  },
 { type: 'docker-compose',   label: 'Docker Compose',   tag: 'success', adoptable: true  },
 { type: 'linuxgsm-docker',  label: 'LinuxGSM Docker',  tag: 'danger',  adoptable: true  },
 { type: 'linuxgsm',         label: 'LinuxGSM',         tag: 'info',    adoptable: false }]

isDockerLike(type)  // ADR-0010 决策 6 的共享语义
isAdoptable(type)   // ADR-0023
labelOf(type) / tagOf(type)
```

四个视图改为 import，不再保留任何数组。后端同步收一个 `DeployType` 常量/enum owner。

## 验收

1. 前端 `'linuxgsm-docker'` 字面量集中到**一处**（该 module 内的表定义）。
2. `detail.vue` / `deploy.vue` / `game/index.vue` / `AdoptInstanceDialog.vue`
   四处的表全部删除，改为调用该 module。
3. 三种显示名统一为一种；`native` 是否属于集合得到明确裁决并有注释说明。
4. 一条单元测试覆盖 `isDockerLike` / `isAdoptable` 的全组合。
5. 后端 9 处字符串比较收敛到同一个 owner（enum 或常量类）。
6. **验收需附代码证据**（grep 计数），不接受仅文档变更。

## 关联

- 实现 ADR-0010 决策 6、ADR-0023。
- 与票 03（类型化配置）相邻：`DeployConfig.deployType` 应当是同一套词汇。

## Comments

### 2026-11-07 复核（重开）

字面量 22 处未变，无 deployType module。已漂出三种显示名与一处集合大小不一致。


---

## 实施记录（2026-11-09）

**Status:** done

### 先修正票据里的数字

| 票据陈述 | 实测 |
|---|---|
| 前端 `'linuxgsm-docker'` 字面量 **22 处** | 改造前实测 **12 处**（`grep` 不含注释）。数字偏大，但「集中到一处」的目标不受影响 |
| 后端 9 个文件用字符串比较 | 实测 **9 处**比较点，分布在 8 个文件 ✅ |
| 三种显示名 | ✅ 成立（`LinuxGSM Docker 部署` / `LinuxGSM Docker` / `LGSM Docker`） |
| `game/index.vue` 知道 5 种、`detail.vue` 只 4 种 | ✅ 成立 |

### native 的裁决（票据要求明确裁决）

**`native` 不是第五种部署类型。** 它是游戏元数据里的历史别名：
后端 `DeploymentAccess.classify()` 把 `null`/空/`"native"` 一律归一为 `linuxgsm`，
`DeployType` 枚举只有 4 个值。

因此：
- `utils/deployType.js` 的表只有 **4 项**，不为 `native` 单列
- `normalise()` 在入口把 `native` 折叠成 `linuxgsm`——旧数据仍正确显示，且不制造第五种类型
- `deploy.vue` 的下拉仍保留「原生部署」一项（用户需要从向导里选它），
  **但它映射到 `linuxgsm`，不是独立类型**，代码里已加注释说明

### 前端：新建 `utils/deployType.js`

照抄 `utils/instanceStatus.js` 的既有先例（ADR-0005 的前端映射），一张表 + 谓词：

```js
DEPLOY_TYPE                       // 4 个代码常量（全仓库唯一出现这些字符串的地方）
allDeployTypes()                  // 返回副本，调用方改不坏内部表
normalise(t)                      // native/null/空 → linuxgsm
isDockerLike(t)                   // ADR-0010 D6
isAdoptable(t)                    // ADR-0023
labelOf(t) / shortOf(t) / tagOf(t)
```

四个视图改为调用：

| 文件 | 删除的东西 |
|---|---|
| `views/instance/detail.vue` | 三张映射表（`getDeployTypeText` / `getDeployTypeTagType` / `getDeployTypeShort`），改为 `labelOf`/`tagOf`/`shortOf` |
| `views/instance/deploy.vue` | 1 个内联 inclusions 判断 + 2 处模板内联数组 + 1 处 compose 判断 + 1 处提交路径判断 + 选项表里 4 个 `value` 字面量 |
| `views/game/index.vue` | 5 项映射表（含 `native`），改为 `labelOf`/`tagOf` |
| `components/docker/AdoptInstanceDialog.vue` | `ADOPTABLE` 硬编码数组，改为从 `allDeployTypes().filter(adoptable)` 派生 |

**一处实现细节值得记录**：`entryOf()` 先短路空值再 `normalise`。因为
「分类」和「展示」是两件事——分类上 `null` 算 `linuxgsm`（后端就这么归一），
但展示上应该显示 `-` 而不是说成 "LinuxGSM"。测试
`未知类型有稳定回退` 锁定这一点。

### 后端：能力归 `DeployType` 枚举

不给后端再造一个 module——`DeployAdapter.DeployType` 已经是这个闭集的 owner，
缺的是把**能力**也放进去。新增三个实例方法：

```java
isDockerLike()             // ADR-0010 D6
isAdoptable()              // ADR-0023（恰好等于 isDockerLike：认领即接管容器）
supportsComposeVariables() // 只有 docker-compose / linuxgsm-docker
```

`DeploymentAccess` 改为委托枚举，并新增 `supportsComposeVariables(String)` 归一入口。
`isNativeDeploy` 改为 `!isDockerDeploy`（补集，不会再次分叉）。

收敛的 9 处比较：

| 文件 | 原判断 | 现在 |
|---|---|---|
| `ContainerIdResolver` | `"docker".equals \|\| "linuxgsm-docker".equals` | `type == DOCKER \|\| type == LINUX_GSM_DOCKER` |
| `ContainerIdResolver` | `"docker-compose".equals` | `type == DOCKER_COMPOSE` |
| `ContainerAdoptionServiceImpl` ×2 | `"docker-compose".equals` | `isComposeDeploy(deployType)` |
| `ContainerAdoptionServiceImpl` | `List.of("docker","docker-compose","linuxgsm-docker")` | 从枚举 `filter(isAdoptable)` 派生 |
| `GameServiceImpl` | `"docker-compose".equals \|\| "linuxgsm-docker".equals` | `resolved.supportsComposeVariables()` |
| `DockerInstanceSyncStrategy` | `"docker-compose".equals` | `DeployType.fromCode(...) == DOCKER_COMPOSE` |
| `InstanceServiceImpl` ×2 | `!"linuxgsm-docker".equals` | `DeployType.fromCode(...) != LINUX_GSM_DOCKER` |
| `RconConnectionResolver` | `"native".equals \|\| "linuxgsm".equals` | `!type.isDockerLike()`（带 null 归一） |

### 验收证据

**AC1 — 前端字面量集中到一处**

```
grep -rn "'linuxgsm-docker'\|\"linuxgsm-docker\"" frontend/src --include=*.vue --include=*.js \
  | grep -v 注释 | grep -v deployType.js:35
→ （空）
```

**AC2 — 四处的表全部删除**：`detail.vue` / `deploy.vue` / `game/index.vue` /
`AdoptInstanceDialog.vue` 均已改为 import，无残留数组。

**AC3 — 显示名统一 + native 裁决**
`labelOf` 统一返回 `LinuxGSM Docker`（不再有 `... 部署` 后缀漂移）；
`shortOf` 保留 `LGSM Docker` 仅作空间紧张处的缩略；
`native` 裁决为「历史别名，折叠进 linuxgsm」，写进 module 的 javadoc 与测试。

**AC4 — 单元测试覆盖全组合**

- 前端 `deployType.test.js` **8 例**：闭集 4 种、副本不可篡改、native 归一、
  `isDockerLike` 全组合、`isAdoptable` 全组合、显示名统一、未知类型回退、表结构完整性
- 后端 `DeployTypeCapabilityTest` **6 例**：闭集、`isDockerLike`、`isAdoptable`、
  `supportsComposeVariables`、**`DeploymentAccess` 逐项委托枚举**（防再次分叉）、
  native/null/空 归一

**AC5 — 后端 9 处收敛**

```
grep -rn '"docker"\.equals\|"docker-compose"\.equals\|"linuxgsm-docker"\.equals\|"linuxgsm"\.equals' \
  backend/core/src/main backend/plugin-l4d2/.../main | grep -v DeploymentAccess.java
→ （空）
```

**AC6 — 证据即上述 grep 计数**，非仅文档变更。

### 测试

- 后端 `core` 全量 **903 例 0 失败**（+6 例新测试）
- 前端 `vitest` **611/612 通过**；唯一失败是 `host.test.js` 的既有超时（已在干净 HEAD 复现，票 02 记录过）
- 前端 `vite build` 通过
- `plugin-l4d2-core` 编译通过

### WSL 容器实测（2026-11-09，已通过）

四项验收全绿（backend healthy / 前端 200 / 登录 API / 4 插件 STARTED）。针对本票的运行时取证：

| 验证项 | 结果 |
|---|---|
| `DeployConfigVO` 的 `supportsComposeVariables` 分支 | `games/2/deploy-config/linuxgsm-docker` → `tmpl=True, vars=4, namedVolumes=1`；同游戏 `docker` → `tmpl=False, vars=0`。**谓词分支正确** |
| 认领的枚举派生列表 | 以 `linuxgsm` 认领 → `认领仅支持 Docker 类部署方式`（正确拒绝）；以 `docker-compose` 认领 → 越过类型校验进到变量校验（正确放行） |
| 实例列表 deployType 渲染 | 3 个实例分别 `docker-compose`×2 / `linuxgsm-docker`×1，全部正常 |

> 环境注记：WSL 重启后主机记录 IP 过期（`192.168.111.253` → 实际 `192.168.31.85`），
> 首次认领测试 SSH 超时。临时改 IP 完成验证后已还原，与本票改动无关。
