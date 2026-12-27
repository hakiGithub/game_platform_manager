# 项目文档

本目录按开源项目标准分层组织，所有文档按用途归类到子目录。

## 目录结构

```
docs/
├── architecture/       # 架构文档（系统设计、模块职责、数据流）
│   └── ARCHITECTURE.md
├── plugins.md          # 插件登记表（权威的"游戏 ↔ 插件"映射）
├── plugins-capability-matrix.md  # 插件能力与 SDK API 使用矩阵（plugins.md 的配套盘点）
├── plugin-development/ # 插件开发指南（开源标准文档：README + reference + examples）
├── api/                # API 参考文档
│   └── api-doc.md
├── design/             # 设计文档
│   ├── adr/            # 架构决策记录（ADR）— 唯一保留的过程决策文档
│   │   ├── README.md
│   │   ├── glossary.md
│   │   └── 0001-plugin-menu-ownership.md
│   └── ui-design-spec.md  # UI/UE 设计规范
├── testing/            # 测试文档
│   ├── ui-testing/     # UI 测试策略、用例、E2E 清单
│   ├── deploy-task-status-machine-issues.md
│   └── deploy-task-status-machine-ui-test-cases.md
└── archive/            # 归档文档（历史过程文档，仅作溯源，核心文档不引用）
    ├── implementation-plans/  # 历史实现 / 续接计划（内部引用路径已失效）
    ├── design-specs/          # 历史设计 spec（2026-07-* 日期文档）
    ├── design-docker/         # 历史 Docker 模块设计（database/requirement/ui-design）
    └── issues-archive.json    # 早期缺陷跟踪记录（v1.0.0）
```

## 文档分层说明

| 层级 | 目录 | 受众 | 说明 |
|------|------|------|------|
| 架构 | `architecture/` | 全体开发者 | 系统整体架构、模块划分、数据流 |
| 插件登记 | `plugins.md` | 全体开发者 | **哪些游戏有插件、插件仓库在哪、走哪条通信路线**。判断游戏有无插件以此表为准 |
| 插件能力盘点 | `plugins-capability-matrix.md` | 插件开发者 / SDK 维护者 | **每个插件做了什么、用了宿主 SDK 的哪些能力**。新增宿主能力、插件选型时参考 |
| API 参考 | `api/` | 前后端开发者 | REST API 端点、请求/响应格式 |
| 设计决策 | `design/adr/` | 架构维护者 | 具有长期影响的技术决策记录（唯一保留的过程决策文档） |
| UI 设计 | `design/` | 前端开发者 | 界面设计规范与交互稿 |
| 历史设计 | `archive/design-specs/`、`archive/design-docker/` | 溯源 | 早期按日期命名的 spec 与 Docker 设计，已归档不纳入主文档树 |
| 测试 | `testing/` | QA / 开发者 | 测试策略、用例模板、验收清单 |
| 归档 | `archive/` | — | 历史实施计划，仅作参考 |

## 开发者入口

新加入项目的开发者请按以下顺序阅读：

1. [根目录 README.md](../README.md) — 项目总览与快速开始
2. [AGENTS.md](../AGENTS.md) — AI Agent 协作指南、工程约定
3. [架构文档](architecture/ARCHITECTURE.md) — 系统架构
4. [API 文档](api/api-doc.md) — 接口规范
5. [插件开发指南](plugin-development/README.md) — 如需开发插件

## 维护约定

- 新增功能时同步更新 `api/` 和 `testing/` 对应文档
- 架构变更须新建 ADR 记录（参见 `design/adr/README.md` 写作约定）
- Bug 修复在 `testing/ui-testing/07-e2e-checklist.md` 中补充回归用例
- 实施计划完成后直接归档删除，不在主文档树保留（避免文档膨胀）
