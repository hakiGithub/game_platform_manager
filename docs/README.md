# 项目文档

本目录按用途分层组织，所有文档按类别归入子目录。文档整理于 2026-12-30：已删除过时的历史归档、旧 UI 截图与旧原型文档。

## 目录结构

```
docs/
├── agents/                 # Agent 协作与流程规范（issue tracker、并行开发、skill 流程）
├── architecture/           # 架构文档
│   └── ARCHITECTURE.md
├── plugins.md              # 插件登记表（权威的"游戏 ↔ 插件"映射）
├── plugins-capability-matrix.md  # 插件能力与 SDK API 使用矩阵（plugins.md 的配套盘点）
├── plugin-development/     # 插件开发指南（唯一权威源：README + reference + examples）
├── api/                    # API 参考文档
│   └── api-doc.md
├── design/                 # 设计文档
│   ├── adr/                # 架构决策记录（ADR）
│   │   ├── README.md
│   │   ├── glossary.md
│   │   └── NNNN-*.md
│   ├── specs/              # ADR 配套的实施规格（如 API Token、插件商店）
│   ├── ui-design-spec.md   # UI/UE 设计规范
│   └── ui-theme-contract.md # 多主题 token 契约
├── screenshots/            # 当前 UI 截图（README 展示用）
└── README.md
```

## 文档分层说明

| 层级 | 目录 | 受众 | 说明 |
|------|------|------|------|
| 架构 | `architecture/` | 全体开发者 | 系统整体架构、模块划分、数据流 |
| 插件登记 | `plugins.md` | 全体开发者 | **哪些游戏有插件、插件仓库在哪、走哪条通信路线**。判断游戏有无插件以此表为准 |
| 插件能力盘点 | `plugins-capability-matrix.md` | 插件开发者 / SDK 维护者 | **每个插件做了什么、用了宿主 SDK 的哪些能力**。新增宿主能力、插件选型时参考 |
| 插件开发 | `plugin-development/` | 插件开发者 / AI Agent | PF4J + Wujie 插件开发唯一权威文档（原 `.trae/skills` 副本已删除） |
| API 参考 | `api/` | 前后端开发者 | REST API 端点、请求/响应格式 |
| 设计决策 | `design/adr/` | 架构维护者 | 具有长期影响的技术决策记录 |
| UI 设计 | `design/` | 前端开发者 | 界面设计规范、主题 token 契约与配套规格 |
| 截图 | `screenshots/` | README 读者 | 当前 Night Ops UI 截图（旧浅色 UI 截图集已删除） |
| 协作流程 | `agents/` | 维护者 / Agent | 本地 issue tracker、并行开发与 skill 使用规范 |

## 开发者入口

新加入项目的开发者请按以下顺序阅读：

1. [根目录 README.md](../README.md) — 项目总览与快速开始
2. [AGENTS.md](../AGENTS.md) — AI Agent 协作指南、工程约定
3. [架构文档](architecture/ARCHITECTURE.md) — 系统架构
4. [API 文档](api/api-doc.md) — 接口规范
5. [插件开发指南](plugin-development/README.md) — 如需开发插件

## 维护约定

- 新增功能时同步更新 `api/` 对应文档与 `frontend/e2e/` 用例
- 架构变更须新建 ADR 记录（参见 `design/adr/README.md` 写作约定）
- Bug 修复在 `frontend/e2e/` 中补充回归用例
- 实施计划完成后直接归档删除，不在主文档树保留（避免文档膨胀）
- UI 改版后同步更新 `screenshots/` 与 README 截图，删除过时截图
