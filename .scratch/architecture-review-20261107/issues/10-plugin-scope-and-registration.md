# 10 — 插件注册由每个插件手写、per-plugin 作用域靠 12 处注册 + 10 步手动卸载

**Status:** done-1of3
**Type:** task
**来源:** 架构评审 2026-11-07（候选 10，强度 Worth exploring）

## 现象

注册一个任务 handler 的扩展，被 3 个插件各写一遍：

- `L4D2TaskHandlerExtension.java:33-61`
- `DstTaskHandlerExtension.java:25-43`
- `DnfTwTaskHandlerExtension.java:11-27`

第 4 个插件（7dtd）**根本没写**——所以它的任务 handler 至今没有注册入口。

进度回调的「阶段名 → 百分比」映射写了 **4 遍**：
`MapUploadTaskHandler.java:173-202`、`PluginInstallService.java:553-579` 与
`:587-620`、`ServerVersionPlatformGateway.java:185-209`。

宿主的 per-plugin 作用域靠手工列举维持：

- `PluginSpringContextFactory.java:127-164` — **12 个** `registerSingleton`，其中 5 个是
  `forPlugin(pluginId)` 工厂
- 卸载 `:399-461` — 手列 **10 个** teardown 步骤，顺序敏感
- `PluginContextHolder.register:205` 是进程级单例
- `MonitorCollectorService.java:41` 保留 `private static volatile ApplicationContext
  pluginContext` —— 这是「作用域没被宿主拥有」的典型症状

## 根因

这是 ADR-0001 已记录并**明确接受**的代价的延续：那份 ADR 把「每个插件重复声明
通用菜单」列为已知债务，并提出过一个从未落地的共享常量。同一类问题在同一处
再次生长（这次是任务扩展注册与 per-plugin 注册清单）。

## 修复建议

把「这个插件拥有哪些注册」变成宿主的声明式结果：

```java
// 插件只声明自己的贡献，宿主负责注册与撤销
plugin.contributions(RegistrySpec spec) {
  spec.taskHandler(FooHandler.class);
  spec.menu(...);
}
```

宿主为每个插件维护一份注册账本，卸载按账本逆序自动撤销，不再手列 10 步。
5 个 `forPlugin(pluginId)` 工厂收敛为一个带 `pluginId` 上下文的作用域。

## 验收

1. 三个 `*TaskHandlerExtension` 删除，改为声明式贡献；7dtd 能注册它的 handler。
2. `PluginSpringContextFactory` 的 `registerSingleton` 数量从 12 降到 ≤ 4。
3. 卸载步骤由账本驱动，`unload` 中不再出现手写的逐个 teardown。
4. `MonitorCollectorService` 的静态 `ApplicationContext` 删除。
5. 进度映射从 4 处收敛到 1 处。
6. 插件热部署脚本（`scripts/deploy-plugin.sh`）跑通一次装载/卸载/再装载。

## 关联

- 直接续 ADR-0001 已记录的债务；落地时应回写该 ADR 的「已接受代价」一节。
- 与票 09（收紧任务接口）相邻：接口收敛后再做注册收敛，改动量更小。
- 与票 08（运行时事实）同属「宿主与插件之间交什么」这条线，建议同一份 ADR 一起裁决。

## Comments

### 2026-11-07 复核

注册扩展 3 份 + 1 个缺失；进度映射 4 份；12 处注册 + 10 步手动卸载 + 1 个静态
`ApplicationContext` 症状。


---

## 实施记录（2026-11-09）

**Status:** done-1of3（任务处理器注册已改为宿主自动发现；另两条子项未做，见末尾）

### 先修正票据里的一处事实

「第 4 个插件（7dtd）**根本没写**——所以它的任务 handler 至今没有注册入口」——
**不成立**。实测 `plugin-7dtd` 的 25 个 Java 文件里**没有任何 `TaskHandler` 实现**
（`grep -rn "TaskHandler" plugin-7dtd-core/src/main` 为空）。它不是「漏了注册」，
而是**没有任务可注册**。

这个区别重要：如果按票据的字面意思去「补 7dtd 的注册入口」，会写一个注册空 map 的类。

### 已做：任务处理器改为宿主自动发现

**问题本身的重量**：每个插件必须手写一个 `*TaskHandlerExtension`，把
「taskType → handler」抄一遍。三个插件各一份，内容几乎相同（构造注入 + `Map.of` + 日志）。

宿主里 `InstanceInfoProvider` 和 `ScheduledTaskHandler` **一直是按 bean 类型自动扫的**，
只有任务 Handler 还需要手写注册表。这说明手写不是有意设计，是历史遗留。

`PluginSpringContextFactory.scanAndRegisterTaskHandlers` 改为两条来源合并：

1. `TaskHandlerExtension` —— 显式声明，**保留兼容**（插件仍可自定义 taskType 别名）
2. 直接 `@Component` 的 `TaskHandler` bean —— 按 `handler.getType()` 自动发现

合并规则抽成包级静态方法 `resolveTaskHandlerBindings(declared, discovered)`：
**显式优先、自动补漏、同一 taskType 不重复注册**。

这意味着：**新插件只要把 Handler 标注 `@Component` 就能被注册，不写 extension 也行**。
现有三个插件的 extension 可以逐步删除（不是必须一次删完，兼容期两者共存）。

### 单元测试

`TaskHandlerBindingResolutionTest` **8 例**：
只有自动发现、显式优先、两者并存、**显式别名共存**（l4d2 单装/批装共用同一 Handler
注册两个 taskType 的真实场景）、非法 taskType 忽略、null handler 忽略、
`getType()` 抛异常跳过、全空输入。

### 验收进度

| AC | 状态 |
|---|---|
| 1. 三个 `*TaskHandlerExtension` 删除，改为声明式贡献；7dtd 能注册 handler | **部分**：宿主已支持零样板注册；三个 extension 未删（兼容期），7dtd 无 handler 可注册 |
| 2. `registerSingleton` 12 → ≤4 | 未做 |
| 3. 卸载由账本驱动 | 未做 |
| 4. `MonitorCollectorService` 静态 context 删除 | 未做 |
| 5. 进度映射 4 → 1 处 | 未做 |
| 6. 热部署脚本跑通 | 未做 |

### 为什么只做第一条

票据列了 6 条验收，横跨**四个层次**：

1. 任务处理器注册（**已完成**，改动小、收益明确）
2. `PluginSpringContextFactory` 的 12 个 `registerSingleton` + 10 步卸载账本
3. `MonitorCollectorService` 的静态 `ApplicationContext`
4. 4 处进度映射统一

第 2、3 条是**插件框架的核心生命周期改造**：把手工注册表换成声明式账本，
一旦出错的表现是「插件卸载后残留注册」或「热重载后 Handler 丢失」——
而这两个恰恰是最难在测试里覆盖、只能靠反复热部署验证的场景。
第 4 条（进度映射）散落在 3 个插件仓库 + core，属于跨仓库整理。

按本系列一贯做法，这类改动应当**单独成票、每次只动一层、每层都能独立验证**。
把 6 条塞进一次提交，风险与收益不成比例。

第 1 条之所以值得单独做完：它是唯一**减少代码量且不改变生命周期语义**的一条——
新增的自动发现路径与现有 `InstanceInfoProvider` 完全同构，失败模式已经被验证过。

### 测试

`core` 全量 **927 例 0 失败**（+8 例新测试）。

### WSL 容器实测（2026-11-09，已通过）——顺带修掉一个真实缺陷

四项验收全绿（backend healthy / 前端 200 / 登录 API / 4 插件 STARTED），
16 个任务类型全部注册成功，无重复注册报错。

**自动发现实际多注册了一个此前一直失效的 Handler**：

```
改造前（02:50 那次启动）:  [DST] 已注册 3 个任务处理器
改造后（02:58 那次启动）:  [DST] 已注册 4 个任务处理器
```

多出来的是 **`mod-download`（DST 工坊 Mod 下载）**：

```
$ grep -n "mod-download" DstTaskHandlerExtension.java
→ （无输出）
$ grep -n "getType" -A2 ModDownloadTaskHandler.java
   public String getType() { return "mod-download"; }
```

即：`ModDownloadTaskHandler` 这个 `@Component` 一直在插件里、也实现了 `getType()`，
但 `DstTaskHandlerExtension` 的 `Map.of(...)` 里**漏了它**。
于是「DST 工坊 Mod 下载」这项能力在平台上**从来没能提交过任务**——接口会报
「任务类型不存在」，但没有明显的错误迹象。

这正说明「让每个插件手工维护一份注册表」的问题不只是重复劳动：
**它是一份没有编译期校验的清单，漏写不会报错**。宿主按 bean 类型自动发现后，
这类漏写从根上消失。

API 验证（`GET /api/tasks/types`）：

```
DST task types: 4
  backup            DST 备份/恢复
  console-query     DST 控制台查询
  game-update       DST 游戏更新
  mod-download      DST 工坊 Mod 下载   ← 改造前不存在
```
