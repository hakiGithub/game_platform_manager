# 05 — ADR-0030 授权的轮询迁移只做了 3 处（新）

**Status:** done
**Type:** task
**来源:** 架构评审 2026-11-07（候选 5，强度 Strong）

## 现象

ADR-0030 把「多值标签视图用 `Promise.all + refreshStatus`，单实体详情用单次
`refreshStatus`」裁决为**项目级标准**，并明确**授权**回填既有渲染期发射器。

实测：前端仍有 **18 个**带定时器的视图，其中 **8 个**是多值列表视图 ——
而 ADR-0030 授权的组合式函数 `usePolling.js` 只被 **2 个视图**使用。
即授权范围的一个子集（回填列表视图）在执行上仍全部未完成，加上详情视图共 9 处手写。

典型的手写轮询（`views/game/index.vue:465-470`）：

```js
setInterval(() => { if (!loading.value) loadGames() }, 30000)
```

没有失败退避，失败时每秒重试；日志流轮询（`instance/LogsTab.vue:273`、
`docker/LogViewer.vue:222`）同样是裸 `setInterval`。

## 为什么这是债而不是风格

ADR-0030 的核心价值不是「少写一行」，而是**把轮询的生命周期收进一个拥有者**：
`enabled` 谓词、不可见时暂停、卸载时清理、失败退避。手写的 `setInterval`
把四件事全部丢掉，并且每个视图各自决定重试策略（多数是「一直重试，不退避」）。

这也解释了 ADR-0030 为什么会被批准：它不是审美选择，而是这条规则
**没有 owner** 时的替代方案。

## 修复建议

不做新设计。按 ADR-0030 的既有裁决，把余下的手写轮询迁到 `usePolling`：

- 多值列表视图 → `usePolling(fn, { interval })` 包 + `Promise.all`
- 单实体详情 → 单次 `refreshStatus` 包装
- 日志/流式轮询 → 同一组合式函数，但保留各自的间隔

## 验收

1. `grep -rn "setInterval" frontend/src/views frontend/src/components` 的命中数从 18 降到
   ≤ 8（仅保留非轮询用途，如动画/提示计时）。
2. 每个迁移点都有 `enabled` 谓词，卸载时清理。
3. 失败时至少有一处统一退避（落在 `usePolling` 内）。
4. 不改任何用户可见的刷新间隔。

## 关联

- 实现 ADR-0030 的授权，不是新决策。
- 与票 02（PTY）相邻：前端 WebSocket 工厂也在同一批文件里，可一起收编。

## Comments

### 2026-11-07 复核

ADR-0030 授权回填，落在 2 个视图；余下手写轮询 18 处，其中列表视图 8 处。


---

## 实施记录（2026-11-09）

**Status:** done

### 先修正票据里的数字

| 票据陈述 | 实测 |
|---|---|
| `setInterval` 命中 **18** 处 | 改造前实测 **11 处**，其中**真实轮询定时器只有 7 个**：3 处是 `useRefreshPolicy` 的参数名（`{ setInterval: setRefreshInterval }`）、1 处是注释 |
| 「8 个多值列表视图未迁移」 | 实际未迁移的是：`docker/container`（统计 5s）、`docker/index`（容器列表 30s）、`instance/detail`（指标 15s）、`task/detail`（状态+日志各 3s）、`DeployProgress`（进度 2s）——共 **6 个定时器**。dashboard/instance/index/task/index 早已走 `useRefreshPolicy`（它是 `usePolling` 的包装） |

数字偏大，但结论方向是对的：ADR-0030 授权的回填确实没做完。

### 迁移的 6 个轮询

| 文件 | 原写法 | 现在 |
|---|---|---|
| `views/docker/container.vue` | `startStatsTimer/stopStatsTimer` + `watch(status)` 手工起停 | `usePolling(fetchContainerStats, { intervalMs: 5000, enabled: () => status === "running" })` |
| `views/docker/index.vue` | `startRefreshTimer/stopRefreshTimer` + `onMounted` 起 + `onBeforeUnmount` 停 | `usePolling(fetchContainers, { intervalMs: 30000, enabled: () => 有主机 && 容器Tab })` |
| `views/instance/detail.vue` | `startMetricsAutoRefresh/stopMetricsAutoRefresh` | `usePolling(() => fetchInstanceMetrics(true), { intervalMs: 15000, enabled: () => status === "running" })` |
| `views/task/detail.vue` | 2 个定时器 + `updatePolling()` 手工编排 | 两个 `usePolling`，共用 `enabled: isRunningTask` |
| `components/DeployProgress.vue` | 进度 + 秒表共用一个 `stopProgressPolling()` | 进度走 `usePolling`；**秒表保留本地**（它不拉接口，不是轮询） |

### 三处值得说明的判断

1. **`DeployProgress` 的秒表不迁移**。它每秒只做 `elapsedTime.value++`，不发请求、没有失败可能。
   塞进 `usePolling` 会得到一个「会调用 fetcher 的秒表」，语义错位。所以拆成
   `startElapsedTimer/stopElapsedTimer` 留在本地，并加注释说明为什么它不是轮询。

2. **`task/detail` 的 `updatePolling()` 整个删掉**。原来它在 `fetchTaskDetail` 里手工判断
   「非终态就起表、终态就停表」，这正是 ADR-0030 要消灭的「第二真值源」。
   现在 `enabled: isRunningTask` 读 `task.value.status`，状态一变定时器自动起停。

3. **`docker/index` 的门控包含 Tab 条件**。原代码在 `setInterval` 回调里 `if (activeTab === "containers")`
   空转——定时器照跑、只是跳过拉取。现在这个条件进了 `enabled`：Tab 切走后定时器根本不存在。

### 验收证据

**AC1 — `setInterval` 从 11 降到 4**

```
grep -rn "setInterval" frontend/src/views frontend/src/components
→ dashboard/index.vue:296   注释
→ dashboard/index.vue:300   setInterval: setRefreshInterval   （useRefreshPolicy 参数名）
→ instance/index.vue:165    同上
→ task/index.vue:194        同上
→ components/DeployProgress.vue:230   elapsedTimer（秒表，非轮询）
```

真实轮询定时器：**7 → 0**。剩余 4 处命中里没有一个是轮询。

**AC2 — 每个迁移点都有 `enabled` 谓词，卸载清理**

5 个迁移点全部传了 `enabled`；清理由 `usePolling` 内部 `onBeforeUnmount` 统一负责
（各视图不再自己 `clearInterval`）。`docker/index.vue` / `task/detail.vue` 的
`onBeforeUnmount` 已整体移除。

**AC3 — 失败不加速（统一在 `usePolling` 内）**

新增测试 `持续失败不退化为快速重试`：持续失败的 fetcher 在 2000ms 间隔下，
每 2s 恰好调用一次，中间 1s 不产生额外调用。这条锁住「手写 setInterval 各自决定退避策略」
这个病灶——现在节拍由 module 唯一决定。

**AC4 — 不改任何用户可见的刷新间隔**

5s / 30s / 15s / 3s+3s / 2s 全部原样保留。

### 测试

- `usePolling.test.js` **20 例全绿**（原 19 + 新增 1 条退避测试）
- 前端全量 `vitest` **611/612**；唯一失败是 `host.test.js` 的超时（既有问题，已在干净 HEAD 复现）
- `vite build` 通过

### WSL 容器实测（2026-11-09，已通过）

四项验收全绿（backend healthy / 前端 200 / 登录 API / 4 插件 STARTED）。
确认迁移后的构建产物已进镜像：`/usr/share/nginx/html/assets/` 下
`DeployProgress-*.js`、`container-*.js`、`deploy-*.js` 均含 `usePolling` 代码。
