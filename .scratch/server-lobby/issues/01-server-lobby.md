# SERVER-LOBBY-01 公开独立服务器列表页（脱离管理后台）

Status: resolved
Type: feature
Ticket: SERVER-LOBBY-01
Branch: dev_SERVER-LOBBY-01（GitHub 提交流程分支 dev_10）
GitHub-Issue: https://github.com/hakiGithub/game_platform_manager/issues/10

## 背景
用户对上一票卡片列表与 Steam 连接能力认可，但明确纠正：希望是**单独的页面**，而不是在管理后台中展示。经用户确认，访问方式为“公开免登录只读访问”，URL 选择 `/server-lobby`。

## 目标（Definition of Done）
- 顶层独立 URL `/server-lobby`，脱离 `MainLayout`，无后台侧边栏与顶栏，匿名用户打开不跳转登录。
- 后台侧边栏与命令面板不再出现该入口；`/services/server-browser` 重定向到 `/server-lobby`。
- 公开接口只返回运行中可连接服务器的安全白名单字段，不暴露主机 SSH IP、内部备注、配置或密码；公开接口只读。
- 独立站点风格页面：品牌头图与统计、大搜索框、游戏标签筛选、排序、响应式卡片网格、Steam 一键连接与复制命令、非 Steam 协议/地址连接。
- 全量后端/前端 UT 通过且无环境性跳过，隔离 Playwright E2E 与固定 smoke 在候选 SHA 上通过且 0 SKIP。

## 交互与接口草图
- `GET /api/server-lobby`：匿名可访问，只返回 `connectable=true` 的实例投影；仅允许连接/浏览动作。
- 独立页顶栏：站点标识“服务器大厅 / SERVER LOBBY”，右侧刷新与低调的“管理后台”链接（进入后台仍需登录）。
- 首屏：大标题、实时在线数/在线人数/游戏数概览、搜索与游戏筛选标签。
- 卡片：图标、服务器名、游戏名、简介、在线人数、地址端口、连接命令、Steam 连接 / 协议连接 / 复制地址按钮；无管理按钮。

## 影响范围
后端 `SecurityConfig`、公开 Controller/VO、`ServerBrowserService` 只读扩展与测试；前端路由/侧边栏/命令面板/图标测试、独立页面与测试、E2E；`docs/api/api-doc.md`。

## 验收标准
- 无 localStorage token 的浏览器上下文访问 `/server-lobby` 正常渲染服务器卡片，且页面 DOM 不包含 `.sidebar` / `.main-layout`。
- 匿名 `GET /api/server-lobby` 200，响应不含 `hostIp`、密码值、`configInfo`、`remark`，也不包含已停止实例。
- 匿名 `GET /api/server-browser` 与 `PUT /api/server-browser/{id}/connection` 返回 401。
- 后台侧边栏不存在“服务器大厅”，旧地址跳转独立 URL。

## Comments
- 2027-01-02 用户明确选择公开免登录与 `/server-lobby`；由 root（writer + integrator 角色分离执行）按本地工作流开发。
- 写者自测：真实非 root MariaDB 10.11 下 `mvn -B test` 共 1079 条通过（core 1061 + SDK 18）、0 失败 0 跳过；`npm run test:run` 50 文件 691 条通过；`npm run build` 通过；新增前端文件 ESLint 0 错误 0 警告。
- 公开无登录 E2E 自测 4/4 通过（含匿名公开 200、管理接口匿名 401、无 token 独立外壳、移动端 390px 零横向溢出、后台无入口与重定向）。最终凭证绑定候选 SHA 存于 `.git/agent-flow/`。
