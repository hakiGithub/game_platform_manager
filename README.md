# Game Platform Manager

> 面向个人游戏服运维场景的轻量级游戏服务器统一管理平台 —— 多主机纳管、多游戏部署与插件化增强管理。

[![Java](https://img.shields.io/badge/Java-17-blue)](https://openjdk.org/projects/jdk/17/)
[![Spring Boot](https://img.shields.io/badge/Spring%20Boot-3.2.5-brightgreen)](https://spring.io/projects/spring-boot)
[![Vue](https://img.shields.io/badge/Vue-3.4-42b883)](https://vuejs.org/)
[![PF4J](https://img.shields.io/badge/PF4J-3.10.0-orange)](https://pf4j.org/)

Game Platform Manager（GPM）采用前后端分离与插件化架构：平台负责主机、容器、实例生命周期等通用运维能力，具体游戏的 Web 管理台由独立插件通过 **PF4J（Spring 子容器）+ Wujie 微前端** 注入。前端按"工作台 / 资源 / 服务 / 扩展 / 系统"组织信息架构，所有页面数据均来自真实 REST API（仓库不含运行时 mock）。

## 核心特性

- **主机纳管**：SSH 连接池管理、资源监控、Web SSH 终端、主机环境工具安装
- **多形态部署**：支持 LinuxGSM、Docker、Docker Compose、LinuxGSM Docker 四种部署方式，游戏元数据支持外置扩展与热重载
- **实例全生命周期管理**：部署向导、启停重启、配置与文件管理、状态同步、备份还原、归档导入
- **独立公开服务器大厅**：脱离管理后台外壳的公开只读页面 `/server-lobby`，免登录即可浏览在线服务器卡片、人数与连接地址（支持搜索、游戏标签筛选、排序、分页与 30 秒自动刷新）
- **多游戏连接方式**：Steam 游戏通过原生 `steam://connect/...` 链接一键唤起并提供 `connect` 命令复制；DST 专用连接命令、FiveM `fivem://connect/...` 与非 Steam 游戏复制地址分别处理，连接规则由游戏元数据 `game.connection` 声明（保存在现有 `deploy_config.connection` JSON，无数据库迁移）
- **插件化扩展**：基于 PF4J 的 Java 插件框架 + Wujie 微前端子应用，支持热部署（免重启后端）与实例动态信息（`InstanceInfoProvider`）
- **宿主能力面**：统一向插件开放 RCON（Source 协议）、SSH 隧道、实例文件、云盘与主机工具等宿主服务
- **任务与调度**：异步任务中心（重试 / 互斥 / 进度追踪）与定时计划调度，支持插件任务处理器
- **安全与审计**：JWT + Spring Security 认证、BCrypt 密码哈希、敏感信息 AES 加密存储、操作审计日志与导出

## 界面截图

以下截图均采集于 2027-01 的真实运行环境（Night Ops 深色主题 + 独立公开大厅页）：

独立公开服务器大厅（`/server-lobby`，免登录直接访问、无后台侧边栏，Steam 游戏卡片提供一键连接按钮）：

![独立公开服务器大厅](docs/screenshots/server-lobby.png)

| 运行总览 | 实例服务 |
|---|---|
| ![运行总览](docs/screenshots/overview.png) | ![实例服务](docs/screenshots/instances.png) |

游戏目录（游戏元数据、部署能力、默认端口与模板状态）：

![游戏目录](docs/screenshots/games.png)

> 更多截图索引见 [docs/screenshots/README.md](docs/screenshots/README.md)。

## 技术栈

| 层 | 技术选型 |
|---|---|
| 后端 | Java 17 · Spring Boot 3.2.5 · Spring Security 6 · MyBatis-Plus 3.5.6 · Apache MINA SSHD 2.12 · Docker Java 3.3 · PF4J 3.10 · JWT 0.12 |
| 前端 | Vue 3.4 · Vite 5.2 · Element Plus 2.6 · Pinia 2.1 · Vue Router 4 · XTerm.js 5.3 · Wujie 微前端 · Vitest · Playwright |
| 数据库 | SQLite（默认，嵌入式零安装）/ MySQL 8.4（兼容 MariaDB）/ PostgreSQL 16 —— 由数据源元数据自动识别方言（ADR-0015） |

## 快速开始

### 环境要求

- JDK 17+
- Maven 3.8+
- Node.js 18+
- （可选）Docker / Docker Compose：用于容器形态部署与运行游戏实例
- 目标 Linux 主机需具备 SSH 访问权限

### 一键启动（推荐）

Windows PowerShell：

```powershell
.\scripts\rebuild-restart-all.ps1
# 常用参数：-SkipBackendCompile / -SkipPlugins / -SkipFrontend / -FrontendPort <端口> / -SkipVerify
```

Linux / macOS / Git Bash：

```bash
bash scripts/start-all.sh
# 常用参数：--backend-only / --frontend-only / --skip-compile / --skip-plugins / --port 3001 / --db /path/to/db.sqlite
```

脚本会自动完成后端编译、同级目录默认插件打包（如存在 `../plugin-l4d2`）与前后端进程重启，PID 记录于 `logs/` 目录。

### 分别启动

1. **启动后端**（默认端口 `8080`）：

   ```powershell
   Set-Location backend
   mvn spring-boot:run
   ```

2. **启动前端**（默认端口 `3000`，自动代理 `/api` 与 WebSocket 到 `http://localhost:8080`）：

   ```powershell
   Set-Location frontend
   npm install
   npm run dev
   ```

3. 浏览器访问 <http://localhost:3000>。默认初始管理员账号为 `admin` / `admin123`（**首次登录后请立即修改密码**）。开发模式下必须先启动后端。公开服务器大厅无需登录，直接访问 <http://localhost:3000/server-lobby>。

### 切换数据库

默认使用嵌入式 SQLite，开箱即用。如需切换 MySQL / PostgreSQL，只需在 `backend/core/src/main/resources/application.yml`（或环境变量）中替换标准 `spring.datasource` 连接配置（URL、用户名、密码、驱动），启动时会自动识别方言并执行对应 `db/schema-{方言}.sql` 与 `db/data-{方言}.sql` 初始化脚本；`db/migration/` 增量迁移目前仅对 SQLite 生效。详见 [ADR-0015](docs/design/adr/0015-multi-database-dialect-support.md)。

## 系统架构与项目结构

```text
game_platform_manger/
├── backend/                          # Spring Boot 多模块后端（parent: gpm-parent）
│   ├── api/                          # SDK API 契约模块（gpm-api，随 SDK 发布）
│   ├── plugin/                       # PF4J 插件 SDK：扩展点、宿主能力 SPI、任务 API（gpm-plugin）
│   ├── sdk/                          # 独立 SDK 发布父 POM（gpm-sdk-parent，含 Central 发布配置）
│   ├── sdk-bom/                      # SDK 版本对齐 BOM
│   ├── core/                         # 主应用：启动类、控制器、业务服务、WebSocket、Docker/SSH/RCON 实现
│   ├── plugin-template/              # 插件工程脚手架模板（gpm-plugin-template）
│   └── plugins/                      # 运行时插件 JAR 存放目录（构建产物，非源码）
├── frontend/                         # 主前端（Vue 3 + Vite），含 Wujie 容器与插件管理页
│   └── e2e/plugins/                  # 各游戏插件的 E2E 测试包（统一放在主仓库维护）
├── scripts/                          # 全栈启动、重启、插件热部署、E2E 与元数据刷新脚本
├── docs/                             # 项目文档（架构 / API / ADR / 测试 / 插件开发 / 插件登记）
└── AGENTS.md                         # AI Agent 协作与工程约定指南
```

### 插件仓库不在本仓库内

所有游戏插件均已拆分为独立 Git 仓库，位于本仓库的**同级目录**（如 `../plugin-l4d2`、`../plugin-dst` 等）。打包后的插件 JAR 放入 `backend/plugins/` 加载。

- 权威"游戏 ↔ 插件"映射、通信路线与上线状态：见 [插件登记表](docs/plugins.md)。
- 插件能力与宿主 SDK 使用情况：见 [插件能力与 SDK API 使用矩阵](docs/plugins-capability-matrix.md)。

## 插件开发与热部署

平台通过 PF4J + Spring 子容器运行插件后端，通过 Wujie 加载插件前端子应用。完整指南见 [docs/plugin-development/](docs/plugin-development/README.md)。

核心约定：

- 插件通过 `provided` 依赖 `io.github.hakigithub:gpm-api:1.0.0` 与 `gpm-plugin:1.0.0`；独立仓库构建前先执行 `mvn -f backend/sdk/pom.xml install -DskipTests`（继承 `gpm-parent` 的插件还需先执行 `mvn -f backend/pom.xml -N install`）。
- 菜单由 `getMenus()` 唯一声明（ADR-0001），前端路由 `path` 必须与菜单 path 严格一致；仅支持 Wujie 与 dev 两种前端模式（ADR-0003）。
- 改动插件代码后使用热部署脚本，无需重启后端：

  ```bash
  # 默认针对 ../plugin-l4d2（支持 --skip-frontend / --skip-build / --jar /path/to/plugin.jar）
  bash scripts/deploy-plugin.sh

  # 部署其他独立仓库构建好的 JAR
  PLUGIN_ID=plugin-dst JAR_NAME=plugin-dst-1.0.0.jar \
    bash scripts/deploy-plugin.sh --skip-build --jar /abs/path/plugin-dst-1.0.0.jar
  ```

## 页面路由

| 工作区 | 主要路由 | 功能 |
|---|---|---|
| 公开服务器大厅（独立页） | `/server-lobby` | 免登录只读浏览在线服务器，脱离 `MainLayout`；旧 `/services/server-browser` 重定向至该地址 |
| 工作台 | `/workspace/overview` | 运行总览 |
| 资源管理 | `/resources/hosts/list`、`/resources/containers/list` | 主机列表 / 详情 / Web 终端，容器列表 / 详情 |
| 服务编排 | `/services/instances/list`、`/services/games/list`、`/services/tasks/list` | 实例管理 / 部署 / 详情，游戏目录，任务中心 |
| 扩展中心 | `/extensions/plugins/list`、`/extensions/store` | 插件安装与管理、插件商店、插件工作区（Wujie 子应用挂载） |
| 系统设置 | `/system/configuration`、`/system/accounts` | 系统配置、云盘账号 |

旧版 `/dashboard`、`/host`、`/instance` 等路径保留兼容重定向。

公开大厅的接口与可见性边界：

- 公开页只调用匿名白名单接口 `GET /api/server-lobby`（前端请求不携带 Token、`credentials: "omit"`），只返回运行中且连接地址端口有效的实例；返回字段经专用 VO 白名单投影，不含主机 SSH 地址字段（`hostIp`）、`hostId`、运维备注 `remark`、`configInfo` 或密码凭据。玩家连接端点本身在未配置公网覆盖地址时仍使用主机 IP 供玩家直连。
- 后台侧边栏与命令面板不展示大厅入口。管理连接覆盖接口 `GET /api/server-browser` 与 `PUT /api/server-browser/{id}/connection`（设置玩家入口 `connectAddress` / `connectPort`）仍需 JWT 登录，匿名访问返回 `401`。

## 测试与代码质量

```powershell
# 后端单元测试（含 JaCoCo 覆盖率报告：mvn jacoco:report）
Set-Location backend; mvn test

# 前端单元测试与代码检查
Set-Location frontend
npm run test:run
npm run lint

# 前端 E2E（Playwright，含冒烟分组 smoke）
npm run e2e:smoke
```

Linux / Git Bash 下也可使用与 GitHub Actions 一致的本机 Java 冒烟入口（需先打包后端 fat jar 并安装 Chromium）：

```bash
mvn -f backend/pom.xml -pl core -am package -DskipTests -Djacoco.skip=true
bash scripts/e2e-ci.sh --group smoke
```

固定 smoke 分组包含 `e2e/server-lobby` 匿名公开页用例（公开接口白名单与 401 边界、无 Token 独立外壳、筛选排序、移动端宽度与后台无入口重定向）。

测试策略与 E2E 用例见 [frontend/e2e/README.md](frontend/e2e/README.md)。

## 文档导航

| 文档 | 说明 |
|---|---|
| [文档总览](docs/README.md) | `docs/` 目录分层索引 |
| [AI Agent 协作指南](AGENTS.md) | 工程约定、关键架构决策与安全规范 |
| [架构文档](docs/architecture/ARCHITECTURE.md) | 系统架构、模块职责与数据流 |
| [API 接口文档](docs/api/api-doc.md) | REST API 规范与端点说明 |
| [插件开发指南](docs/plugin-development/README.md) | PF4J + Wujie 插件开发完整指南与示例 |
| [插件登记表](docs/plugins.md) | 权威的"游戏 ↔ 插件"映射与通信路线 |
| [UI/UE 设计规范](docs/design/ui-design-spec.md) | 界面与交互设计规范（Night Ops） |
| [ADR 决策记录](docs/design/adr/README.md) | 架构决策记录（ADR-0001 ~ 最新） |
| [后端开发指南](backend/AGENTS.md) / [前端开发指南](frontend/AGENTS.md) | 各端开发细则 |
| [SDK 发布说明](backend/sdk/README.md) | 插件 SDK Maven Central 发布坐标与说明 |

## 许可证

插件 SDK 发布 POM（`backend/sdk/pom.xml`）声明为 Apache License 2.0；主应用仓库根目录暂未附带独立的 `LICENSE` 文件，商业使用或二次分发前请先与项目作者确认授权。
