# 参考实现剖析（plugin-l4d2）

> 对齐版本：v3.3.0（ADR-0003）｜ 权威源：独立仓库 [hakiGithub/plugin-l4d2](https://github.com/hakiGithub/plugin-l4d2)（本地 `../plugin-l4d2/`）

`plugin-l4d2` 已拆为独立仓库，是完整的双端插件参考实现，含两个子模块：

```
plugin-l4d2/
├── plugin-l4d2-core/         # 核心 JAR（嵌入式）
└── frontend/                 # Vue 3 + Vite 子应用
```

> 注：`plugin-l4d2-standalone` 已废弃并物理删除（ADR-0003，v3.3.0）。

## 1. 后端入口

**L4D2Plugin**（`plugin-l4d2-core`）：标准 PF4J 入口，仅日志。

**L4D2Extension**（`GameEnhancementExtension` 实现）：
- `getGameCode()` = `"l4d2"`，`getGameName()` = `"求生之路2"`
- `getManifest()` 返回 `apiEndpoints` map + 元数据（**ADR-0001 已删除 `features` 与 `frontend.menus` 字段**）
- `getMenus()` 返回 20 项 `PluginMenuDeclaration`（仪表盘、配置管理组[服务器配置、服务器信息、预设场景]、运维控制组[控制台、系统监控、日志、重启管理]、地图管理组[地图管理、地图中心 requireInstance=false]、玩家管理组[玩家统计、管理员]、扩展与数据组[插件管理、备份还原、下载管理]）
- 实现全部生命周期钩子：`onInstanceCreate`（懒初始化插件库）、`onInstanceStart/Stop/Delete`
- `getIcon()` = `"assets/l4d2-icon.png"`，`getBasePackage()` = `"com.gameplatform.plugin.l4d2"`

**plugin.properties**：`plugin.id=plugin-l4d2`、`plugin.class=...L4D2Plugin`、`plugin.gameCode=l4d2`、`plugin.basePackage=...`。

## 2. 扩展资源（@ExtensionModel）

L4D2 声明了多个资源模型：`AdminResource`/`AdminSpec`、`PluginConfigResource`/`PluginConfigSpec`、`PluginBackupResource`/`PluginBackupSpec`、`DownloadTaskResource`、`SystemMetricResource`、`ChunkUploadResource`、`PlayerStatSnapshotResource` 等，均通过 `ExtensionClient` 持久化。

## 3. 控制器与宿主服务

控制器按 `/api/plugin/l4d2/*` 前缀：`MapController`、`BackupController`、`DownloadController`、`PresetController`、`LogsController`、`ChunkUploadController`、`PlaytimeController`、`PluginStoreController`。通过注入 `InstanceQueryService`、`InstanceFileService`、`FileAccessService`、`ExtensionClient`、`TaskService` 实现业务。

## 4. 任务处理器

`TaskHandlerExtension` 实现（`@Component`）注册 `crawl`、`backup` 等 Handler，`source` 自动填充为 `L4D2`。

## 5. 前端子应用

- `utils/runtime.ts` 的 `detectMode()` 区分两模式（wujie + dev，ADR-0003）
- `router/index.ts` 路由 path（`/dashboard`、`/maps`、`/map-center`、`/rcon`、`/monitor`、`/player-stats` 等）与 `L4D2Extension.getMenus()` 声明的菜单 path 严格对齐（ADR-0001）
- `stores/plugin.ts` 在 Wujie 模式从 `window.$wujie.props` 读取实例信息
