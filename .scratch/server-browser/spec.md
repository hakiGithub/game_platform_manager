# 已部署服务器连接大厅（Server Browser）设计

## 背景
平台当前以运维视角展示实例表格，缺少面向玩家/管理员的“像游戏官网服务器列表一样”浏览已部署服务器并一键进入游戏的入口。

## 目标
- 基于平台已部署实例生成服务器卡片目录，默认展示运行中且地址端口有效的可连接实例，可切换查看已停止实例。
- 卡片展示游戏图标、服务器名称、游戏简介、所属主机、连接地址与游戏端口、状态、在线/最大人数（有数据时）、连接命令与提示。
- Steam 游戏使用原生 `<a href="steam://connect/...">` 唤起链接以及可复制的 `connect {endpoint}` 控制台命令；提供一键复制服务器地址。
- 非 Steam 游戏按元数据连接配置提供自定义协议或复制地址能力；DST 使用 Steam 启动链接 + `c_connect` 专用命令，FiveM 使用 `fivem://connect/{endpoint}`，Minecraft/DNF 走纯地址连接。
- 支持关键词搜索、游戏筛选、排序、仅看可连接过滤、手动/30 秒静默刷新与分页；遵循平台主题 Token 契约。
- 连接信息由后端专用只读 VO 聚合，不向前端泄露 `configInfo` 中的 RCON/游戏/数据库密码；支持卡片弹窗设置/清除玩家侧公网连接地址与端口覆盖，不改主机 SSH 地址。

## 非目标
- 不做公网穿透/NAT 自动探测，不修改实例启停或游戏监听端口逻辑，不改动外部插件仓库，不自动晋级主干。

## 接口与元数据契约
- 页面路由：`/services/server-browser`，侧边栏“服务编排 → 服务器大厅”，命令面板可检索。
- `GET /api/server-browser`：可选 `keyword`、`gameCode`、`connectableOnly`，返回 `Result<List<ServerBrowserItemVO>>`。排除 `not_installed`，运行且端点有效才可连接。
- `PUT /api/server-browser/{instanceId}/connection`：body `{address, port}`，只更新/清除 `configInfo.connectAddress` 和 `connectPort`，校验地址字符和 1-65535 端口。
- `game.connection` YAML：存入现有 `deploy_config.connection` JSON，免数据库迁移；支持 `type`、`steamAppId`、`launchTemplate`、`commandTemplate`、`addressConfigKey` / `addressConfigKeys`、`portConfigKey`、`portConfigInfoKey`、`launchLabel`、`hint`。
- 地址优先取实例 `connectAddress`，再取配置的额外地址键（排除空、0.0.0.0、127.0.0.1、localhost）和默认公共地址键，最后回退 `host.ipAddress`。端口优先 `connectPort`，再取 `portConfig` 游戏端口、`configInfo` 指定端口/通用端口、元数据默认端口。

## 影响范围
仅 `game_platform_manager` 主仓库后端 core、内置游戏 YAML 与前端。无 SDK 接口破坏、无数据库结构迁移、无跨仓库依赖。
