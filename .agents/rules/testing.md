---
trigger: glob
globs: "src/test/**, **/*Test.java, **/*Tests.java, **/*IT.java"
description: "Testing, Testcontainers, security negative testing, failure injection, and AI evaluation rules."
---

# Testing & Verification Rules (`crm-ai-agent`)

## Test Pyramid & Tooling
- **Unit Tests**: Fast, deterministic JUnit + Mockito tests for services, state machines, policies, validators, and mappers (no Docker or external network calls).
- **Web/Security Slice Tests**: Use `spring-boot-starter-webmvc-test` and `spring-security-test` to verify controller validation, fail-closed auth, RBAC denials, and tenant scoping.
- **Integration Tests**: Use `spring-boot-testcontainers` with `pgvector/pgvector:pg17` (via `@ServiceConnection`) to verify Flyway migrations, JPA repositories, constraints, and `pgvector` queries against real PostgreSQL.

## Mandatory Test Categories for Agent Features
- **Tenant Isolation Tests**: Verify Company A cannot read/retrieve/update Company B conversations, RAG chunks, memories, runs, or approvals.
- **Permission & Approval Tests**: Verify unauthorized roles are blocked by `ToolAuthorizationService` and agents cannot self-approve sensitive writes.
- **Failure Injection Tests**: Simulate CRM timeouts, HTTP 5xx, malformed tool outputs, loop exhaustion, and crash recovery checkpoints; assert zero fabricated successes.
- **Prompt Injection & Verification Tests**: Verify untrusted documents cannot override system instructions and failed CRM writes never report `COMPLETED`.
- **AI Evaluation Datasets**: Keep repeatable regression cases for accuracy, retrieval relevance, tool selection, scope adherence, and refusal quality.

## Honesty & Execution Rules
- Never claim tests pass without executing them in the current state (`mvn test` / `mvn verify`).
- Never silently skip or weaken assertions to make a test green. If a test cannot run (e.g., Docker unavailable), report the exact blocker explicitly.
