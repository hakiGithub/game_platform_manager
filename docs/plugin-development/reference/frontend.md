# 前端插件开发

> 对齐版本：v3.3.0（ADR-0003）｜ 权威源：`backend/plugin/` + 独立仓库 `../plugin-l4d2/frontend/` 源码

## 1. 前端两种运行模式

通过 `detectMode()` 区分：

| 模式 | 检测条件 | 路由 history |
|---|---|---|
| Wujie 插件模式 | `window.__POWERED_BY_WUJIE__` 或 `props.mode==='wujie'` | `createWebHashHistory()` |
| Vite 开发模式 | 其余 | `createWebHistory('/')` |

> `standalone` 模式已废弃（ADR-0003，v3.3.0）。

## 2. 三种形态

| 形态 | 后端 | 前端 | 说明 |
|---|---|---|---|
| 纯后端插件 | ✅ Extension+控制器 | ❌ | 无 `ui/` 目录，主应用不渲染前端入口 |
| 纯前端插件 | ❌ | ✅ | **当前无实现，预留**。理论上需后端壳提供 manifest，暂不支持 |
| 双端插件 | ✅ | ✅ | 通过 `getMenus()` → 宿主拼装菜单 → Wujie 加载子应用配对（见 `reference/extension-and-menus.md`） |

## 3. 纯前端插件（预留）

当前平台无纯前端插件实现。若未来支持，需后端提供一个最小 `GameEnhancementExtension` 壳以产出 manifest，前端子应用独立部署。**本章暂留**，不杜撰未实现的流程。

## 4. 运行模式检测（detectMode）

子应用通过 `utils/runtime.ts` 的 `detectMode()` 区分模式：

```ts
export type RuntimeMode = 'wujie' | 'dev'
export function detectMode(props: Record<string, any> = {}): RuntimeMode {
  if (props.mode === 'wujie' || window.__POWERED_BY_WUJIE__) return 'wujie'
  return 'dev'
}
```

路由 history 按模式选择：

```ts
// router/index.ts
const isWujie = Boolean(window.__POWERED_BY_WUJIE__)
const history = isWujie ? createWebHashHistory()        // Wujie: hash 路由
              : createWebHistory('/')                    // dev: 根路径
```

主应用通过 Wujie `props.route` 可指定子应用初始路由。

> **运行模式约定**：
> - 前端必须使用 3000 端口运行，通过 proxy 转发 /api 到后端 8080

## 5. 前后端通信（Wujie）

- **初始化数据**：主应用通过 Wujie `props` 下发（如 instanceId、token）。
- **运行时事件**：通过 Wujie `bus` 广播（`window.$wujie.bus`）。
- 子应用内通过 `window.$wujie.props` 读取初始数据，`window.$wujie.bus.$on/$emit` 收发事件。

> 已切换为 Wujie 微前端架构，旧版 postMessage 通信仅作兼容。

## 6. 前端目录结构

```
plugin-{gameCode}/frontend/
├── src/
│   ├── api/           # API 封装
│   ├── pages/         # 页面（路径须与 getMenus() 声明的 path 对齐）
│   ├── router/index.ts
│   ├── stores/        # Pinia
│   ├── styles/            # Night Ops token 副本 + Element 暗色重肤（ADR-0007）
│   ├── utils/runtime.ts    # detectMode
│   ├── utils/pluginSDK.ts  # Wujie 通信封装
│   └── utils/wujiePopperFix.ts  # Wujie popper 定位修正（§9）
├── vite.config.ts
└── package.json
```

## 7. 前端约定

- 子应用在 Wujie 模式下统一通过 App.vue 包裹 MainLayout（不再在每个页面嵌套 MainLayout），MainLayout 通过 `v-if="!isWujie"` 控制侧边栏渲染
- PluginTab.vue 生成子应用 URL 时必须使用 hash 路由格式 `${entry}#${path}`（如 `/index.html#/maps`），子应用使用 `createWebHashHistory` 解析
- 前端组件中禁止同时使用 `<script setup>` 和 Options API，所有函数需统一放在 `<script setup>` 中
- Wujie 微前端环境下，Element Plus 下拉框/弹出层在主前端未设置全局 z-index 时会被遮挡，需在主前端 `styles/index.scss` 中为所有 popper 类组件统一设置 `z-index: 9999`
- 配置管理表单需设置 `label-width` 为 220px，label 元素使用 `line-height: 32px`、`white-space: normal`、`word-break: break-word` 确保长字段名完整显示且与 input 框垂直对齐
- 表格布局需设置 `table-layout="fixed"` 并固定列宽，确保操作列按钮文字完整显示

## 8. 多主题与 token 契约（ADR-0037，取代 ADR-0007 第 1、2 条）

宿主提供 `dark`（Night Operations）/ `light`（Daylight）/ `contrast`（Graphite）三套主题，在 `<html data-theme>` 上运行时切换。**CSS 变量是 token 唯一事实源**，完整清单与规则见 [主题 Token 契约](../../design/ui-theme-contract.md)。

- **只消费变量，禁止硬编码色值（R1）**：样式一律使用 `var(--platform-*)` / `var(--el-*)`，不得出现 `#rrggbb`、`rgb()`、`rgba()` 或颜色名。
- **禁止声明 token 副本（R2）**：插件样式表不得出现 `:root { --platform-*: ... }`。Wujie 会把 `:root` 改写为 `:host`，副本会覆盖宿主值，导致宿主切换主题后插件页静默不变；生产（Wujie）模式直接继承宿主 `:root`。
- **禁止 import Element Plus 暗色变量表 / 手动加 dark（R3）**：不要 `import 'element-plus/theme-chalk/dark/css-vars.css'`，不要 `document.documentElement.classList.add('dark')`；主题由宿主 `data-theme` 驱动。
- **dev 模式例外**：`detectMode() !== 'wujie'` 时（Vite 直跑 `/`，无 `:root`→`:host` 改写）可条件加载 dev-only token 副本，不得进入生产构建。
- **保留自身 `.el-*` 覆盖**：普通选择器不穿透 shadow 边界，只有自定义属性可继承；插件的 `.el-*` 覆盖规则需保留，并全量改用 `var(--platform-*)`。
- **行为类工具同样复制（ADR-0030）**：带逻辑、会演化的模块（如 `composables/usePolling.ts`）仍走复制，不跨构建共享；主应用是 `.js`、插件侧是 `.ts`，同步是**移植逻辑**而非整文件覆盖，两侧单测保持同一组用例。`utils/terminalTheme.js` 等小体量工具（xterm 不解析 CSS 变量）继续复制（ADR-0007 第 3 条仍有效）。
- **页面模式**：统一页头（mono kicker `GAMECODE COMMAND / XXX` + 标题 + 描述 + 操作区）、状态用 `status-dot` + `--platform-status-*`、卡片 surface-1 + 1px line 边框 + 6px 圆角无阴影、卡片内不再出现裸十六进制浅色。
- **⚠️ sass 私有成员陷阱（仅 dev 副本场景）**：若 dev 模式仍使用 `variables.scss` 副本，变量名以 `$--` 开头（如 `$--color-primary`）；用 `@use ... as *` 时前导 `-` 的成员是私有的，会报 Undefined variable，须去掉 `$--` 前缀（`$--color-primary` → `$color-primary`）。

## 9. Wujie 下 popper 定位漂移（v3.5.0）

**现象**：Element Plus 下拉框（el-select 等）弹层在 Wujie 嵌入下漂移（叠进下方表格 / 跑到视口左上角），dev 模式正常。

**根因**：popper 的 flip/preventOverflow 修饰器基于 iframe 沙箱 window 尺寸判断空间（恒不可用 → 误翻转为 right/top），坐标又按错误的 offsetParent（跨 shadow 解析到宿主侧定位祖先）计算。

**正确修法（运行时几何修正）**：见独立仓库 `../plugin-l4d2/frontend/src/utils/wujiePopperFix.ts`——App.vue 挂载时安装；监听 click/scroll/resize（capture），双 rAF 后把可见 `.el-select__popper` 改 `position: fixed` 并贴合到 `aria-expanded="true"` 输入框所属 `.el-select` rect 正下方。

**❌ 不要用的方案**（均在 Wujie 下破坏弹层开关或定位）：
- `popper-options` 改 `strategy: 'fixed'` → 弹层无法打开（沙箱内 update 抛异常）
- `popper-options` 禁用 flip/preventOverflow → placement 正确但坐标仍错位
- `:teleported="false"` → 被 el-card overflow 裁剪 + 点击事件经 shadow 重定向后开关失灵

## 10. 复制 mygame 示例时的缺失文件（v3.6.0，源自 plugin-dst）

`examples/plugin-mygame/frontend/` 作为底版复制时**不带**以下文件，需自建：

1. **`tsconfig.json`**：示例不含，`npm run build`（vue-tsc）无法运行。最小可用配置：`target/module ES2020/ESNext`、`moduleResolution: "bundler"`、`noEmit: true`、`strict: true`、`paths: {"@/*": ["src/*"]}`、`types: ["node"]`。
2. **`src/env.d.ts`**（Wujie window 类型声明）：示例不含，否则 `window.__POWERED_BY_WUJIE__` / `$wujie` / `__WUJIE_MOUNT` 全部报 TS2339：

```ts
declare interface Window {
  __POWERED_BY_WUJIE__?: boolean
  __WUJIE_MOUNT?: () => void
  __WUJIE_UNMOUNT?: () => void
  $wujie?: { props?: Record<string, any>; bus?: Record<string, any> }
}
```

3. **vite `build.outDir` 按项目布局调整**：示例假设 frontend 与后端模块同仓库相邻（`'../src/main/resources/ui'`）；独立仓库布局（根目录即后端模块）时同样适用，若采用聚合模块布局需改为指向实际 core 模块的 `src/main/resources/ui`。
4. **Element Plus 表格插槽类型**：`el-table` 插槽的 `row` 是 `DefaultRow`（非具体类型），`vue-tsc` strict 下把处理函数参数写 `any` 或对 `:data` 断言，避免 TS2322/TS2345。
