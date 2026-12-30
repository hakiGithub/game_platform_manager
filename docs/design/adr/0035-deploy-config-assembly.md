# ADR-0035: 部署配置的唯一装配点

| 字段 | 值 |
|------|----|
| 状态 | Accepted |
| 日期 | 2026-11-09 |
| 决策者 | User（架构评审 2026-11-07 票 03 实施） |
| 关联 | [ADR-0008](0008-plugin-deploy-config-extension.md)（插件面向配置保持 Map）、[ADR-0009](0009-platform-capability-requirements.md)（数据库装配）、[ADR-0033](0033-container-identity.md) |
| Supersedes | 无 |

## 背景（Context）

「给部署适配器的配置从哪来」有两条独立实现：

| 装配点 | 调用数 | 内容 |
|---|---|---|
| `InstanceServiceImpl.buildDeployConfig` | 14 | 游戏模板 + `defaultPorts` + `configInfo` + `portConfig` + 实例字段 + **`runtimeMetadata` 5 键提升** + `image:tag` |
| `DeployService.getInstanceConfig` | 10 | **只有** `configInfo` + `portConfig` |

第二条少了五步。最关键的缺失是 `runtimeMetadata` 提升：

`projectName` / `workDir` / `containerName` / `shortname` / `serviceName` 在 `preDeploy`
里展开 `~` 之后**只写进 `runtimeMetadata`**，没有回写 `configInfo`。不提升到顶层，
适配器就看不到——compose 适配器只能用实例 ID 推导项目名 `game{id}`，
**对不上真实容器**（用户显式指定过 `projectName` 的实例尤其明显）。

于是经 `DeployService` 进来的 10 个操作（uninstall / start / stop / restart /
getStatus / getLogs / executeCommand / backup / restore / update）都带着一份
「信息不全」的配置进适配器，缺的部分靠适配器内部的兜底链猜。

## 决策（Decision）

### 决策 1：一个装配器，两个入口

```java
@component DeployConfigAssembler
  Map<String,Object> forInstance(Long instanceId)    // 按 ID（DeployService 用）
  Map<String,Object> forInstance(GameInstance inst)  // 按实体（InstanceServiceImpl 用）
```

按实体重载只是为了免去二次查询，**两方法的产物必须完全相同**——
`DeployConfigAssemblerTest.两个入口产生完全相同的配置` 用 `isEqualTo` 锁定这一条。

### 决策 2：`getInstanceConfig` 降级为委托，不是第二份实现

`DeployService.getInstanceConfig` 保留为 10 行委托。删掉它会让 10 个调用点各写一行
`deployConfigAssembler.forInstance(id)`，反而更散。

### 决策 3：`configInfo` 合并时跳过 `database` 键

`configInfo.database` 是部署/更新时按声明组装的**产物**（ADR-0009）。装配时要保留
游戏模板里的 `database` **声明**（含 `portVar` / `passwordVar`），否则旧组装结果
会覆盖声明、变量引用解析不出来。这条例外写在装配器的注释里。

### 决策 4：暂不引入类型化 `DeployConfig` record

评审票同时要求「`DeployAdapter` 不再出现 `Map<String,Object>` 形参」（实测 18 处）与
「`getConfigString`/`getConfigInt`/`getConfigBoolean` 调用数显著下降」（实测适配器内 73 处）。

那是一次性改 5 个适配器 × 18 个接口方法 + 24 个调用点的大改，且每条
「读不到就按实例 ID 推导」的兜底链重新审视都是一次静默行为变更。

而票自己认定的「真正的问题」——两条路径内容不同导致 10 个调用静默缺字段——已经修掉。
类型化是**收益递减**的后续优化，应按适配器逐个迁移、每个配一组「record 与 Map 等价」
的回归测试，而不是一次性替换 18 个签名。

**若将来做**：`DeployConfig` 应成为本装配器的返回类型，`AbstractDeployAdapter` 的
`getConfigXxx` 助手退化为 record 字段访问。ADR-0008 的插件侧契约（Map）不受影响。

## 后果（Consequences）

**收益**

- 两个装配点收敛为一个 owner；`buildDeployConfig` 已删除
- `DeployService` 路径的 10 个操作不再带着缺字段的配置进适配器
- `database` 声明的保留规则集中在一处并有注释

**代价**

- 新增一个 `@Component` + 两个重载。相比「两个方法各自实现」，这是净收益。
- 类型化仍欠着；`Map` 形参的 18 个签名未动。

## 验证

- `DeployConfigAssemblerTest` **9 例**：两入口等价、5 键提升、空值补位、模板+defaultPorts
  注入、`database` 不覆盖声明、`image:tag` 组合、portConfig 优先级、元数据缺失降级、
  实例不存在返回空 Map
- `core` 全量 **912 例 0 失败**
- WSL 实测：实例 10（docker-compose）经 `DeployService` 路径返回 `running / 运行中`
  （容器实际 Up），证明 `projectName`/`workDir` 提升后适配器找到了真实项目
