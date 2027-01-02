# 公开独立服务器列表页（Server Lobby）设计

## 背景与纠偏
`SERVER-BROWSER-01` 把服务器卡片放进了管理后台 `MainLayout` 与侧边栏中，不符合用户期望。用户明确需要**脱离管理台的独立页面**，像游戏官网服务器列表一样通过独立 URL 打开，并选择了**公开免登录、只读访问**，路径 `/server-lobby`。

## 目标（Definition of Done）
1. 页面是顶层独立路由 `/server-lobby`，不挂在 `MainLayout` 下，不渲染后台侧边栏/顶栏；无登录态的新访客可直接访问，不跳转 `/login`。
2. 管理后台侧边栏移除“服务器大厅”，命令面板移除该管理菜单项；旧 `/services/server-browser` 直接重定向到独立 `/server-lobby`。
3. 公开页只展示**运行中且连接地址端口有效**的服务器：图标、服务器名、游戏名、简介、节点名、人数、连接地址、连接方式与连接命令。支持关键词、游戏标签筛选、排序、手动/自动刷新、分页。
4. Steam 游戏提供原生 `steam://connect/{endpoint}` 链接和 `connect {endpoint}` 命令；保留 DST / FiveM / Minecraft 等既有差异化连接配置。
5. 新增公开只读接口 `GET /api/server-lobby` 与公开图标静态访问放行；使用独立的 `PublicServerLobbyItemVO`，绝不返回 `hostIp`（SSH IP）、`hostId`、`configInfo`、备注原文、地址覆盖内部标记或任何密码。管理端接口 `/api/server-browser` 及其写接口继续保持登录认证，公开页无任何写接口或管理操作。
6. 全部主题 Token、响应式布局；全量 UT 0 失败、受影响用例无 SKIP，隔离 E2E 在无登录态下真实执行并通过，固定 smoke 零失败零 SKIP。

## 接口与安全契约
- 公开：`GET /api/server-lobby`（`SecurityConfig` 仅放行 `GET /server-lobby` 与 `GET /icons/**`）。响应白名单字段：
  `instanceId, instanceName, gameCode, gameName, description, iconUrl, hostName, status, statusText, address, port, endpoint, connectionType, steamAppId, launchUrl, launchLabel, connectCommand, connectHint, onlinePlayers, maxPlayers`。
  不返回：`hostIp`、`hostId`、`configInfo`、`remark`、`configuredConnectAddress`、`deployType`。
- 鉴权保护（匿名访问必须 401）：
  - `GET /api/server-browser`
  - `PUT /api/server-browser/{id}/connection`
- 公开页面 UI 不包含“管理实例”“连接设置”“启停”等后台入口；顶部只保留克制的站点导航与可选的管理后台链接（进入后仍按原规则鉴权）。

## 影响范围
主仓库后端公开 VO/接口/安全配置与 UT；前端顶层路由、独立页面与卡片、移除后台菜单/内嵌页、Vitest 与 Playwright E2E；API 文档。无数据库迁移、无插件仓库改动。
