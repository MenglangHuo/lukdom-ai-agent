---
trigger: model_decision
description: "Apply when updating project documentation under docs/ (MEMORY.md, ROADMAP.md, ARCHITECTURE.md, DATABASE.md, SECURITY.md, DECISIONS.md, REVIEW.md, or AgentFlow/) after code or design changes."
---

# Documentation Synchronization Rules (`crm-ai-agent`)

## Truthfulness & Synchronization
- Documentation must reflect verified reality. Never describe unimplemented behavior as already active—clearly label planned vs. implemented components.
- Whenever a change modifies architecture, module boundaries, database schema, security controls, dependencies, or API contracts, update the affected docs in the same task:
  - `docs/MEMORY.md`: Current architecture, versions, completed modules, known bugs, pending tasks, lessons learned, and last updated date.
  - `docs/ROADMAP.md`: Accurate milestone statuses (`TODO`, `IN_PROGRESS`, `BLOCKED`, `REVIEW`, `COMPLETED`).
  - `docs/ARCHITECTURE.md`: Mermaid diagrams, package responsibilities, integration flows.
  - `docs/DATABASE.md`: ERD, table specs, indexes, `pgvector` config, migration history.
  - `docs/SECURITY.md`: Auth, RBAC, tenant isolation, approval policies, audit events.
  - `docs/DECISIONS.md`: Append new ADRs (never delete historical decisions; supersede explicitly).
  - `docs/REVIEW.md`: Record review findings, security issues, performance risks, and technical debt.

## Diagram & Formatting Standards
- Use valid Mermaid syntax (`flowchart`, `sequenceDiagram`, `stateDiagram-v2`, `erDiagram`). Quote labels containing parentheses or brackets.
- Never include real API keys, tokens, passwords, or customer PII in any documentation file.
- Keep `AGENTS.md` concise so it stays well within per-file context budgets.
