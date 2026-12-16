---
name: implement-module
description: >-
  Repeatable 8-step engineering procedure for planning, implementing, verifying,
  reviewing, and documenting a new module or milestone inside crm-ai-agent.
  Use when starting a new project milestone or adding a cohesive module under com.bronx.ai.
---

# Implement Module Procedure (`crm-ai-agent`)

Follow this end-to-end procedure whenever implementing a module or milestone.

## 1. Context Load
1. Read `AGENTS.md`, `docs/MEMORY.md`, and `docs/ROADMAP.md`.
2. Read affected design docs (`docs/ARCHITECTURE.md`, `docs/DATABASE.md`, `docs/SECURITY.md`, `docs/DECISIONS.md`).
3. Inspect existing code in the target `com.bronx.ai.<module>` package and its collaborators.

## 2. Design & Plan (Before Editing)
Produce a concise implementation plan covering:
- **Objective & Acceptance Criteria** tied to `docs/ROADMAP.md`.
- **Package & Class Design**: DTO `record`s, services, repositories, configuration properties, and module boundaries (no cyclic dependencies).
- **Database Changes**: New Flyway migration(s) if needed (run the `database-migration` skill first when adding tables/indexes).
- **Security & Tenant Isolation**: How `company_id`, RBAC, prompt-injection framing, and audit logging are enforced.
- **Failure Modes & Tests**: Unit, slice, Testcontainers integration, negative security, and failure-injection tests.
- **Trade-offs & Risks**.

## 3. Incremental Implementation
1. Implement in thin vertical slices (migration → domain/persistence → service/policy → controller/tool → tests).
2. Keep controllers thin and services cohesive; never leak JPA entities or hold DB transactions across LLM/CRM HTTP calls.
3. Verify external dependency/API names against official Spring Boot `4.1.x` / Spring AI `2.0.x` docs before use.

## 4. Verification
Run and record actual command outputs:
```bash
mvn clean test
```
If integration tests or Docker services are touched:
```bash
mvn verify
```

## 5. Self-Review & Documentation Sync
1. Run the `code-review` skill checklist against all modified/added files.
2. Update `docs/MEMORY.md`, `docs/ROADMAP.md`, and any changed docs (`docs/ARCHITECTURE.md`, `docs/DATABASE.md`, `docs/SECURITY.md`, `docs/DECISIONS.md`, `docs/REVIEW.md`).
3. Present a structured report (implemented scope, files created/modified, actual test outputs, known limitations, next step) and wait for approval before moving to the next major milestone.
