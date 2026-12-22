# 多主题重构实施计划（ADR-0037）

> 配套文档：[ADR-0037](adr/0037-multi-theme-token-contract.md)（决策）、[主题 Token 契约](ui-theme-contract.md)（插件面向）
> 建立日期：2026-12-02

---

## 0. 债务基线（2026-12-02 实测，作为验收起点）

| 指标 | 当前值 | 出处 |
|---|---|---|
| `:root` token 声明数 | 147 | `frontend/src/styles/variables.scss:139-291` |
| token 重复 emit | 25 chunk / 89 份 `--platform-surface-1` | `frontend/vite.config.js:76` 的 `additionalData` 注入 |
| `:root !important` 覆盖 | 15 条（5 条为硬编码暗色字面量） | `frontend/src/styles/index.scss:497-513` |
| `.el-*` 覆盖声明 | 132 条 / 64 处选择器 | `index.scss:176-474` |
| 页面层硬编码十六进制 | 165 处 | 36 个 `.vue` |
| 页面层 `rgba()` | 352 处 | 同上 |
| 使用 SCSS `$--` 的 `.vue` | **0 个** | 编译期变量未泄漏到页面层 |
| 未声明但被引用的 token | 2 个：`--platform-bg`、`--platform-bg-page` | `login/index.vue:192`、`404.vue:45`、`index.scss:504` |
| 插件 token 副本 | 5 份（宿主 + 4 插件），且已分歧（147 vs 131 条） | 各 `styles/variables.scss` |
| 视觉回归自动化 | **0**（`ui_audit.py` 零断言） | 见 ADR-0037 理由节 |

---

## 1. 里程碑

### M1 — 框架层 + 四页（可截图验收）

**目标**：三套主题真的能切，且你一票否决点在这里。

| # | 任务 | 触及文件 | 验收 |
|---|---|---|---|
| 1.1 | 剥离 147 条 `:root` 为 `styles/tokens.css`，`main.js` 单次 import；`variables.scss` 退化为 `@use "sass:map"` 兼容别名 | `styles/variables.scss`、`styles/tokens.css`(新)、`main.js`、`vite.config.js:76` | `dist/assets/*.css` 中 `--platform-surface-1` ≤ 每 chunk 1 份 |
| 1.2 | 拆 15 条 `:root !important`，改 `html.dark` + `element-plus/theme-chalk/dark/css-vars.css` | `styles/index.scss`、`main.js` | `grep ':root !important' index.scss` → 0 |
| 1.3 | 三套主题变量层：`[data-theme="dark\|light\|contrast"]` × `[data-density]` × `[data-radius]` | `styles/tokens.css` | 三套色板齐备，12 种组合由变量组合生成 |
| 1.4 | `index.scss` 中 48 处编译期 `$--*` 改为运行时 `var()` | `styles/index.scss` | `grep -c '\$--' index.scss` → 0 |
| 1.5 | 补齐 `--platform-bg`、`--platform-bg-page` 声明 | `styles/tokens.css` | 两处引用不再是 `transparent` |
| 1.6 | store：`theme`/`density`/`radius` 三态 + `localStorage` + 写 `data-*` | `stores/app.js` | 刷新后保持 |
| 1.7 | `index.html` 内联防闪脚本（CSS 加载前设 `data-theme`） | `index.html` | 硬刷新无主题闪烁 |
| 1.8 | Header 右上角主题切换图标（亮/暗/高对比循环或下拉） | `layouts/Header.vue` | 1 次点击切换 |
| 1.9 | 设置页新增「外观」tab：主题三选一 + 密度 + 边角，实时预览 | `views/system/settings.vue` | 改动即时生效 |
| 1.10 | 四页硬编码色清零：`dashboard`、`instance/index`、`host/index`、`task/index`（合计约 7 处 hex + 41 处 rgba） | 4 个 `.vue` | 三主题下无残留色块 |
| 1.11 | 硬编码色守门脚本（存量白名单只减不增） | `scripts/check-hardcoded-colors.mjs`(新)、`package.json` | 新增命中即 CI 失败 |

**M1 出口标准**：四页 × 三主题 × 两密度 × 两边角截图人工过目；守门脚本绿；E2E 冒烟绿。

---

### M2 — 重灾页 + 插件（可截图验收）

**目标**：吃掉约 70% 的剩余债务，并让插件真正跟随主题。

| # | 任务 | 触及文件 | 验收 |
|---|---|---|---|
| 2.1 | `instance/detail.vue` retokenize（42 hex + 60 rgba，含 VS Code 配色块 `#1e1e1e` 等） | `views/instance/detail.vue` | 三主题无残留 |
| 2.2 | `plugin/index.vue` retokenize（40 hex + 55 rgba，含自有渐变壳 `rgba(8,20,32,.98)`） | `views/plugin/index.vue` | 同上 |
| 2.3 | `game/index.vue`（3 个 `<style>` 块，6 hex + 36 rgba）、`Steam302Panel.vue`（22 hex + 10 rgba） | 2 个 `.vue` | 同上 |
| 2.4 | `ContainerExecTerminal.vue` 全程 token 化（当前 0 个 `var()`，VS Code 硬色） | `components/docker/ContainerExecTerminal.vue` | 同上 |
| 2.5 | `terminalTheme.js` 按主题重算 palette（xterm 不解析 CSS 变量） | `utils/terminalTheme.js` + 3 处调用点 | 切主题后终端配色跟随，`MutationObserver` 或 `watch` |
| 2.6 | 插件 token 副本降级 dev-only：删 `:root` 块，dev 模式条件加载 | `plugin-l4d2/frontend/src/styles/variables.scss`、`main.ts` | 生产路径无第二份 token |
| 2.7 | 插件删 `element-plus/theme-chalk/dark/css-vars.css` 与 `classList.add('dark')` | `plugin-l4d2/frontend/src/main.ts:6-7,16` | 宿主切浅色后插件跟随 |
| 2.8 | 插件 `.el-*` 覆盖（66 处）retokenize：结构留、颜色改 `var()` | `plugin-l4d2/frontend/src/styles/index.scss` | 三主题下插件页无花脸 |
| 2.9 | 插件 159 处硬编码色清零 | `plugin-l4d2/frontend/src/**/*.vue` | 守门脚本对插件目录同样为绿 |

**M2 出口标准**：宿主切三主题，插件页颜色跟随（用契约文档 §05 的 devtools 片段断言宿主值 === 子应用值）；守门白名单缩减至 ≤ 20 处。

---

### M3 — 收尾（可选）

| # | 任务 |
|---|---|
| 3.1 | 其余 14 个 view 硬编码色清零（`host/detail`、`task/detail`、`docker/*`、`system/settings`、`layouts/*` 等，约 20 hex + 130 rgba） |
| 3.2 | 命令面板加「切换主题 / 切换密度」命令（`Header.vue` 的 `groups` 数据源） |
| 3.3 | 后端账号级主题偏好同步（localStorage 首屏 + 登录后覆盖） |
| 3.4 | 三个外部插件仓（`plugin-dst`、`plugin-dnf-tw`、`plugin-7dtd`）按契约迁移 |

---

## 2. 依赖与顺序

```
1.1 token 剥离 ──┬─> 1.3 三套主题变量 ──> 1.6 store ──> 1.7 防闪 ──> 1.8/1.9 入口
                └─> 1.2 拆 !important
1.4 $-- 清零 ─────> 1.10 四页清零 ──> 1.11 守门脚本
                                      ↓
                              2.1~2.5 重灾页
                                      ↓
                        2.6~2.9 插件（依赖契约先定稿）
```

**硬阻塞**：2.6–2.9 **必须**在 1.3 三套变量冻结之后，否则插件要对着一份还在变的契约改两遍。

---

## 3. 已知风险

| 风险 | 触发条件 | 缓解 |
|---|---|---|
| 浅色主题下状态色对比度不足 | 直接复用深色语义色（实测 `#52cf82` 仅 3.53:1、`#f2b84b` 3.35:1） | 取同色相压暗值（已实测确认全部 ≥4.65:1 并写入规范 §2.2.3），E2E 断 AA |
| 插件页在宿主切浅色后仍暗 | 漏删 `dark/css-vars.css` 或 `:root` 副本 | 契约 §05 检查表 + 2.9 守门 |
| `contrast` 主题破坏布局 | 无阴影后层次丢失、等宽字体宽度撑破列 | 用 1px 边框替代阴影；对固定宽列做溢出检查 |
| 89 份重复导致层叠顺序不可控 | 1.1 未彻底 | 1.1 验收硬性卡 `--platform-surface-1` 计数 |
| `sidebar-selection.spec.js` 三条断言挂 | 新主题给菜单祖先加背景图/阴影 | 规范 §2.2 已禁止；M1 出口必须跑该 spec |
| 守门脚本误伤 | 白名单外的合法新色 | 白名单只减不增；确需新增走契约 §06 变更流程 |

---

## 4. 本轮已交付

- `docs/design/adr/0037-multi-theme-token-contract.md` — 决策记录 + ADR-0007 前提证伪的实测与复现
- `docs/design/ui-theme-contract.md` — 插件面向的 token 契约（R1–R3 硬规则 + 全量 token 清单 + 接入检查表）
- `docs/design/adr/0007-...md` — 加 supersede 状态与追记
- `docs/design/adr/README.md` — 索引更新
- `docs/design/ui-design-spec.md` §2.2 — 重写为三主题 + 六旋钮 + token 化接地规则
- `GLOSSARY.md` — 新增「UI 主题领域」4 词条：主题 / 主题预设 / 风格旋钮 / 密度
- `docs/design/theme-prototype.html` — 三套主题实时切换原型（选型看板）

**未交付**：M1–M3 的任何代码改动。按既定约定，原型过目后再进入全量重构。
