# 01 — 两个 Compose 适配器 28 方法重复，副本已漂移成行为差异（重开）

**Status:** done
**Type:** task
**来源:** 架构评审 2026-11-07（候选 1，强度 Strong）
**前身:** `.scratch/architecture-review-20261021/issues/01-collapse-compose-adapters.md`（标为 done，实际未落地）

## 现象

`DockerComposeAdapter`（1589 行）与 `LinuxGsmDockerAdapter`（1513 行）各有 **28 个同名方法**，
逐方法比对存在大段逐字相同：

```
getDeployType, getComposeCommand, validateEnvironment, preDeploy, deploy, start, stop,
restart, healthCheck, update, uninstall, uninstallWithResult, summarizeSshError, getLogs,
stripAnsiCodes, getStatus, executeCommand, backup, restore, cleanup, getProjectName,
getWorkDir, resolveWorkDir, uploadComposeFile, ensureVolumesDeclaration,
injectHostCertsMount, generateEnvFileContent, uploadEnvFile
```

`injectHostCertsMount` 两份实现**连中文注释都逐字相同**，只有注释摆放位置有别。
`adapter/` 目录下没有任何共享的 compose module。

上轮关闭后这两个文件**反而变大**（1377→1589、1331→1513），
`git diff --stat 642a8436 HEAD -- backend/core/src/main/java/com/gameplatform/adapter/`
显示自 2026-10-21 关闭以来该包只改了 1 行（`9323cc24`，plugin-files 版本修复）。

## 漂移已经是行为差异，不只是风格

| 行为 | docker-compose | linuxgsm-docker |
|---|---|---|
| workdir 兜底 | `/opt/gameplatform/instances/{id}` | 两步兜底，第二个取值不同 |
| `getLogs` shortname 兜底 | **无** | 有 |
| 端口映射注入 | **无** | 有（`injectPortMappings`） |
| 必需 CA 证书注入 | **无** | 有 |
| 命令错误截断长度 | 500 字符 | 300 字符 |

后果：修「日志取回」这类改动，今天只会到达一种部署类型，且没有测试会红。

## 根因

seam 划在了**部署方式**上（`DeployAdapter` 按 deploy type 切分），而实现的真实差异轴是
**compose 风味**（模板提供 vs 生成、host 网络 vs bridge、游戏进程生命周期）。
于是「这是一个 compose 部署」这个事实，今天不能告诉你去哪里改——它只告诉你
有两个地方要找。

## 修复建议

抽一个深 module 拥有 compose 编排，两个适配器退化为只提供风味的薄适配器。

```
ComposeDeployment（module）
  interface: prepare / deploy / start / stop / restart / status / logs / cleanup
             / backup / restore / uninstall
  impl:      项目名与 workdir 解析、compose 文件合成、env 文件、volumes 声明、
             host certs 挂载、端口映射注入、ANSI 剥离、生命周期命令
  flavour:   模板来源、env 生成、进程生命周期命令、额外挂载注入器
```

`deploy/start/stop/...` 变成 1-3 行委托。

## 验收

1. `injectHostCertsMount` / `ensureVolumesDeclaration` / `generateEnvFileContent` /
   `resolveWorkDir` 在 adapter 包内**各只有一处实现**（`grep` 可证）。
2. 上述五行漂移表的行为差异**全部消除**，或明确按下表选择保留并在 module 内参数化：
   - shortname 兜底：两种风味都应具备（今天 docker-compose 缺）
   - 端口映射 / CA 证书注入：明确是否为两种风味共有
3. 两个适配器合计净减 **≥ 400 行**（预期 450-550 行）。
4. `DockerComposeAdapterTest` 全绿；为 `LinuxGsmDockerAdapter` 补对应用例集。
5. 一条回归测试证明两个风味走同一份 certs/env 逻辑（同一 config，两条部署路径）。
6. **验收需附代码证据**（grep 计数 + `git diff --stat`），不接受仅文档变更。

## 关联

- 与票 07（容器身份）共享同一批助手与适配器，建议一起做。
- 与票 03（类型化配置）天然衔接：类型化后的 `DeployConfig` 正是这个 module 的入参。
- 与 ADR-0008 无冲突：插件只提供配置（Map 留在插件 seam），执行仍走适配器体系。
- ADR-0010（资源覆盖）、ADR-0020（重启语义）必须落在 module 接口上，而不是风味上。

## Comments

### 2026-11-07 复核（重开）

代码核查确认：28 个同名方法，`injectHostCertsMount` 逐字相同，漂移已产生 5 处行为差异。
上轮标 done 但未落地，文件行数反增。重开。

---

## 实施记录（2026-11-08）

**Status:** done（代码已落地，待 WSL 容器实测闸门复核）

### 做了什么

`ComposeDeployFoundation` 从「只管文件规范化」扩成真正的 compose 编排 module，
两个适配器退化为薄风味：

| 上提到 module 的能力 | 原来住哪 |
|---|---|
| `startProject` / `stopProject` | 两个适配器各一份 `compose start/stop` |
| `projectLogs` + `logServiceName`（`serviceName` → `shortname`） | 两份，且只有 LinuxGSM 有 shortname 兜底 |
| `uninstallProject`（down / down -v / 删目录 三段判定） | 两份，仅文案不同 |
| `cleanupProject`（down --remove-orphans + 删目录 + prune） | 两份，仅文案不同 |
| `injectPortMappings` | 只有 LinuxGSM 有 |
| `injectHostCaCertMount` + `injectServiceVolumeMounts`（唯一挂载正则） | 只有 LinuxGSM 有，且自带第二份正则 |
| `summarizeCommandError`（统一 300 字截断） | 两份：`AbstractDeployAdapter` 500 字 vs foundation 300 字 |

风味现在只声明三件事：`flavourLabel()`、`injectsPortMappings()`、`requiresHostCaCert()`。
规范化管线固定为：`volumes 声明 → 端口映射 → 风味注入 → 风味 CA 证书 → mountHostCerts → 落盘`。

### 验收证据

**AC1 — 五个助手各只有一处实现**（`grep -rn "protected String X(\|private String X(" backend/core/src/main/java/com/gameplatform/adapter/`）：

```
injectHostCertsMount       1   ComposeDeployFoundation.java:518
ensureVolumesDeclaration   1   ComposeDeployFoundation.java:458
generateEnvFileContent     1   ComposeDeployFoundation.java:690
resolveWorkDir             1   ComposeDeployFoundation.java:365
injectPortMappings         1   ComposeDeployFoundation.java:611
summarizeCommandError      1   AbstractDeployAdapter.java:414
```

**AC2 — 五行漂移全部消除**

| 原漂移 | 现在 |
|---|---|
| workdir 兜底两种取值 | 两份实现合并，`getWorkDir` 只有一处（foundation） |
| `getLogs` shortname 兜底只有 LinuxGSM 有 | `logServiceName()` 在 foundation，两种风味共用（有测试锁定） |
| 端口映射注入只有 LinuxGSM 有 | `injectsPortMappings()` 风味声明，实现在 foundation |
| 必需 CA 证书只有 LinuxGSM 有 | `requiresHostCaCert()` 风味声明，实现在 foundation |
| 错误截断 500 vs 300 字 | `summarizeCommandError` 统一 300 字 |

**AC3 — 净减行数**

```
DockerComposeAdapter   1589 → 1053  (-536)
LinuxGsmDockerAdapter  1513 →  853  (-660)
ComposeDeployFoundation 438 →  785  (+347)
─────────────────────────────────────────
净减                                   -849 行（要求 ≥400）
```

**AC4 — 测试**

- `DockerComposeAdapterTest` 13 → 16 例，全绿
- `LinuxGsmDockerAdapterTest` 2 → 5 例，全绿（补对应用例集）
- 全量 `mvn -pl core test`：**875 tests, 0 failures, 0 errors**

**AC5 — 一条回归测试证明两风味走同一份 certs 逻辑**

`DockerComposeAdapterTest.mountHostCerts_producesIdenticalMountsOnBothFlavours`：
同一 config、同一 compose 内容，分别经 `DockerComposeAdapter` 与 `LinuxGsmDockerAdapter`
注入，断言两者输出**逐字相等**。另配 `mountHostCerts_isIdempotent`（重复注入不产生重复挂载）
与 `logServiceName_shortnameFallbackIsSharedByBothFlavours`。

### 顺带修掉的两处既有缺陷

1. `DockerComposeAdapterTest.generateEnvFileContent` 的反射助手只查子类，而方法住在
   foundation 上——该用例在本次改动前就是红的（`NoSuchMethodException`）。
   改为沿继承链查找。
2. `DeployResourceLimitTest.injectField` 用 `getSuperclass()` 取一层，foundation 插入后
   取不到 `remoteHost`，9 个用例全红。改为沿继承链向上查找。

### 仍待人工

- WSL 容器实测闸门（`scripts/deploy-image.sh`：容器 healthy / 前端可达 / 登录 API / 插件加载），
  验证前先删除旧 `game-platform-*` 镜像。
- 票 03（类型化配置）落地后，`DeployConfig` 应成为本 module 的入参，替换 `Map<String,Object>`。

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
