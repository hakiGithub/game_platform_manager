# SERVER-BROWSER-01 已部署服务器连接大厅

Status: resolved
Type: feature
Ticket: SERVER-BROWSER-01
Branch: dev_SERVER-BROWSER-01

## 背景
用户希望像游戏官网服务器列表那样查看现有已部署且可连接的服务器，以卡片展示简介，并为 Steam 游戏提供 `steam://` 唤起连接和连接命令。

## 目标（Definition of Done）
1. 新增已登录用户可访问的“服务器大厅”页面与侧边栏入口。
2. 后端提供安全的只读连接目录接口，聚合已部署实例、主机地址、游戏元数据、连接地址/端口、简介/图标与连接方式，不返回密码等敏感配置。
3. Steam 游戏卡片支持一键唤起 `steam://connect/<address>:<port>`、复制 `connect <address>:<port>` 命令、复制地址；支持非 Steam 自定义协议与纯地址复制兜底。
4. 卡片展示游戏简介、状态、主机、地址端口、玩家人数（可用时），支持关键词/游戏/仅可连接筛选和手动刷新。
5. 元数据支持可选 `connection` 配置（协议类型、Steam AppID、命令模板、玩家侧地址覆盖/配置键），并在内置常用游戏上配置正确值。
6. 全量后端与前端 UT 零失败；新增受影响 Playwright E2E 与固定冒烟集在隔离被测栈实际执行并通过。

## 交互与接口草图
- 路由：`/services/server-browser`，侧边栏位于“服务编排”下“服务器大厅”。
- 接口：`GET /api/server-browser`（可选 `keyword`、`gameCode`、`connectableOnly`），返回列表，字段含 `instanceId`、`instanceName`、`gameCode`、`gameName`、`description`、`iconUrl`、`status`、`connectable`、`hostId`、`hostName`、`address`、`port`、`endpoint`、`connectionType`、`steamAppId`、`launchUrl`、`connectCommand`、`onlinePlayers`、`maxPlayers`、`connectHint`；另有 `PUT /api/server-browser/{instanceId}/connection` 专门更新玩家连接地址覆盖。
- 页面：顶部说明与统计、筛选工具栏、响应式卡片网格、空态；运行中卡片主按钮为“Steam 连接”或对应连接动作，未运行实例禁用直连但保留复制/详情入口并明确提示。

## 影响范围
后端 core 与游戏 YAML 元数据；前端 API、页面、路由、侧边栏、单元测试与 E2E。仅主仓库，无跨仓库契约变更。

## 验收标准
- 已部署 L4D2 等 Steam 实例生成正确 `steam://connect/...` 和 `connect ...` 命令，卡片展示简介与图标。
- 支持玩家侧公网地址/域名覆盖内网 SSH IP，端口取实例实际游戏端口或 `configInfo.port`。
- 停止实例明确标为不可直连；默认突出运行中实例，支持切换仅看可连接。
- 接口响应不包含 `configInfo`、`rconPassword`、`password`、`serverPassword` 等敏感字段。
- 三套主题与窄屏布局无硬编码颜色、无明显溢出。

## Comments
- 2027-01-02 由 root（writer + 由编排者明确指派的 integrator）按本地 `parallel-development-workflow.md` 流程创建；`dev` 与 `dev_<票号>` 仅保留本地，不推送远端。
- 写者自测：`mvn -B test` 在隔离非 root MariaDB 10.11 上 core 1059 条 + plugin 18 条全部通过、0 跳过；前端 `npm run test:run` 48 文件 687 条通过；`npm run build` 通过；新增前端文件 ESLint 0 错误 0 警告。
- 隔离 E2E 自测：固定 `smoke` 22 条通过（含本特性 `servers.spec.js` 4 条），0 失败、0 SKIP、0 未执行。正式集成凭证绑定最终候选 SHA 存于 `.git/agent-flow/`。
