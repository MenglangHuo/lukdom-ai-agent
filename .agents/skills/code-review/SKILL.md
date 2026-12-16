---
name: code-review
description: >-
  Structured production readiness code review procedure for crm-ai-agent covering
  correctness, multi-tenant security, reliability, database performance, AI safety,
  and documentation alignment. Use before completing a milestone or reviewing changes.
---

# Production Code Review Procedure (`crm-ai-agent`)

Execute this review systematically against the current diff or target module.

## 1. Inspect Scope
Run `git status` and `git diff` (or inspect target files) to list every created, modified, and deleted file.

## 2. Review Checklist (Priority Order)

### A. Correctness & Edge Cases
- Are state transitions, null handling, validation constraints, and UTC timestamps exact?
- Are there race conditions, missing idempotency checks, or transactions held open across network/LLM calls?

### B. Security & Tenant Isolation
- Is `company_id` sourced exclusively from verified server-side `TenantContext` (never from LLM args or raw request body)?
- Does every DB query, `pgvector` search, Redis key, and CRM tool call enforce `company_id`?
- Are endpoints fail-closed, tools guarded by `ToolAuthorizationService`, and sensitive writes gated by human approval?
- Are untrusted RAG/CRM texts strictly framed as data (never concatenated into system instructions)?
- Are secrets, JWTs, API keys, and PII excluded from logs, errors, and git-tracked files?

### C. AI & Agent Reliability
- Are tool errors typed and handled gracefully without fabricating results?
- Are write operations verified via `VerificationService` before reporting `COMPLETED`?
- Are iteration, tool-call, retry, latency, and token budgets enforced?

### D. Database & Performance
- Are schema changes delivered via versioned Flyway migrations (never modifying applied migrations)?
- Do tenant queries have leading `company_id` indexes? Any N+1 JPA fetch issues?

### E. Maintainability & Standards
- Java 25 idioms (`record`s, constructor injection), zero forbidden dependencies (Lombok/MapStruct/LangChain4j), clean module boundaries, no duplicated logic.

### F. Tests & Documentation Sync
- Do unit, integration, and negative security tests actually run and pass?
- Do `docs/MEMORY.md`, `docs/ARCHITECTURE.md`, `docs/DATABASE.md`, `docs/SECURITY.md`, `docs/DECISIONS.md`, and `docs/ROADMAP.md` match the real code?

## 3. Record Findings
Classify findings by severity (`Critical`, `High`, `Medium`, `Low`, `Info`), log unresolved items in `docs/REVIEW.md` with unique IDs (`REV-XXX`), and fix `Critical`/`High` issues before marking a task `COMPLETED`.
