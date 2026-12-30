# 主题 Token 契约（插件面向）

> **读者**：开发 GamePlatform 插件前端的人。
> **本文回答**："我能用什么变量、用哪个名字、什么时候会坏"。
> **本文不回答**："为什么这样设计" —— 见 [ADR-0037](adr/0037-multi-theme-token-contract.md)。

契约版本：`v1`（2026-12-02，随 ADR-0037 生效）

---

## 01 三条硬规则

| # | 规则 | 违反后果 |
|---|------|----------|
| R1 | **只消费 `var(--platform-*)` 与 `var(--el-*)`，禁止硬编码色值。** 不得出现 `#rrggbb`、`rgb()`、`rgba()`、颜色名。 | 主题切换时该处不随之变化，形成花脸死角。 |
| R2 | **禁止声明 token 副本。** 插件样式表中不得出现 `:root { --platform-*: ... }`。 | Wujie 会把 `:root` 改写为 `:host`，副本**覆盖**宿主值 —— 宿主改主题后插件页静默不变（ADR-0037 实测）。 |
| R3 | **禁止 import Element Plus 暗色变量表。** 不得 `import 'element-plus/theme-chalk/dark/css-vars.css'`，不得 `document.documentElement.classList.add('dark')`。 | 子应用内层 `<html class="dark">` 携带的 `--el-*` 比继承值更近，宿主切浅色后插件页仍是暗色。 |

### 为什么 R2 不是"建议"而是"禁止"

自定义属性是**继承属性**，能穿透 shadow 边界。宿主 `:root` 上的 token 会自然流进插件的 shadow tree，无需任何注入或复制。

Wujie（`1.0.29`）在注入子应用样式前会执行 `:root` → `:host` 改写：

```js
// node_modules/wujie/esm/shadow.js:21-22
var cssSelectorMap = { ":root": ":host" };
```

`:host` 匹配 `<wujie-app>` 宿主元素，比宿主 `:root` 离内容更近，因此**同名的插件副本总是赢**。这不会报错，只会让插件页永久停留在旧配色。

---

## 02 主题标识

宿主在 `<html>` 上设置 `data-theme`，取值为**三个预设之一**：

| `data-theme` | 展示名 | 定位 |
|---|---|---|
| `dark` | Night Operations | 默认。海军蓝表面、青色主色、柔和阴影 |
| `light` | Daylight | 浅色运维，白底高可读 |
| `contrast` | Graphite | 近纯黑、等宽字体、无阴影（改用 1px 边框分层），长时盯日志 |

另有两个正交旋钮通过 `data-*` 暴露：

| 属性 | 取值 | 影响 |
|---|---|---|
| `data-density` | `comfortable`（默认）/ `compact` | 卡片内距、表格单元格内距、表单项间距 |
| `data-radius` | `rounded`（默认）/ `crisp` | 卡片/弹窗/标签圆角 |

**插件不应读取这些属性做条件判断。** 只要按 R1 使用变量，三套主题 × 两档密度 × 两档边角会通过变量自然生效，插件侧零代码。

若插件确实需要感知（例如图表库需要具体色值），读 `document.documentElement.dataset.theme`，并在 `data-theme` 变化时通过 `MutationObserver` 重算。

---

## 03 Token 清单

全部 token 以 `--platform-` 前缀。**表内为契约字段，可依赖；未列出的不构成契约。**

### 3.1 表面色阶（分层用）

| Token | 用途 |
|---|---|
| `--platform-surface-0` | 最底层（页面背景、终端底） |
| `--platform-surface-1` | 卡片 / 面板默认底 |
| `--platform-surface-2` | 悬浮层（弹窗、下拉、popover） |
| `--platform-surface-3` | 强调块 / 选中态底 |
| `--platform-topbar` | 顶栏 |
| `--platform-sidebar` | 侧边栏底 |
| `--platform-sidebar-active` | 侧边栏选中项底 |
| `--platform-line` | 分隔线 / 边框 |
| `--platform-bg-hover` | 行/项 hover 底（半透明） |
| `--platform-bg-error-row` | 异常行整行底色（半透明） |

### 3.2 文字色

| Token | 用途 |
|---|---|
| `--platform-text-primary` | 正文主色 |
| `--platform-text-regular` | 次级正文 |
| `--platform-text-secondary` | 辅助说明 |
| `--platform-text-muted` | 占位符 / 禁用 |

### 3.3 语义色

| Token | 用途 |
|---|---|
| `--platform-cyan` | 品牌主色 |
| `--platform-green` | 成功 / 运行中 |
| `--platform-amber` | 警告 / 部署中 |
| `--platform-red` | 危险 / 异常 |

> **色相在三套主题间不变，只调明度。** 状态色不得自行派生新色相。

### 3.4 状态语义（与实例状态机绑定）

| Token | 映射 |
|---|---|
| `--platform-status-running` | 运行中 |
| `--platform-status-stopped` | 已停止 |
| `--platform-status-error` | 异常 |
| `--platform-status-deploying` | 部署中 |

### 3.5 间距

`--platform-spacing-unit`（基准 8px）、`-xs`(4) `-sm`(8) `-md`(16) `-lg`(24) `-xl`(32)、`--platform-card-padding`、`--platform-table-cell-padding`、`--platform-form-item-gap`、`--platform-button-gap`。

> 间距 token **受密度旋钮影响**。硬编码像素会让紧凑模式在插件页失效。

### 3.6 字体

`--platform-font-size-xs`(12) `-sm`(13) `-base`(14) `-md`(16) `-lg`(18) `-xl`(22)、`--platform-font-weight-normal/medium/bold`、`--platform-line-height-tight/base/loose`。

> `contrast` 主题会把正文字体族切到等宽。插件若硬编码 `font-family` 会破坏该主题的一致性 —— 用 `--el-font-family`。

### 3.7 形状与层级

`--platform-card-radius`、`--platform-modal-radius`、`--platform-tag-radius`、`--platform-card-shadow`、`--platform-card-shadow-hover`、`--platform-dropdown-shadow`。

> `crisp` 边角旋钮与 `contrast` 主题会改变这些值（含把阴影降为 1px 边框）。**不要在此之上再写死 box-shadow。**

---

## 04 必须保留自有覆盖的部分

R2 禁止的是**声明 token 副本**，不是禁止一切本地样式。以下插件必须自持：

- **`.el-*` 组件覆盖规则。** 普通 CSS 选择器**不穿透 shadow 边界**，只有自定义属性能继承。宿主 `index.scss` 里的 132 条 `.el-*` 皮肤对插件页完全无效，插件需要自己的那份。
- **xterm / canvas / 图表配色。** 这些渲染器不解析 CSS 变量，必须在 JS 侧持有具体色值。做法：以 `getComputedStyle(document.documentElement).getPropertyValue('--platform-cyan')` 从继承值读出，而非硬编码；并在主题变化时重算。参考 `frontend/src/utils/terminalTheme.js` 的改造方向（ADR-0007 第 3 条仍有效：该文件在插件侧保留独立副本）。

---

## 05 插件接入检查表

新插件起步或迁移时逐项确认：

- [ ] `src/styles/variables.scss` 中的 `:root` token 块已删除（或移入 dev-only 条件分支）
- [ ] 样式表中无 `#rrggbb` / `rgba(` 字面量（`contrast` 与 `light` 下必须仍正确）
- [ ] 未 import `element-plus/theme-chalk/dark/css-vars.css`
- [ ] 未调用 `document.documentElement.classList.add('dark')`
- [ ] 间距使用 `--platform-spacing-*` / `--platform-card-padding`，未硬编码 px
- [ ] 字体族使用 `--el-font-family`
- [ ] 保留自有 `.el-*` 覆盖，且其中颜色已改为 `var(--platform-*)`
- [ ] dev 模式下（`detectMode() !== 'wujie'`）自带 dev-tokens 兜底，生产路径不加载
- [ ] 在 Wujie 嵌入模式下切换宿主三套主题，插件页颜色跟随变化

最后一项的验证方式（宿主页面 devtools）：

```js
const sr = document.querySelector('wujie-app').shadowRoot;
const el = sr.querySelector('#app *') || sr.querySelector('body');
const host = getComputedStyle(document.documentElement);
const child = getComputedStyle(el);
[
  host.getPropertyValue('--platform-cyan'),
  child.getPropertyValue('--platform-cyan'), // 两者必须相等
].join(' === ');
```

---

## 06 变更策略

- **新增 token**：向后兼容，随时可加。
- **重命名 / 删除 token**：属破坏性变更，需同时改宿主、五个插件前端（`plugin-l4d2`、`plugin-dst`、`plugin-dnf-tw`、`plugin-7dtd`、`plugin-stardew`），并在本文件登记。当前无自动化机制保证同步，靠本契约 + E2E 兜底。
- **契约版本**：破坏性变更时递增本文顶部版本号，并在 ADR-0037 中追加说明。
