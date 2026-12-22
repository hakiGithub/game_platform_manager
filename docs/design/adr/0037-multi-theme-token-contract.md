# ADR-0037: 多主题与 token 契约（CSS 变量为唯一事实源）

| 字段 | 值 |
|------|----|
| 状态 | Proposed |
| 日期 | 2026-12-02 |
| 决策者 | User（grill-with-docs session） |
| 关联 | [ADR-0007](0007-plugin-frontend-nightops-token-isolation.md)（被本 ADR 部分取代）、[ADR-0002](0002-main-app-plugin-scope-isolation.md)（范围隔离）、[ADR-0003](0003-deprecate-plugin-l4d2-standalone.md)（Wujie 为唯一生产模式） |
| Supersedes | ADR-0007 第 1 条（暗色单主题）、第 2 条（token 复制而非共享）。第 3 条（`terminalTheme.js` 等小体量工具复制）继续有效。 |

## 背景（Context）

主应用前端在 Night Operations redesign 后停在**暗色单主题**：`frontend/src/styles/variables.scss` 定义 147 条 `:root` 声明，`frontend/src/styles/index.scss` 用 15 条 `:root !important` 覆盖强行把 Element Plus 拉成暗色。`frontend/src/stores/app.js` 里有 `theme` 状态和 `setTheme()`，但 `data-theme` 属性**没有任何样式表消费**（`grep data-theme *.scss|*.css|*.vue` → 0 命中），是一次未完成的实现。

`docs/design/ui-design-spec.md` 原文 §2.2（本 ADR 已重写该节）曾承诺「浅色运维主题（默认）+ 深色低疲劳主题」两套，并要求主色 100% 对齐 Element Plus 原生 `#409EFF`、禁止修改基础组件样式。这两条与实际代码全部不符（实际主色 `#27b5f3`，且对 EP 做了整体重肤）。规范与实现已经分叉，谁都不是事实源。

本次盘点（2026-12-02）发现四个结构性障碍：

1. **token 被复制 89 份。** `frontend/vite.config.js:76` 把 `variables.scss` 作为 `additionalData` 注入每个 SCSS 单元，导致其 147 条 `:root` 声明被逐单元重复 emit —— `frontend/dist/assets/*.css` 中存在 25 个 chunk / 89 份 `--platform-surface-1`。
2. **浅色主题在物理上无法实现。** 主应用从不 `import 'element-plus/theme-chalk/dark/css-vars.css'`、从不高 `html.dark`；暗色是靠 `index.scss:497-513` 的 15 条 `:root !important` 硬覆盖出来的。4 个插件前端**反而都** import 了官方 dark css-vars —— 宿主与子应用用了两套不同的暗色机制。
3. **硬编码色是主要债务。** 36 个 `.vue` 中 **0 个**使用 SCSS `$--` 变量（编译期变量未泄漏到页面层），但存在 **165 处十六进制 + 352 处 `rgba()`**；`views/instance/detail.vue`（42+60）与 `views/plugin/index.vue`（40+55）两页即占约 40%。
4. **插件 token 副本在静默覆盖宿主。** 详见下节实测。

### 关键实测：ADR-0007 的技术前提被证伪

ADR-0007 的核心论证是「Wujie 隔离：微前端（shadow DOM）下宿主的 CSS 变量不会穿透进子应用，插件必须自带 token——运行时继承不可行」。该前提不成立：

- CSS 自定义属性是**继承属性**，继承不受 shadow 边界阻断。宿主 `:root{--platform-cyan:#27b5f3}` 在 shadow tree 内元素上可正常解析。
- `wujie@1.0.29` 中不存在任何隔离手段：`node_modules/wujie/esm/` 全模块 `all: initial` / `contain: style` / `contain: layout` 命中数为 **0**。

同时，插件副本的工作机制也与 ADR 描述的不同。它之所以生效，不是因为「自带 token」，而是因为 Wujie 把 `:root` 改写成了 `:host`：

```js
// frontend/node_modules/wujie/esm/shadow.js:21-22
var cssSelectorMap = { ":root": ":host" };
// shadow.js:397  getPatchStyleElements()
var rootStyleReg = /:root/g;
// :408
return cssSelectorMap[match];
```

改写后的规则被注入 shadow root（`sandbox.js:583`），`:host` 匹配 `<wujie-app>` 宿主元素，在树上比宿主 `:root` 更靠近内容，因此**胜过**宿主同名 token。

实测后果（`wujie@1.0.29` + Chromium，宿主 `--platform-cyan:#27b5f3` + 插件副本 `#ff0000` → 子元素解析为 `#ff0000`）：**修改宿主主题色不会传到插件页，且无任何报错。** 这是单一事实源被破坏导致的静默故障，而非 ADR 所担心的隔离不足。

复现方式（在有插件挂载的页面上，devtools 控制台粘贴）：

```js
const app = document.querySelector('wujie-app');
const sr = app.shadowRoot;
const el = sr.querySelector('#app *') || sr.querySelector('body');
const cs = getComputedStyle(el);
[
  getComputedStyle(document.documentElement).getPropertyValue('--platform-cyan'), // 宿主值
  cs.getPropertyValue('--platform-cyan'),                                          // 子应用实际值
  [...sr.querySelectorAll('style')].some(s => s.textContent.includes(':host')),     // true = 有改写副本
];
```

## 决策（Decision）

1. **主题为多套且支持运行时切换。** 提供三套主题预设：`dark`（Night Operations，现状）、`light`（Daylight，补齐规范承诺）、`contrast`（Graphite，近纯黑 + 等宽字体 + 无阴影）。主题以 `data-theme` 属性值标识，`data-theme` 只承载主题预设，不承载亮暗模式。

2. **CSS 变量为 token 的唯一事实源。** 147 条 `:root` 声明从 `variables.scss` 剥离为独立样式文件，仅在 `frontend/src/main.js` import 一次；`variables.scss` 退化为两类内容：`map.get` 形式的兼容别名（供 `@media`/mixin 等 CSS 变量无法覆盖的场景）、以及 `vite.config.js:76` 的 `additionalData` 注入不再重复声明 token。页面与组件一律消费 `var(--platform-*)` / `var(--el-*)`。

3. **暗色改用 Element Plus 官方机制。** 删除 `index.scss:497-513` 的 15 条 `:root !important`，改为 `html.dark` + `element-plus/theme-chalk/dark/css-vars.css`；主题差异全部由 `[data-theme="..."]` 作用域内的变量赋值表达。`index.scss` 中对 `.el-*` 的 132 条结构/视觉覆盖予以保留（它们是皮肤本体），但其中 48 处编译期 `$--*` 引用改为主线变量。

4. **插件 token 走继承，副本降级为 dev-only。** 生产路径（Wujie 模式）下插件不声明 token 副本，完全继承宿主 `:root`；插件删除 `import 'element-plus/theme-chalk/dark/css-vars.css'` 与 `document.documentElement.classList.add('dark')`。副本仅在 dev 模式（`detectMode() !== 'wujie'`，Vite 直跑在 `/`，无 `:root`→`:host` 改写）下条件加载。**插件必须保留自身的 `.el-*` 覆盖规则**（普通选择器不穿透 shadow 边界，只有自定义属性能继承），但须全量 retokenize 为 `var(--platform-*)`。

5. **风格拆为正交旋钮。** 六个旋钮：色板、密度、边角、边框、字体、动效强度。其中仅三个暴露给用户——主题（色板，3 档）、密度（舒适/紧凑，2 档）、边角（圆润/利落，2 档）；其余由主题预设整体决定。不做交互范式分叉（附表结构与操作路径不因主题而变）。

6. **对外发布 token 契约。** 新建 `docs/design/ui-theme-contract.md`，作为插件开发者唯一需要阅读的规范，明列 token 清单、`data-theme` 取值、以及「插件只消费 `var(--platform-*)`」的硬规则。ADR 记录"为什么"，契约文档记录"是什么"，两者不合并。

## 理由（Rationale）

- **单一事实源是换主题的前置条件。** 只要存在第二份可覆盖宿主的 token 副本，主题切换就必然对插件失效；只要 token 存在 89 份重复 emit，任何变量调整都会被放大成构建产物体积与不可控的层叠顺序问题。这两条不先解决，其余工作都建在流沙上。
- **继承优于注入。** 曾考虑由宿主经 Wujie `css` prop 把 token 注入子应用 shadow root。实测证明无必要：自定义属性天然继承。注入方案还需与子应用自身的 `:host` 规则比拼插入顺序与特异性，是纯粹增加复杂度的方案。删除副本是更短路径。
- **色相锁定、仅调明度。** 状态色（运行中绿/异常红/部署中黄）是「颜色+图标+文字」三重标识的核心。若跨主题漂移色相，用户肌肉记忆失效。直接复用深色语义色在浅色下不达 AA（实测 `#27b5f3` 在 `#ffffff` 上 2.34:1、`#52cf82` 3.53、`#f2b84b` 3.35），故浅色主题取同色相压暗值，并以最苛刻底色 `#eef1f5` 校验：主色 `#19739b` 4.67、绿 `#30794c` 4.67、黄 `#87662a` 4.68、红 `#b24a4e` 4.65，全部达 AA。深色与高对比主题同样实测达标（见 `ui-design-spec.md` §2.2.3）。
- **不建像素基线。** `toHaveScreenshot` 对字体渲染与抗锯齿极敏感，跨机器必挂，维护成本超过收益。改用「硬编码色守门脚本 + 三主题渲染/对比度 E2E」，前者是唯一能阻止债务反弹的机制。
- **不推翻 ADR-0007 的第 3 条。** `terminalTheme.js` 这类工具在插件侧仍需独立副本：xterm 渲染器不解析 CSS 变量，必须在 JS 侧持有具体色值，且该文件随插件独立构建分发。

## 后果（Consequences）

- 正面：三套主题可在运行时切换；token 单一事实源；构建产物不再有 89 份重复声明；插件页跟随宿主主题；规范文档与实现重新对齐。
- 正面：`views/instance/detail.vue` 等重灾页的硬编码色被清理后，后续任何视觉调整成本大幅下降。
- 负面：**页面层存在 165 处十六进制 + 352 处 `rgba()` 需要 retokenize**，其中两页占约 40%。这是本次最大工作量，且必须分批验收（见实施计划）。
- 负面：插件样式从此强依赖宿主 token 契约。宿主若删改 `--platform-*` 名称，所有插件同步失效——需靠契约文档与 E2E 兜底。
- 负面：`docs/design/ui-design-spec.md` 中「主色 100% 对齐 Element Plus 原生 `#409EFF`」「禁止私自修改基础组件样式」两条强制规则与本 ADR 冲突，需同步修订该文档（见验证）。
- 中性：`--platform-bg` 在 `views/login/index.vue:192`、`views/error/404.vue:45` 被引用但全仓库未声明（当前 resolve 为 `transparent`），本次一并补齐。

## 验证

- **M1 验收**：三套主题在 dashboard / instance 列表 / host 列表 / task 列表四页可实时切换且无花脸；`frontend/dist/assets/*.css` 中 `--platform-surface-1` 出现次数 ≤ 各 chunk 1 份；`grep ':root !important' index.scss` 为 0；刷新页面无主题闪烁。
- **硬编码色守门**：脚本对 `frontend/src/**/*.vue` 与 `**/*.js` 检测 `#rrggbb` / `rgba(`，存量列白名单并只允许递减；新增命中即失败。
- **E2E**：三套主题下各五个高频页渲染无异常 + 关键文字对比度 ≥ WCAG AA（4.5:1）。
- **回归保护**：`frontend/e2e/main-app/plugins/sidebar-selection.spec.js:41-66` 的三条 computed-style 断言（祖先标题无色值漂移、无 `background-image`、无 `box-shadow`）在三套主题下均须通过，即新主题**不得**给菜单祖先标题添加背景图或阴影。
- **插件验证**：Wujie 嵌入模式下，切换宿主主题后插件页颜色随之变化（用上文 devtools 片段断言子应用解析值等于宿主值）。
- **文档**：`docs/design/ui-design-spec.md` 的 2.2 节按本 ADR 改写；`GLOSSARY.md` 新增主题相关术语；`docs/design/adr/README.md` 索引更新。
