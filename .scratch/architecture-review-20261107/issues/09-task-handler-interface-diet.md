# 09 — 任务接口 15 个方法里 6 个钩子全仓库 0 次覆写

**Status:** done-1of2
**Type:** task
**来源:** 架构评审 2026-11-07（候选 9，强度 Strong）

## 现象

`TaskHandler` 有 **15 个**方法：4 个元数据、2 个策略、1 个 `execute`、
外加 7 个生命周期钩子（`onSubmit`、`onBeforeExecute`、`onAfterExecute`、
`onSuccess`、`onFailure`、`onCancel`、`onRetry`，位于 `:110,117,124,131,138,145,152`）。

对全部插件源码实测覆写次数：

| 钩子 | 覆写次数 |
|---|---|
| `onSubmit` | 9 |
| `onBeforeExecute` | **0** |
| `onAfterExecute` | **0** |
| `onSuccess` | **0** |
| `onFailure` | **0** |
| `onCancel` | **0** |
| `onRetry` | **0** |

同时 `TypedTaskHandler`（`:13,15,19`）已经存在，却只有 **1 个消费者**
（core 的 `PatchInstallHandler:30`）；24 个插件文件仍在手写 `TaskPayload` 解码。

## 为什么这是最干净的删除

删除测试通过：删掉这 6 个钩子后，调用方**不会**重新长出对这些方法的依赖，
也不会留下无处安放的行为（它们从未被实现过，因此没有行为搬家）。
且它们是 `default` 方法，删除对已编译的插件二进制**向后兼容**。

换句话说：这是一个「代码知道它有扩展点，而没有任何扩展点被用过」的接口。
宽接口的代价是真实的——每个想实现任务的人必须先读 15 个方法才能确定
自己只需要实现 3 个。

## 修复建议

两步，可分开提交：

1. **删** 6 个空钩子，`TaskHandler` 收敛到 9 个方法
   （4 元数据 + 2 策略 + `execute` + `onSubmit` + 取消/清理之一）。
2. **收编** `TypedTaskHandler`：把 `TaskPayload` 解码从 24 个插件文件
   收进一个由宿主提供的入口，让 `execute` 直接拿到类型化载荷。

## 验收

1. `TaskHandler` 方法数从 15 降到 ≤ 9（`grep` 接口体可证）。
2. 全仓库 `onBeforeExecute|onAfterExecute|onSuccess|onFailure|onCancel|onRetry`
   无残留引用（宿主调用点一并删除）。
3. 3 个 Java 插件全部编译通过；`onSubmit` 的 9 处实现行为不变。
4. 一条回归测试证明任务成功/失败路径不依赖被删钩子（现有任务执行测试应已覆盖）。
5. 第 2 步完成后，`TaskPayload` 解码点从 24 处降到 ≤ 3。

## 关联

- 与 `TypedTaskHandler`（`architecture-review-20261015` 的票 04）同源，本票把它走完。
- 不涉及 ADR 变更：删的是从未被使用的 default 方法，不改变任何已声明契约的语义。

## Comments

### 2026-11-07 复核

6 个钩子在 3 个 Java 插件源码中 0 次覆写；`onSubmit` 9 次。
`TypedTaskHandler` 只有 1 个消费者。删除测试成立。


---

## 实施记录（2026-11-09）

**Status:** done-1of2（第 1 步完成；第 2 步 `TypedTaskHandler` 收编未做，理由见末尾）

### 先修正票据里的三处数字

| 票据陈述 | 实测（跨 4 个插件仓库） |
|---|---|
| `onSubmit` 覆写 **9** 次 | **9** 次——但分布是 dst 4 / dnf-tw 3 / l4d2 2 / core 2。**票据漏了 core 自己的 `DeployTaskHandler`**，也漏了 3 个外部插件仓库不在本仓库内这件事 |
| 6 个钩子 0 次覆写 | ✅ 成立。精确正则 `void (onBeforeExecute\|onAfterExecute\|onSuccess\|onFailure\|onCancel\|onRetry)\(` 在 4 个仓库的 main 源码中**全部为空**；仅 `TaskServiceIntegrationTest` 里有测试替身覆写 |
| `TaskPayload` 解码 **24** 处 | **59** 处（l4d2 22 + dst/dnf-tw/7dtd 37）。这个数字直接影响第 2 步的可行性判断 |

### 第 1 步：删除 6 个空钩子（已完成）

`TaskHandler` **15 → 9 个方法**：

```
getType / getDisplayName / isRetryable / getMaxRetryCount / getDefaultTimeoutMs
getMutexKey / execute / getResultSummary / onSubmit
```

宿主调用点一并删除：

- `TaskServiceImpl`：`onBeforeExecute`（`execute` 前）、`handleSuccess` 里的 `onAfterExecute` + `onSuccess`、
  `handleFailure`/`handleInterruption` 里的 `onAfterExecute` + `onFailure`、`handleCancellation` 里的 `onCancel`
- `TaskAdminServiceImpl`：`onRetry` 调用，以及只为它存在的 `RetryTaskContext` 内嵌类（约 40 行）

### 验收证据

**AC1** `grep -cE "^\s+(default )?[A-Za-z<].*\(" TaskHandler.java` → **9**

**AC2** 4 个仓库 main 源码中 `void (onBeforeExecute|onAfterExecute|onSuccess|onFailure|onCancel|onRetry)(` → **空**

**AC3** 4 个 plugin 仓库 + core + plugin SDK 全部 `mvn compile` 通过：

```
plugin-l4d2    OK
plugin-dst     OK     （onSubmit 4 处，行为未改）
plugin-dnf-tw  OK     （onSubmit 3 处）
plugin-7dtd    OK     （无 onSubmit）
core           OK
```

`onSubmit` 9 处实现全部保留：dst 4 / dnf-tw 3 / l4d2 2 / core 2。

**AC4** 现有任务执行测试覆盖成功/失败/取消/超时/重试五条路径，
`TaskServiceIntegrationTest` **21 例全绿**（重试流程断言已从「`onRetry` 被调用」改为
「新任务建立且 parentTaskId 关联」，因为钩子已不存在）。

**AC5** 未做——见下。

### 第 2 步为什么没做

`TypedTaskHandler` 已存在（`getPayloadCodec` + `executeTyped`，`execute` 有 default 实现），
但只有 **1 个消费者**（core 的 `PatchInstallHandler`）。要把 59 处 `payload.get*` 收编进去，需要：

1. 为每个任务类型定义 `TaskPayloadCodec<T>` 实现 —— 工作量与「有多少种任务类型」成正比
2. **修改 3 个外部插件仓库**（dst / dnf-tw / 7dtd 不在本仓库，需分别提交与发布）
3. 每个 codec 都要有测试证明解码与现有手写解码等价，否则是静默行为变更

这不是「删掉调用方不会重新长出依赖」那类干净删除，而是**跨 4 个仓库的契约迁移**。
按票 05（轮询）/09 的既有做法，这类改动应当独立成票、逐仓库推进。
因此本票只完成第 1 步并如实标注 `done-1of2`，不把第 2 步混进来充数。

### 测试

- `core` 全量 **897 例 0 失败**
- `TaskServiceIntegrationTest` 21 例全绿
- `plugin-l4d2-core` 592 例中 **2 例失败**，均与本票无关：
  - `SourceModCfgServiceCandidatesTest` —— 既有失败，已在干净 HEAD 复现（票 07 记录过）
  - `PluginStoreServiceTest.cancel_shouldCancelRunningTask` —— **时序不稳**（依赖 5s 窗口）。
    单独连跑 3 次全绿；仅全量并发下偶发。未做任何修改。

### WSL 容器实测（2026-11-09，已通过）

四项验收全绿。任务中心随应用启动正常初始化（4 个插件的 TaskHandler 注册成功），
`TaskHandler` 从 15 个方法收敛到 9 个后，插件注册与任务提交链路无异常。
