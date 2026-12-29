# 插件入口兜底图标

侧边栏优先使用插件 `manifest.icon`（插件 JAR 自带的 `ui/assets/icon.png`）。
较早发布的 `plugin-l4d2`、`plugin-stardew` 插件包内没有图标资源，这里放宿主内置的
方形兜底图标（128×128），仅在这两个游戏缺少 `manifest.icon` 时使用。

素材来自对应游戏的 Steam 官方商店主视觉，裁切为正方形后缩放到 128×128：

- `l4d2.png`：<https://shared.akamai.steamstatic.com/store_item_assets/steam/apps/550/library_600x900_2x.jpg>（顶部方形裁切）
- `stardew.png`：<https://shared.akamai.steamstatic.com/store_item_assets/steam/apps/413150/library_600x900_2x.jpg>（顶部方形裁切）

当 `manifest.icon` 加载失败时也会先回退到这里的图标；兜底图标也不可用时才回退为
Element Plus 的 `Compass` 图标。若后续插件包补上了自己的图标，宿主图标会自动让位。
