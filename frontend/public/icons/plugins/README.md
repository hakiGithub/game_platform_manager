# 插件入口高清图标

侧边栏的 9 个游戏插件入口与插件商店的插件卡片统一使用本目录下的 **256×256 PNG** 图标。

插件 JAR 自带的 `ui/assets/icon.png` 多数只有 32×32（`dnf_tw` 还是白底 logo），直接展示会模糊、
风格不统一，因此宿主图标优先；未收录的 `gameCode` 仍使用运行时图标
`/api/pf4j/plugin/{gameCode}/ui/assets/icon.png`。

加载失败时的回退链：

- 侧边栏：宿主图标 → `manifest.icon`（插件自带图标）→ Element Plus `Compass`。
- 插件商店卡片：宿主图标 → 插件 JAR 运行时图标 → Element Plus `Connection` 占位。

## 图标来源与处理

| 文件 | 游戏 | 官方来源 | 处理 |
|---|---|---|---|
| `l4d2.png` | 求生之路2 | Steam app 550：[library art 600×900](https://shared.akamai.steamstatic.com/store_item_assets/steam/apps/550/library_600x900_2x.jpg) | 方形裁切 `(0, 0, 600, 600)` → 256×256 |
| `dst.png` | 饥荒联机版 | Steam app 322330：[library art 600×900](https://shared.akamai.steamstatic.com/store_item_assets/steam/apps/322330/library_600x900_2x.jpg) | 方形裁切 `(0, 0, 600, 600)` → 256×256 |
| `dnf_tw.png` | DNF 台服 | Steam app 495910：[library art 600×900](https://shared.akamai.steamstatic.com/store_item_assets/steam/apps/495910/library_600x900_2x.jpg) | 方形裁切 `(0, 300, 600, 900)` → 256×256（保留角色与 DNF logo） |
| `sdtd.png` | 7 Days to Die | Steam app 251570：[library art 600×900](https://shared.akamai.steamstatic.com/store_item_assets/steam/apps/251570/library_600x900_2x.jpg) | 方形裁切 `(0, 0, 600, 600)` → 256×256 |
| `stardew.png` | 星露谷物语 | Steam app 413150：[library art 600×900](https://shared.akamai.steamstatic.com/store_item_assets/steam/apps/413150/library_600x900_2x.jpg) | 方形裁切 `(0, 60, 600, 660)` → 256×256 |
| `minecraft.png` | 我的世界 | [minecraft.net 官方苦力怕 logo 500×500](https://www.minecraft.net/content/dam/minecraftnet/franchise/logos/Homepage_Download-Launcher_Creeper-Logo_500x500.png) | 等比缩放 256×256 |
| `freekill.png` | FreeKill | 插件自带图标 `/api/pf4j/plugin/freekill/ui/assets/icon.png`（300×300） | 等比缩放 256×256，保留透明圆角 |
| `fivem.png` | FiveM | [CitizenFX 官方 GitHub 头像 256×256](https://avatars.githubusercontent.com/citizenfx?s=256) | 白色 logo 重着色为 FiveM 品牌绿 `#66AD43`，保留深色底 |
| `dn.png` | 龙之谷 | Steam app 1689070：[library art 600×900](https://shared.akamai.steamstatic.com/store_item_assets/steam/apps/1689070/library_600x900_2x.jpg) | 方形裁切 `(0, 200, 600, 800)` → 256×256（保留角色脸部与龙之谷 logo） |

以上素材均取自各游戏官方商店页 / 官方站点 / 官方 GitHub 组织；图标仅用于标识对应的游戏插件，
版权归各游戏厂商、发行商或项目方所有。素材原图与生成脚本保存在工作区外部的
`.build-logs/icon-audit/`（`src/`、`build_icons.py`），不随仓库分发。
