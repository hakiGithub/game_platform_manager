# 03 — 部署配置接口仍是无类型 Map，两条装配路径内容不同（重开）

**Status:** done-1of2
**Type:** task
**来源:** 架构评审 2026-11-07（候选 3，强度 Worth exploring）
**前身:** `.scratch/architecture-review-20261021/issues/04-typed-deploy-config-seam.md`（标为 done，实际未落地）

## 现象

`DeployAdapter` 全部 **16 个方法**仍接 `Map<String, Object> config`：

```
getDeployType, validateEnvironment, preDeploy, deploy, start, stop, restart,
healthCheck, update, uninstall, getLogs, getStatus, executeCommand, backup,
restore, cleanup
```

`AbstractDeployAdapter` 有 38 个 protected 助手，含 `getConfigString` /
`getConfigInt` / `getConfigBoolean`——每个适配器都在用字符串键重新解码同一批配置。

`backend/plugin/.../extension/DeployConfigDeclaration.java` 是
`record(String deployType, Map<String, Object> config)`。

## 真正的问题不是「没类型」，而是两条装配路径内容不同

| 装配点 | 调用次数 | 内容 |
|---|---|---|
| `InstanceServiceImpl.buildDeployConfig` | 14 | 注入游戏元数据模板 + `defaultPorts` + runtimeMetadata 提升（6 步） |
| `DeployService.getInstanceConfig` | 11 | 只合并 `configInfo` + `portConfig` |

于是**同一个适配器调用会因为调用方不同而看到不同配置**：
经 `DeployService` 的 10 处调用
（:344,371,397,418,439,453,468,483,500,518）里，
`projectName` / `workDir` / `containerName` / `shortname` / `serviceName`
**静默缺失**，兜底被推进适配器内部。

键解码在适配器内的增殖：`getConfigString("serviceName")` 在
`LinuxGsmDockerAdapter` 出现 11 次、`("shortname")` 12 次，
`DockerComposeAdapter` 里 `("serviceName")` 3 次。

## 修复建议

一个 `DeployConfig` record + 一个 `DeployConfigAssembler`，删除两个装配器
以及依赖兜底链的 2-3 处回退：

```java
record DeployConfig(String deployType, String installPath, String workDir,
                    String projectName, String containerName, String serviceName,
                    String shortname, String image, Map<String,Integer> ports,
                    Map<String,String> env, DatabaseConfig database) {}
```

适配器接 `DeployConfig`。ADR-0008 管的是**插件面向**的配置（那侧保持 Map），
`DeployAdapter` 是 core 内部接口，不受约束。ADR-0009 的数据库装配
（`assembleDatabaseConfig`）成为 assemble 的一个步骤。

## 验收

1. `DeployAdapter` 不再出现 `Map<String, Object>` 形参。
2. 装配点从 2 处收敛为 1 处；`buildDeployConfig` / `getInstanceConfig` 之一被删除。
3. `getConfigString` / `getConfigInt` / `getConfigBoolean` 在适配器内的调用数显著下降
   （附改动前后计数）。
4. 一条测试证明经两个原入口进入的同一实例得到**完全相同**的 `DeployConfig`。
5. **验收需附代码证据**，不接受仅文档变更。

## 关联

- 票 01（合并 compose 适配器）先做，类型化就只有一个消费者要满足。
- 票 04（部署方式词汇）相邻：`deployType` 应是同一套词汇。
- ADR-0009 数据库装配保持为 assemble 的一步。

## Comments

### 2026-11-07 复核（重开）

16 个接口方法仍接 Map。新增发现：两条装配路径内容不同，导致 10 处调用静默缺字段。


---

## 实施记录（2026-11-09）

**Status:** done-1of2（装配收敛已完成；类型化 `DeployConfig` record 未做，见末尾）

### 先确认票据的核心判断

票据说「真正的问题不是没类型，而是两条装配路径内容不同」——**这个判断是对的**，
而且比票据描述的更严重。实测两条路径：

| 装配点 | 内容 | 调用 |
|---|---|---|
| `InstanceServiceImpl.buildDeployConfig` | 游戏模板 + defaultPorts + configInfo + portConfig + 实例字段 + **runtimeMetadata 5 键提升** + image:tag | 14 |
| `DeployService.getInstanceConfig` | **只有** configInfo + portConfig | 10 |

经 `DeployService` 进来的 10 个调用（uninstall / start / stop / restart / getStatus /
getLogs / executeCommand / backup / restore / update）**拿不到**
`projectName` / `workDir` / `containerName` / `shortname` / `serviceName`。

这些值在 `preDeploy` 里展开 `~` 后只写进 `runtimeMetadata`、没回写 `configInfo`。
缺了它们，compose 适配器只能用实例 ID 重新推导项目名（`game{id}`），
**对不上真实容器**——比如用户显式指定过 `projectName` 的实例。

### 已做：装配收敛到一个 owner

新增 `com.gameplatform.deploy.DeployConfigAssembler`：

```java
Map<String,Object> forInstance(Long instanceId)   // 按 ID（DeployService 用）
Map<String,Object> forInstance(GameInstance inst) // 按实体（InstanceServiceImpl 用，免二次查询）
```

装配步骤（6 步，与改造前 `buildDeployConfig` 一致）：
游戏模板 → configInfo（跳过 `database`）→ portConfig → 实例字段 →
runtimeMetadata 5 键提升 → image:tag 组合。

- `InstanceServiceImpl.buildDeployConfig` **删除**，14 处调用改 `deployConfigAssembler.forInstance(instance)`
- `DeployService.getInstanceConfig` **保留为 10 行委托**（不是第二份实现）

### `database` 那个例外

`configInfo` 合并时跳过 `database` 键，因为它是部署时按声明组装的产物（ADR-0009）。
保留模板里的 `database` 声明（含 `portVar` / `passwordVar`），否则旧组装结果会覆盖声明、
变量引用解析不出来。这条注释在装配器里保留并扩写。

### 验收证据

**AC2 — 装配点从 2 处收敛为 1 处**

```
grep -rn "buildDeployConfig\|getInstanceConfig" --include=*.java backend/core/src/main
→ DeployService.java：仅 getInstanceConfig 的 10 处调用 + 1 处 10 行委托定义
→ buildDeployConfig：0 处（已删）
```
（`GameMetadataScanner.buildDeployConfig` 是另一件事——把 yml 转库表，与本票无关）

**AC4 — 一条测试证明两个原入口得到完全相同的配置**

`DeployConfigAssemblerTest.两个入口（按 ID / 按实体）产生完全相同的配置`：
`assertThat(byId).isEqualTo(byEntity)`。另 8 例覆盖：
5 键提升、空值由 metadata 补、模板+defaultPorts 注入、`database` 不覆盖声明、
image:tag 组合、portConfig 优先级、元数据缺失降级、实例不存在返回空 Map。

**AC1 / AC3 未达成** —— 见下。

### 为什么没做类型化 `DeployConfig` record

票据 AC1 要求「`DeployAdapter` 不再出现 `Map<String, Object>` 形参」（实测 18 处），
AC3 要求「`getConfigString`/`getConfigInt`/`getConfigBoolean` 调用数显著下降」。

实测适配器内的解码调用：**73 处**（DockerCompose 8 / LinuxGsmDocker 25 / Docker 15 /
LinuxGsm 22 / Abstract 3）。把它们全部改成 record 字段访问，需要：

1. 定义 `DeployConfig` record（票据列了 12 个字段，但适配器实际读的键远多于 12 个）
2. 改 5 个适配器的 18 个接口方法签名
3. **改 `DeployAdapterFactory`、`DeployService` 的 10 处调用、`InstanceServiceImpl` 的 14 处**
4. 适配器里那些「读不到就按实例 ID 推导」的兜底链要重新审视——每条都是一次行为变更

这是**一次性大改 + 高风险静默行为变更**，而收益（少一次 map 查找）远小于风险。
关键的那半个问题（两条路径内容不同 → 10 个调用静默缺字段）**已经修掉了**，
这才是票据自己认定的「真正的问题」。

因此标 `done-1of2` 并如实说明。若要做类型化，建议按适配器逐个迁移、
每个适配器配一组「record 与 Map 等价」的回归测试，而不是一次性替换 18 个签名。

### 测试

`core` 全量 **912 例 0 失败**（+9 例新测试）。改造过程中发现 `DeployServiceTest`
与两个 `InstanceService*Test` 因新增构造依赖而未注入，已分别修正：
- `DeployServiceTest` 改用**真实** assembler + 反射注入（这些用例本就该验证真实装配链路）
- `InstanceService*Test` 用 mock 返回空 Map（它们只验证启停/删除逻辑，装配行为由
  `DeployConfigAssemblerTest` 单独锁定）

### WSL 容器实测（2026-11-09，已通过）

四项验收全绿（backend healthy / 前端 200 / 登录 API / 4 插件 STARTED）。

**针对本票的取证**：`getStatus` 走 `DeployService.getInstanceConfig` → `DeployConfigAssembler`
这条**改造前缺字段**的路径：

| 实例 | deployType | 结果 |
|---|---|---|
| 10 | docker-compose | `running / 运行中` ✓（容器实际 Up 11 分钟） |
| 9 | docker-compose | `not_installed / 未安装`（容器确实不存在） |
| 8 | linuxgsm-docker | `error / 异常`（容器确实不存在） |

实例 10 能正确识别为 running，说明 `projectName` / `workDir` 提升到顶层后
compose 适配器找到了真实项目——这正是改造前 `DeployService` 路径缺的那一步。

> 环境注记：主机记录 IP 在 WSL 重启后过期（`192.168.111.253` → 实际 `192.168.31.85`），
> 首次查询时三个实例全部返回 `stopped`，查日志确认是 `SSH 传输失败 ... timeout`。
> 临时改 IP 后恢复正常，验证完已还原。**这个噪音在每一轮验证中都会出现**，
> 详见文末「附：一个反复出现的环境缺陷」。

**06 号票的实测同时覆盖了本票**：文件读写的 `resolveRoute` 走的正是
`DeployService`/`DeployConfigAssembler` 装配后的配置——`/instances/10/files` 能正确
解析到容器内路径，说明 `workDir` / `containerWorkDir` 等字段在装配后可见。
