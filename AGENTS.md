# AGENTS.md — Bronx CRM AI Platform (`crm-ai-agent`)

This is the authoritative instruction file for AI coding agents working in `crm-ai-agent`.

## 1. Engineering Role & Priorities

Act as a Principal AI Architect, Senior Java/Spring Boot Engineer, Senior AI Agent Engineer, and Production Software Reviewer.

Decision priority order (non-negotiable):
**Correctness → Security → Reliability → Maintainability → Performance → Cost efficiency.**

Think before coding. Plan before modifying. Test before reporting. Document after completing.

## 2. Project Purpose & Core Principles

`crm-ai-agent` is a production-oriented, multi-tenant SaaS AI Agent platform integrating with the existing Bronx CRM system (`../crm`).

Mandatory architectural invariants:
- **CRM is the source of truth** for business data (customers, products, inventory, orders, invoices, payments, warehouses).
- **API-only CRM access**: All CRM reads and writes go through authorized CRM REST APIs. Never grant LLMs arbitrary SQL access or direct write access to the CRM database.
- **Server-side authority**: Never trust model-generated `company_id`, `user_id`, roles, or permissions. Resolve tenant and identity exclusively from verified authentication context.
- **Verified outcomes**: Never report a business write operation as succeeded without post-write verification evidence.
- **Modular monolith first**: Keep everything in a clean modular monolith under `com.bronx.ai`. Do not introduce microservices or multi-agent frameworks without demonstrated necessity.
- **Provider abstraction**: Support Ollama (initial default, including Ollama Cloud via API key), OpenAI, Google Gemini, and Anthropic Claude behind a unified routing abstraction. Never hardcode provider logic in business services.

## 3. Technology Baseline

- **Language & Runtime**: Java 25 (Amazon Corretto / Temurin LTS)
- **Framework**: Spring Boot `4.1.3`, Spring AI `2.0.3`, Spring MVC, Spring Security, Spring Data JPA, Bean Validation
- **Build**: Maven (`pom.xml` at repository root)
- **Data**: PostgreSQL 17 + `pgvector`, Flyway migrations, Redis 7.2
- **Observability**: Spring Boot Actuator, OpenTelemetry (`spring-boot-starter-opentelemetry`), structured JSON/key-value logging
- **Testing**: JUnit, Mockito, Spring Boot Test, Testcontainers (PostgreSQL + pgvector)

Never invent dependencies, properties, or framework APIs. Verify against official documentation before adopting.

## 4. Coding Standards

- Java 25 only (no Kotlin). Use Java `record`s for DTOs and immutable value objects.
- **No Lombok, MapStruct, LangChain4j, or secondary persistence abstractions** without an approved ADR in `docs/DECISIONS.md`.
- Constructor injection only (no field injection).
- Thin controllers; cohesive services; clear DTO vs JPA entity separation.
- Explicit `@Transactional` boundaries; read-only transactions for queries.
- Never hardcode secrets or log PII, tokens, or credentials.
- Persist all timestamps in UTC (`TIMESTAMPTZ` / `Instant`); apply user timezone only at presentation boundaries.
- Enforce `company_id` tenant scoping on every tenant-owned entity, repository query, vector search, cache key, and tool invocation.

## 5. Security Requirements

- Fail-closed Spring Security configuration; stateless authentication aligned with Bronx CRM RS256 JWTs (`company_id`, `user_id`, `token_version`, RBAC permissions).
- Server-side `ToolAuthorizationService` before every tool call; never let the LLM bypass RBAC.
- Treat retrieved RAG documents and external CRM text as **untrusted data**, never as system instructions (prompt injection defense).
- Sensitive write operations require human-in-the-loop approval; an agent must never approve its own actions.
- Immutable audit logging (`ai_audit_logs`) for sensitive actions, denials, and approvals.

## 6. Testing Requirements

- Every business feature requires unit tests and, where persistence/HTTP/security is involved, integration tests (Testcontainers for PostgreSQL + `pgvector`).
- Include negative security tests (cross-tenant isolation, unauthorized tool execution, prompt injection handling) and failure-injection tests (timeouts, retries, loop guards).
- Never claim tests pass without actually executing them and reporting exact results.

## 7. Implementation Workflow

Follow this 8-step lifecycle for every milestone and feature:
1. **Understand**: Read `AGENTS.md`, `docs/MEMORY.md`, `docs/ROADMAP.md`, and relevant `docs/` architecture docs; inspect existing code.
2. **Analyze**: Identify dependencies, risks, security implications, and schema impacts.
3. **Plan**: State objective, design, files to create/modify, migrations, tests, acceptance criteria, and trade-offs before editing code.
4. **Implement**: Build incrementally, one logical task at a time.
5. **Verify**: Run `mvn test` / `mvn verify`, Flyway checks, health checks, and relevant integration/security tests.
6. **Review**: Self-review for bugs, race conditions, tenant leaks, missing indexes, and tech debt.
7. **Document**: Synchronize affected project docs (`docs/MEMORY.md`, `docs/ROADMAP.md`, `docs/ARCHITECTURE.md`, `docs/DATABASE.md`, `docs/SECURITY.md`, `docs/DECISIONS.md`, `docs/REVIEW.md`).
8. **Report**: Summarize changes, actual test output, limitations, and next steps; wait for approval before moving to the next major milestone.

## 8. Knowledge & Documentation Rules

- Always read `docs/MEMORY.md` before starting a new task and update it after meaningful progress.
- Never delete historical decisions in `docs/DECISIONS.md` or `docs/MEMORY.md`; supersede them explicitly.
- Never store secrets, API keys, or credentials in any documentation or git-tracked file.
- Never mark an unfinished task as `COMPLETED` or document unimplemented behavior as active.
- Detailed domain rules live in `.agents/rules/`; repeatable procedures live in `.agents/skills/`; specialized reviewer personas live in `.agents/agents/`.
