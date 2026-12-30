# Domain Docs

How the engineering skills should consume this repo's domain documentation when exploring the codebase.

## Before exploring, read these

- **`GLOSSARY.md`** at the repo root — the domain glossary (ubiquitous language).
- **`docs/design/adr/`** — read ADRs that touch the area you're about to work in. `docs/design/adr/README.md` is the index; `docs/design/adr/glossary.md` holds cross-ADR terms.

Note: this repo keeps ADRs in `docs/design/adr/`, not the default `docs/adr/`.

If any of these files don't exist, **proceed silently**. Don't flag their absence; don't suggest creating them upfront. The `/domain-modeling` skill (reached via `/grill-with-docs` and `/improve-codebase-architecture`) creates them lazily when terms or decisions actually get resolved.

## File structure

Single-context repo:

```
/
├── GLOSSARY.md
├── docs/design/adr/
│   ├── 0001-plugin-menu-ownership.md
│   ├── ...
│   ├── README.md
│   └── glossary.md
├── backend/                           # Spring Boot 多模块 (api/core/plugin/sdk/plugin-template；游戏插件在独立仓库)
└── frontend/                          # 主前端 + 插件微前端
```

Legacy `CONTEXT.md` is a compatibility pointer to `GLOSSARY.md`. Multi-context layout (`GLOSSARY-MAP.md` at the root) is not used in this repo.

## Use the glossary's vocabulary

When your output names a domain concept (in an issue title, a refactor proposal, a hypothesis, a test name), use the term as defined in `GLOSSARY.md`. Don't drift to synonyms the glossary explicitly avoids.

If the concept you need isn't in the glossary yet, that's a signal — either you're inventing language the project doesn't use (reconsider) or there's a real gap (note it for `/domain-modeling`).

## Flag ADR conflicts

If your output contradicts an existing ADR, surface it explicitly rather than silently overriding:

> _Contradicts ADR-0007 (event-sourced orders) — but worth reopening because…_
