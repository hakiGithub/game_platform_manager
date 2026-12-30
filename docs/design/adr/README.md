# Architecture Decision Records (ADR)

> 本目录记录 Game Platform Manager 项目中具有长期影响的技术决策。
>
> 每条 ADR 记录：背景（Context）、决策（Decision）、后果（Consequences）、备选方案（Alternatives）。
> ADR 一旦写入即冻结为历史记录；如需推翻，新建 ADR 引用前序编号并标注 Supersedes。

## ADR 索引

| 编号 | 标题 | 状态 | 日期 |
|------|------|------|------|
| [0001](0001-plugin-menu-ownership.md) | 插件菜单归属与 `getMenus()` 扩展点 | Accepted | 2026-08-02 |
| [0002](0002-main-app-plugin-scope-isolation.md) | 主应用与插件范围隔离规约 | Accepted | 2026-08-03 |
| [0003](0003-deprecate-plugin-l4d2-standalone.md) | 废弃 plugin-l4d2-standalone 模块 | Accepted | 2026-08-03 |
| [0004](0004-host-lan-identification.md) | 主机局域网标识（isLanHost）引入 | Accepted | 2026-08-09 |
| [0005](0005-run-status-vocabulary-unification.md) | run_status 状态词汇表统一（InstanceStatus 唯一权威） | Accepted | 2026-08-13 |
| [0006](0006-patch-install-decision-tree.md) | 补丁安装（PatchInstallService）决策树与执行模型 | Accepted | 2026-08-13 |
| [0007](0007-plugin-frontend-nightops-token-isolation.md) | 插件前端 Night Operations token 隔离（复制而非共享） | Accepted | 2026-08-16 |
| [0008](0008-plugin-deploy-config-extension.md) | 插件部署方式配置扩展 | Accepted | 2026-08-16 |
| [0009](0009-platform-capability-requirements.md) | 平台侧能力需求（dnf-tw 多实例依赖） | Accepted | 2026-08-18 |
| [0010](0010-deploy-resource-limit-override.md) | 部署资源限制生效链路（override 文件方案） | Accepted | 2026-08-18 |
| [0011](0011-scheduled-task-management.md) | 定时任务管理（Schedule）独立模型 | Accepted | 2026-08-22 |
| [0012](0012-app-containerization-and-db-reserve.md) | 应用容器化部署与多数据库预留 | Accepted | 2026-08-22 |
| [0013](0013-ci-image-build-workflow.md) | CI 镜像构建工作流（GitHub Actions + GitLab CI） | Accepted | 2026-08-22 |
| [0014](0014-plugin-dev-docs-copies-roles.md) | 插件开发文档三副本职责分工 | Superseded（2026-12-30，skill 副本已移除） | 2026-08-29 |
| [0015](0015-multi-database-dialect-support.md) | 多数据库方言支持（SQLite / MySQL / PostgreSQL） | Accepted | 2026-08-29 |
| [0016](0016-rcon-host-capability.md) | RCON 能力上提为主应用宿主服务 | Accepted | 2026-08-29 |
| [0017](0017-instance-info-provider.md) | 实例信息 Provider 扩展点（玩家数插件化查询） | Accepted | 2026-08-29 |
| [0018](0018-map-upload-task-and-archives.md) | 地图上传任务化与压缩包支持 | Accepted | 2026-08-30 |
| [0019](0019-steam302-headless-docker.md) | Steam302 主机加速——无头精简包 + Docker 化部署 | Accepted | 2026-09-06 |
| [0020](0020-restart-mode-semantics-and-persistence.md) | 重启模式语义收敛与持久化 | Accepted | 2026-09-06 |
| [0021](0021-host-environment-tool-install.md) | 主机环境工具安装——白名单 + 发行版自适应 + 同步执行 | Accepted | 2026-09-07 |
| [0022](0022-l4d2-plugin-market-unification.md) | L4D2 插件市场统一——三 Tab 页面化，取消弹窗与独立商店菜单 | Accepted | 2026-09-11 |
| [0023](0023-container-adoption.md) | Docker 容器手动认领为游戏实例（Container Adoption） | Accepted | 2026-09-11 |
| [0024](0024-cloud-drive-host-capability.md) | 云盘能力上提为主应用宿主服务（clp-sdk 嵌入 + ExtensionClient 宿主化） | Accepted | 2026-09-15 |
| [0025](0025-l4d2-cloud-map-install.md) | L4D2 地图中心云盘转存安装（主机直连优先、平台中转兜底） | Accepted | 2026-09-15 |
| [0026](0026-host-tooling-container.md) | 工具容器宿主能力（platform-tools 临时容器通用化 + HostToolingService） | Accepted | 2026-09-15 |
| [0027](0027-l4d2-map-recognition-launch-commands.md) | L4D2 地图识别与开图命令（analyzeVpk 语义方法 + 摘要键控共享识别 + 开图命令流） | Accepted | 2026-09-15 |
| [0028](0028-map-center-incremental-crawl.md) | 地图中心增量爬取水位线早停（库内派生水位线 + 乱序保护） | Accepted | 2026-09-17 |
| [0029](0029-long-lived-api-token.md) | 长期可吊销 API Token（凭证方案 A，与登录 JWT 并存） | Accepted | 2026-10-02 |
| [0030](0030-frontend-usepolling-dual-copy.md) | 前端 usePolling 双副本（行为类工具同样走复制） | Accepted | 2026-10-15 |
| [0031](0031-instance-archive-import.md) | 实例归档导入（单压缩包上传 + 主机解压 + 目录级落位） | Accepted | 2026-10-18 |
| [0032](0032-platform-tools-alpine-7zz.md) | platform-tools Alpine 镜像与 7zz 解压实现修订 | Accepted | 2026-10-19 |
| [0033](0033-container-identity.md) | 容器身份与容器状态映射的单一所有者——`dead` 判 ERROR、`paused` 判 STOPPED | Accepted | 2026-11-08 |
| [0034](0034-pty-session-and-frame-protocol.md) | 终端会话（PTY）与 WebSocket 帧协议的单一实现 | Accepted | 2026-11-09 |
| [0035](0035-deploy-config-assembly.md) | 部署配置的唯一装配点 | Accepted | 2026-11-09 |
| [0036](0036-instance-file-transport.md) | 实例文件传输接缝（路由与执行分离） | Accepted | 2026-11-09 |
| [0037](0037-multi-theme-token-contract.md) | 多主题与 token 契约（CSS 变量为唯一事实源，supersede ADR-0007 第1、2条） | Accepted | 2026-12-02 |
| [0038](0038-platform-plugin-store.md) | 平台插件商店中心——多源 Release JAR 目录与受管安装 | Accepted | 2026-12-20 |
| [0039](0039-platform-plugin-package-admission.md) | 平台插件商店准入——平台插件包静态规范、异步校验与安装计划 | Accepted | 2026-12-20 |

## 术语表

参见 [glossary.md](glossary.md)。

## 写作约定

- 文件名：`NNNN-kebab-case-title.md`（NNNN 为四位顺序号，从 0001 起）
- 状态取值：`Proposed` / `Accepted` / `Superseded by NNNN` / `Deprecated`
- 每条 ADR 控制在 300 行以内，长论述拆到 spec 文档并在 Context 中引用
- 决策以"主语 + 谓语 + 宾语 + 理由"句式表述，避免"我们决定…"的模糊表述

## 相关文档

- [插件开发指南](../../plugin-development/README.md)
- [架构文档](../../architecture/ARCHITECTURE.md)
- [设计 spec 文档目录](../specs/)
