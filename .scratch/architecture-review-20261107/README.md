# 架构评审 2026-11-07 — 待办票（候选 1-10）

来源：`/improve-codebase-architecture` 于 2026-11-07 对 `game_platform_manger` 的架构评审
（分支 `main`，快照 `54459a0a`）。

报告：`<TEMP>/architecture-review-20261107-1735.html`（自包含 HTML，未入库）。

扫描范围：按近 133 次提交（since 2026-10-21）的热点定位——websocket 控制台/PTY、
`DockerExecConnector`、`InstanceFileService`、前端终端组件、E2E；外加适配器层、
插件 SDK 契约层与前端视图层的直接通读。

## 与 2026-10-21 那轮的关系

上轮 5 张票全部标为 `done`，本次复核**其中 3 张并未落地**：

| 上轮票 | 本次实测 |
|---|---|
| 01 collapse-compose-adapters | 两个适配器仍各有 28 个同名方法；自关闭以来 `git diff --stat` 该包只改了 1 行；行数反而从 1377→1589、1331→1513 |
| 02 deploy-type-vocabulary-owner | 前端 `'linuxgsm-docker'` 字面量仍 22 处；无任何 deployType module |
| 04 typed-deploy-config-seam | 16 个接口方法仍接 `Map<String,Object>` |
| 03 task-status-vocabulary | 120 处字面量，未变（本轮未重提，见下） |
| 05 instance-file-route-adapters | 22 处 `isNative`/`isDocker` 分支，未变（本轮沿用为候选 6） |

**结论不是新开一批票，而是重开 01 / 02 / 04，并把「验收需附代码证据」写进验收标准。**
本文档把重开的票就地记为候选 1 / 4 / 3，编号沿用旧票以便追溯。

## 票一览

| 票 | 一句话 | 强度 | 状态 |
|----|--------|------|------|
|[01](issues/01-collapse-compose-adapters.md) | 两个 Compose 适配器 28 方法重复，副本已漂移成行为差异（**重开**） | **Strong** | done（净减 849 行；WSL 实测通过） |
|[02](issues/02-pty-session-module.md) | 六个 handler + 三个前端各写一套 PTY 会话与帧协议 | **Strong** | done（PtySession + 帧契约，ADR-0034，修掉容器终端按键全丢；WSL 实测通过） |
|[03](issues/03-typed-deploy-config-seam.md) | 部署配置接口仍是无类型 Map，两条装配路径内容不同（**重开**） | Worth exploring | done-1of2（两条装配路径收敛到 DeployConfigAssembler，修掉 10 处静默缺字段；类型化 record 待逐适配器迁移；WSL 实测通过） |
|[04](issues/04-deploy-type-vocabulary-owner.md) | 部署方式能力表在四处重述，已漂成三种显示名（**重开**） | **Strong** | done（utils/deployType.js + DeployType.isDockerLike/isAdoptable；字面量收 1 处；WSL 实测通过） |
|[05](issues/05-polling-migration-finish.md) | ADR-0030 授权的轮询迁移只做了 3 处，9 处仍手写 | **Strong** | done（7 个手写轮询 → 0，全部走 usePolling/enabled；WSL 实测通过） |
|[06](issues/06-instance-file-route-adapters.md) | 实例文件模块把两种传输揉在一个方法体里（**沿用上轮 05**） | Speculative | done（传输接缝，22 分支→2，783→427 行，ADR-0036；WSL 实测通过） |
|[07](issues/07-container-identity-module.md) | 「这个实例的容器是谁」被推导四遍，含一处状态映射互相矛盾 | **Strong** | done（ContainerIdentity + ContainerStatusMapping，ADR-0033；WSL 实测通过） |
|[08](issues/08-instance-runtime-to-plugins.md) | 插件拿到的是裸 Map，容器/数据根身份规则跨层再推导五遍 | **Strong** | done-1of2（删掉 DNF 硬编码密码兜底；InstanceRuntime 契约迁移需跨 4 仓库+破坏插件兼容，待独立评估；WSL 实测通过） |
|[09](issues/09-task-handler-interface-diet.md) | 任务接口 15 个方法里 6 个钩子全仓库 0 次覆写 | **Strong** | done-1of2（15→9 方法，钩子调用点已删；TypedTaskHandler 收编需跨 4 仓库，另立票；WSL 实测通过） |
|[10](issues/10-plugin-scope-and-registration.md) | 插件注册由每个插件手写、per-plugin 作用域靠 12 处注册 + 10 步手动卸载 | Worth exploring | done-1of3（任务 Handler 改为宿主自动发现，零样板，顺带修好 DST mod-download 从未注册；生命周期账本等另立票；WSL 实测通过） |

## 三条贯穿的根因

1. **票 01 / 02 / 05 / 07 是同一类**：seam 早就划对了，实现没有跟随 seam 分叉。
   抽象已经存在且不差，要做的是删掉在旁边长出来的副本。
2. **票 03 / 04 / 08 / 09 是同一类**：契约住在约定里（字符串键、重复表格、
   宽接口里的假可选钩子），而不是住在一个拥有它的 module 里。
3. **票 06 / 10 是同一类**：一个 module 同时承担两件本可分开的事，
   或反过来——本该由宿主做的事被下放给每个插件重写。

## 不是「重构」，是可删除的债

票 09 的删除测试是决定性的：6 个钩子在全部插件源码里 0 次覆写，删掉调用方不会
重新长出依赖，且它们是 `default` 方法，对插件二进制兼容。
票 02 顺带删两个**全仓库零引用**的死文件（`DockerAttachWebSocketHandler` 305 行、
`DockerTerminal.vue` 406 行）。

## 范围说明（避免过度概括）

调查中「四个插件」实际是 **3 个 Java 插件 + 1 个仅声明插件**（7dtd 仅 120 行
`SdtdSpecs.java`）。凡「所有插件都如此」的结论均以 3 个插件为准。

## 建议顺序

1. **票 01** — 唯一「同一规则写两遍且副本已漂移成行为差异」的候选，`mountHostCerts`
   与日志取回承重，改动机械，有现有测试护栏。
2. **票 07** — 与 01 共享同一批助手与同一批适配器，一起做能少改一轮；
   且它修掉一处真实矛盾（`dead` 状态映射两处不一致）。
3. **票 02** — 若后续提交仍集中在控制台，这张应先做：自己删 711 行死代码，
   把控制台唯一测试的 10 个 mock 降到 1 个。
4. **票 05 / 09** — 低风险机械项，可并行。
5. **票 03 / 08** — 契约改动，需先确认适配器签名与插件 key 语义能改。
6. **票 06 / 10** — 等下一次动对应模块时顺势做。

## 验证结果（2026-11-08 WSL 实测）

票 01 / 07 的代码已落地并通过 WSL 容器实测（`scripts/deploy-image.sh --host wsl`，访问 `http://localhost:8081/`）：

| 验收项 | 结果 |
|---|---|
| backend 容器 healthy | ✓ `Up (healthy)` |
| 前端可达 | ✓ `http=200` |
| 登录 API | ✓ `{"code":200,...}` 返回 token |
| 插件加载 | ✓ 4 个插件全部 `STARTED`（含重启构建的 plugin-l4d2） |
| 启动日志无 ERROR/Exception | ✓ 两个 compose 适配器均注册，四插件启动完成 |

运行时功能抽查（覆盖两个票的改动路径）：

| 路径 | 实例 | 结果 |
|---|---|---|
| `adapter.getStatus` → `ContainerStatusMapping` | docker-compose (10) | `running / 运行中` |
| 同上（容器不存在） | docker-compose (9) | `not_installed / 未安装` |
| 同上 | linuxgsm-docker (8) | `error / 异常`（该实例容器已被清理，映射正确） |
| 文件路由 → `ContainerIdResolver` → `ContainerIdentity` | 10 | 成功列出容器内文件 |
| `RestartService` → `ContainerIdentity` | 9 | 配置接口正常返回 |

> 注：实例 8/9 返回 error/not_installed 是**正确的**——它们的容器已不存在于主机上（`docker ps -a` 无匹配），
> 恰好证明「观测失败 ≠ 运行中」这条新裁决在真实数据上生效。

### 部署环境（2026-11-08 二次实测：经 Steam302 代理）

首轮实测时 Docker Hub 直连被拒，用了 daocloud 镜像站绕行。**这是误判**——
本机本就有 Steam302（ADR-0019）提供 Docker Hub 加速，启动它即可：

```sh
docker run -d --name steam302 --restart unless-stopped --network host \
  -v /opt/steam302:/data \
  registry.cn-shenzhen.aliyuncs.com/haki_hub/gfw-302:15.0.4
```

启动后 `/etc/hosts` 把 `registry-1.docker.io` / `auth.docker.io` 指向 `127.0.0.1`，
Caddy 反代 443/80，dockerd 经 `/etc/docker/certs.d/{三个域}/ca.crt` 信任自签 CA
（该配置早在 Sep 6 就由平台安装任务写好，无需重跑）。

验证：`docker pull hello-world` 与四个基础镜像（maven / temurin / node / nginx）全部直连成功。
**前端镜像因此走标准 `Dockerfile.frontend` 正常构建成功**，无需镜像站或 `pull_policy` 绕法。

### 唯一剩下的真实阻碍：私有依赖不在 Maven Central

`Dockerfile.backend` 的 `mvn package` 阶段解析不到 `com.haki.clouddrive:clp-*`：

```
Could not find artifact com.haki.clouddrive:clp-sdk:jar:0.1.0 in central
（另有 clp-provider-aliyun / cloud189 / xunlei / openlist 共 5 个）
```

这**不是网络问题**（同一次构建里 Maven Central 可达、前端 npm 也通），
而是 `clp-sdk` 是同级目录 `../cloud_list_platform` 的本地产物，从未发布到公共仓库。
`backend/AGENTS.md` 已记录前置步骤：先在该仓库 `mvn -pl clp-sdk -am install -DskipTests`。

绕法：改用仓库自带的 `docker/Dockerfile.backend.prebuilt`——本地 `mvn package` 出
`core/target/*-exec.jar`，再在临时构建上下文里打镜像（只 `COPY`，不跑 Maven）。
这是项目已有的正规路径，不是临时 hack。

## 验证方式

本轮的验证闸门统一为 **WSL 容器实测**（用户指定）：`scripts/deploy-image.sh`
默认目标即本机 WSL，构建镜像后跑四项验收（容器 healthy / 前端可达 / 登录 API /
插件加载）。**验证前先删掉旧的 `game-platform-*` 镜像**，避免名称冲突与陈旧层污染。


---

## 本轮收尾（2026-11-09）

10 张票全部处理完毕：

| 状态 | 票 |
|---|---|
| **done**（完整落地） | 01、02、04、05、06、07 |
| **done-1ofN**（部分落地，剩余部分已说明为何不能顺手做） | 03、08、09、10 |

### 每条「未做完」的具体理由

| 票 | 未做的部分 | 为什么 |
|---|---|---|
| 03 | 类型化 `DeployConfig` record | 需改 5 适配器 × 18 接口方法 + 24 调用点，每条兜底链重审都是一次静默行为变更；而票认定的「真问题」（两路装配内容不同）已修 |
| 08 | `InstanceRuntime` 契约 | 需跨 4 仓库 + 改已发布插件扩展点的 `Map` 形参（破坏二进制兼容）；票列 5 处里 2 处已随票 07 消失 |
| 09 | `TypedTaskHandler` 收编 | 59 处 `payload.get*` 收编需为每种任务类型写 codec + 等价性测试，且改 3 个外部仓库 |
| 10 | 生命周期账本 / 静态 context / 进度映射 | 插件框架核心生命周期改造，出错表现（卸载残留、热重载丢 Handler）只能在反复热部署中验证 |

### 顺带修掉的真实缺陷（不在任何票的验收项里）

1. **容器详情页终端按键全丢**（票 02）——后端只认 `command`，前端发 `input`
2. **Docker 日志时间戳被吃掉**（票 02）——后端剥进 `timestamp` 字段，前端只读 `data`
3. **DNF 硬编码生产密码 `88888888` 作兜底**（票 08）——配置缺键时静默连错库
4. **DST `mod-download` 任务从未注册**（票 10）——Handler 存在但 extension 漏列，
   这项能力此前完全不可用
5. **两条部署配置装配路径内容不同**（票 03）——10 个操作静默缺 `projectName` 等字段
6. **SSH 终端 resize 是空实现**（票 02）——注释称 MINA 不支持，实际同包早已做成

### 新增 ADR

- **0033** 容器身份与容器状态映射的单一所有者
- **0034** 终端会话（PTY）与 WebSocket 帧协议的单一实现
- **0035** 部署配置的唯一装配点
- **0036** 实例文件传输接缝

### 新增票据（本轮实测中发现，未处理）

- `.scratch/deploy-image-build-prereqs/` — `deploy-image.sh` 的两个环境前置缺失
  （私有 `clp-*` 依赖、Steam302 代理未写入文档）
- `.scratch/host-identity-drift/` — 主机记录以 IP 为身份，WSL/动态 IP 每次重启即失联
