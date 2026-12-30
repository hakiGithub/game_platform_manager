# 01 — 全量整理文档与仓库：清理过时文档、历史测试截图与 agent skill 目录，README 补充当前界面截图

**Status:** resolved
**Type:** task
**来源:** 用户 2026-12-30 直接要求

## 背景

仓库经历多轮 UI 改版（Night Ops 深色多主题、工作台/资源/服务/扩展/系统 信息架构）与文档体系调整后，残留大量过时、重复、无效内容：

- `docs/screenshots/` 仍是 2026-08 的旧浅色 UI 截图（53 张），与当前界面、README 页面路由均不一致。
- `.trae/skills/`、`.claude/skills/`、`.agents/skills/` 是 agent skill 副本；权威的插件开发文档已迁移到 `docs/plugin-development/`，这些副本与仓库文档重复且部分已被 `.gitignore` 忽略。
- `docs/archive/`、`docs/design/prototype-shots/`、旧主题原型与历史测试文档等历史过程产物长期堆积。
- 本地残留历史测试截图目录（`gui-test-screenshots/`、`regression_screenshots/`、`ui_*_screenshots/`、`test-results/` 等）与根目录测试脚本/日志/临时文件。
- 仓库文档中仍有大量指向 `.trae/skills/...` 的链接。

## 要做的事

1. **移除 agent skill 目录**：删除 `.trae/`、`.claude/`、`.agents/`（skills 与失效 worktree 残留）、`.workbuddy/`、`skills-lock.json`；同步修正 `AGENTS.md`、`backend/AGENTS.md`、`docs/` 中指向 `.trae/skills/...` 的链接，统一指向 `docs/plugin-development/README.md`。移除本地 Multica 技能，不再使用 Multica。
2. **审计并清理过时/无用文档**：删除旧 UI 截图、历史原型图、历史过程文档（归档计划/设计、过时测试文档等）；保留当前有效的架构、API、ADR、插件开发、插件登记、当前 UI 设计规范等文档，并修正其中的失效引用。
3. **README 补充当前界面截图**：新增“界面截图”章节，使用当前 Night Ops UI 截图（运行总览、实例服务、L4D2 插件仪表盘等），图片按规范命名入库到 `docs/screenshots/`。
4. **删除历史测试截图与本地测试产物**：清理 `gui-test-screenshots/`、`regression_screenshots/`、`ui_audit_screenshots/`、`ui_interactive_audit_screenshots/`、`ui_regression_screenshots/`、`test-results/`、根目录散落的测试脚本/日志/临时截图与临时目录。
5. **更新 `.gitignore`**：去掉已删除目录相关条目，保持忽略规则整洁，不再跟踪已移除的 agent 目录。
6. **全仓校验**：确认 tracked 文件中不再有指向已删除路径的引用，文档内相对链接可解析。

## 验收标准

- [x] `.trae/`、`.claude/`、`.agents/`、`.workbuddy/`、`skills-lock.json` 不再被 git 跟踪（必要时同时从工作区删除）。
- [x] 所有指向 `.trae/skills/...` 的文档链接已改到 `docs/plugin-development/README.md`，全仓无残留引用。
- [x] `docs/` 中过时/无用文档与旧 UI 截图已删除，保留文档中的失效链接已修复。
- [x] `README.md` 包含“界面截图”章节，展示当前 UI 截图，图片文件已入库且路径可解析。
- [x] 历史测试截图目录与根目录临时测试产物已从工作区删除，`.gitignore` 同步清理。
- [x] 变更提交到独立分支，工作区干净。

## Comments

### 2026-12-30 — 已实施（分支 `chore/docs-repo-cleanup`）

**移除 agent skill / IDE 残留**

- 删除并从 git 取消跟踪：`.trae/`（15 文件）、`.claude/skills/`（112 文件）、`.agents/skills/`（95 文件，含失效 worktree 残留）、`skills-lock.json`、`.workbuddy/`。
- 删除本地用户级 Multica 技能 `~/.agents/skills/multica`，后续不再使用 Multica。
- 删除被误跟踪的 `backend/.idea/`（`compiler.xml`、`workspace.xml`）。

**过时文档与截图清理（docs/）**

- 删除旧 UI 截图集 `docs/screenshots/01-login` ~ `11-error`（53 张，2026-08 浅色 UI）与旧索引。
- 删除 `docs/archive/`（历史设计 / 实现计划 / 早期缺陷归档）。
- 删除 `docs/design/prototype-shots/`（18 张旧原型图）、`theme-prototype.html`、`multi-theme-refactor-plan.md`。
- 删除 `docs/testing/`（旧 UI 测试文档、部署状态机旧用例、Midscene 调研）。
- 删除 `docs/api/host-ssh-credentials-and-dirty-data-PLUT-46.md`。
- 删除根目录 `设计规范/`（2026-03 V1.0 旧设计规范）、`issues.json`（v1.0 旧缺陷记录）。
- 保留：`docs/architecture/`、`docs/api/`、`docs/design/adr/`、`docs/design/specs/`、`ui-design-spec.md`、`ui-theme-contract.md`、`docs/plugin-development/`、`plugins.md`、`plugins-capability-matrix.md`、`docs/agents/`。

**本地历史测试产物清理（未跟踪）**

- 删除 `gui-test-screenshots/`、`regression_screenshots/`、`ui_audit_screenshots/`、`ui_interactive_audit_screenshots/`（762 文件 / 47MB）、`ui_regression_screenshots/`、`test-results/`。
- 删除根目录 `ui_audit.py`、`ui_regression.py`、`ui_interactive_audit.py`、`tmp_regression.py`、`tmp_regression2.py`、`instance_detail_config_tab.png`、`debug.log`、`hs_err_pid41232.log`、`__pycache__/`、`temp_jar_check/`、`.style-audit/`。
- 删除 `.scratch/tickets/desktop.png`、`mobile.png`。

**README 截图**

- 新增 `## 界面截图`：运行总览、实例服务（实例列表）、L4D2 插件仪表盘（当前 Night Ops UI）。
- 新增 `docs/screenshots/overview.png`、`instances.png`、`plugin-l4d2-dashboard.png` 与索引 `docs/screenshots/README.md`。

**引用与链接修复**

- 所有 `.trae/skills` 引用改到 `docs/plugin-development/README.md`（`AGENTS.md`、`backend/AGENTS.md`、`docs/api/api-doc.md`、`docs/plugins.md`、`docs/design/adr/glossary.md`）。
- ADR-0014 标记 Superseded；同步更新 ADR 索引与 glossary。
- `docs/README.md` 重写为当前目录结构；`docs/agents/skill-workflow-runbook.md` 移除 skills-lock / 副本同步说明。
- 修复 ADR-0001/0002/0019/0035、ARCHITECTURE、api-doc 中的失效相对链接；全量 Markdown 链接检查 0 失效。
- `.gitignore` 移除已删目录与旧审计产物条目。

**补充一致性修订（审计复核后）**

- ADR-0037（多主题与 token 契约）状态由 Proposed 改为 Accepted；ADR-0007 / ADR-0014 已标记 Superseded。
- 插件开发文档对齐 ADR-0037 / 主题 Token 契约：`docs/plugin-development/README.md` 第 10 条、`reference/frontend.md` §8、`reference/checklist.md` 改为「只消费 `var(--platform-*)` / `var(--el-*)`，不声明 token 副本、不 import Element Plus 暗色变量表」。
- `docs/plugin-development/CHANGELOG.md`：修正 SDK 坐标（`gpm-sdk-parent` / `gpm-api` / `gpm-plugin` / `gpm-sdk-bom`），新增 3.16.0 条目。
- `README.md` 页面路由表补 `/extensions/store`，`/system/audit` 更正为 `/system/accounts`（云盘账号）。
- `AGENTS.md` 插件数量改为「5 个（4 上线 + 1 开发中）」并补 `plugin-stardew` 行；`docs/agents/domain.md` 后端模块树更新；`docs/design/ui-theme-contract.md` 插件清单补 `plugin-stardew`。
- ADR-0020 / ADR-0022 的「术语见 CONTEXT.md」改为 `GLOSSARY.md`；`ARCHITECTURE.md`、`api-doc.md` 更新版本日期与覆盖范围说明；`ui-design-spec.md` 标注已废止的早期条款并指向现行规范。
- `examples/plugin-mygame/` 前端仍为 ADR-0007 写法，已在示例 README 与插件开发 README 中加注「新插件请按 ADR-0037 实现」。

**验证**

- `git grep` 确认 tracked 文件无指向已删除路径的活跃引用（仅历史 ADR/说明中保留的记述）。
- 全量 Markdown 相对链接检查：0 broken。
