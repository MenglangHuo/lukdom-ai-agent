# REVIEW.md — Engineering Review Findings & Technical Debt Log

Last Review: `2026-12-09` (Project 04 — Memory Failure — Post-Verification Review)

## Active Findings & Risks

| ID | Severity | Area | Finding | Status | Recommended Action |
|---|---|---|---|---|---|
| `REV-001` | Medium | Workspace Hygiene | Legacy Spring Initializr Gradle stub (`./ai/`) and stale `.idea/gradle.xml` / Gradle workspace metadata. | `RESOLVED` | `./ai/` was removed and stale `.idea` Gradle/Lombok config + empty placeholder packages were cleaned up. Project builds exclusively via Maven (`pom.xml` / `./mvnw`). |
| `REV-002` | Medium | Database / Architecture | Master prompt mentions cloning CRM database; user explicitly confirmed Option B to clone all schema and data so crm-agent is a self-contained research project without affecting CRM APIs. | `RESOLVED` | Resolved via ADR-002 (Option B): built `crm-ai-postgres:17-pgvector-postgis` (supporting `postgis`, `vector`, `pgcrypto`) and cloned all 128 tables and data from `crm_app`. Created [`scripts/sync-crm-database.sh`](./scripts/sync-crm-database.sh). |
| `REV-003` | Medium | Security Sequencing | Full RS256 JWT validation and `TenantContext` are scheduled for Project 06, yet Project 01 (Context/RAG) exposes tenant-scoped ingestion and retrieval that strictly require verified `company_id`. | `RESOLVED` | Implemented `JwtProperties`, `TenantContext`, `TenantContextHolder`, and `BronxJwtAuthFilter` (RSA RS256/RS384/RS512 aligned with Bronx CRM claims `companyId`, `sub`, `authorities`, `tokenUse`) before exposing `/api/v1/documents/**`. Full `token_version` stamp revocation + `ToolAuthorizationService` + `ai_audit_logs` remain scheduled for Project 06. |
| `REV-004` | Low | Vector Embeddings | `ai_document_chunks.embedding` uses `vector(768)` (matching Ollama `nomic-embed-text`). Changing to a model with different dimensions (e.g., 1024 or 1536) requires a Flyway migration before production ingestion. | `RESOLVED` | Confirmed `nomic-embed-text` (`768` dimensions) via `RagProperties.embeddingDimensions` with strict runtime dimension validation in `EmbeddingService`. |
| `REV-005` | Low | Spring AI `PgVectorStore` Bean | `spring-ai-starter-vector-store-pgvector` auto-configures a `PgVectorStore` bean referencing default table `vector_store` (with `initialize-schema: false`, so no unmanaged DDL was executed—verified in integration test). Project 01 will either map Spring AI's store or use explicit tenant-scoped JDBC/pgvector queries against `ai_document_chunks`. | `RESOLVED` | Excluded `PgVectorStoreAutoConfiguration` in `CrmAiAgentApplication` and implemented `DocumentVectorStore` using native SQL (`JdbcClient`) over `ai_document_chunks` joined with `ai_documents` enforcing `company_id` and `status = 'ACTIVE'`. |
| `REV-006` | Low | Java 25 Runtime Warning | Netty logs a JDK 25 restricted-method advisory (`java.lang.System::loadLibrary`) unless `--enable-native-access=ALL-UNNAMED` is passed. | `OPEN` | Add `--enable-native-access=ALL-UNNAMED` to `Dockerfile` `JAVA_OPTS` and Surefire configuration when tuning production runtime flags. |
| `REV-007` | Info | Git Repository Boundary | `.git` resides in parent directory `/media/menglanghuo/Menglang/Bronx/crm-app`; `crm-agent/` is currently untracked alongside modified sibling `../crm-dashboard`. | `OPEN` | Confirm whether `crm-agent/` should be committed inside the parent monorepo or initialized as an independent git repository. |
| `REV-008` | Low | Paginated JSON Stability | Spring Data logs `Serializing PageImpl instances as-is is not supported` when returning `Page<DocumentResponse>`, `Page<ToolExecutionDto>`, `Page<AgentRunResponse>`, and `Page<ConversationResponse>`. | `OPEN` | Adopt `PagedModel` or `@EnableSpringDataWebSupport(pageSerializationMode = VIA_DTO)` before external dashboard clients rely on pagination JSON shape. |

## Verification Audit (Project 04 — Memory Failure)

- **Automated Tests**: `./mvnw test` passed `46/46` (`0` failures, `0` errors, `0` skipped) including `MemoryPolicyValidatorTest` and Testcontainers `MemoryAndConversationIntegrationTest`.
- **Memory, History & Security Coverage**: Verified Flyway `V3` migration + Hibernate `ddl-auto: validate`, bounded working-memory window + rolling `CONVERSATION_SUMMARY` compression, zero duplicate messages on idempotent run replay, preference upsert overwrite without duplicate rows, `expires_at` TTL filtering, anti-staleness rejection (`400 Bad Request` on live prices/stock/RBAC keys), `<untrusted_memory>` prompt-injection warning capture, admin-only `COMPANY` memory enforcement (`403`), archived conversation rejection (`409`), and strict cross-tenant + cross-user `404` isolation.

## Verification Audit (Project 03 — State Failure)

- **Automated Tests**: `./mvnw test` passed `40/40` (`0` failures, `0` errors, `0` skipped) including `AgentStateMachineTest`, `AgentRunContextTest`, and Testcontainers + embedded HTTP `AgentOrchestratorIntegrationTest`.
- **State Machine, Spring AI & Recovery Coverage**: Verified Flyway `V2` migration + Hibernate `ddl-auto: validate`, `ChatClient` + `ToolCallingChatOptions` + RAG + `getCustomerById` end-to-end execution, `AgentCheckpointAdvisor` iteration/usage telemetry, `ai_tool_executions.run_id` and `step_id` linkage via `ToolExecutionHook`, `(company_id, idempotency_key)` replay + `409 Conflict` payload-mismatch guard, mid-run crash recovery without re-invoking committed `createDraftOrder`, cross-tenant `404` isolation, and terminal `409` resume guard.

## Verification Audit (Project 02 — Tool Failure)

- **Automated Tests**: `./mvnw test` passed `32/32` (`0` failures, `0` errors, `0` skipped) including `CrmCircuitBreakerTest`, `RetryPolicyGuardTest`, and Testcontainers + embedded HTTP `ToolFailureIntegrationTest`.
- **Resilience, Security & Audit Coverage**: Verified Spring AI `ToolRegistry` (`MethodToolCallbackProvider`) registration across all 6 CRM domains, JWT Bearer + `Idempotency-Key` header forwarding, `503` read-retry recovery, real socket `ReadTimeoutException` (`TIMEOUT` logged, `ToolResult.RetryableError` returned), circuit breaker fast-fail after failure threshold, `403` CRM denial (`DENIED` logged), malformed JSON safety, Bean Validation + path-traversal rejection, and strict `company_id` isolation on `/api/v1/tools/executions`.

## Verification Audit (Project 01 — Context Failure)

- **Automated Tests**: `./mvnw test` passed `24/24` (`0` failures, `0` errors, `0` skipped) across unit tests (`ChunkingServiceTest`, `DocumentTextExtractorTest`, `ContextValidatorTest`, `ContextBuilderTest`, `BronxJwtAuthFilterTest`, `BronxAiProviderPropertiesTest`) and Testcontainers integration tests (`CrmAiAgentApplicationTests`, `RagPipelineIntegrationTest` with `pgvector/pgvector:pg17` + `redis:7.2-alpine`).
- **Security, File Upload & Eval Coverage**: Verified fail-closed unauthenticated access, non-admin `403 Forbidden` enforcement on document writes/updates/deletes, real PDF & DOCX upload and `PUT` policy replacement, zero-downtime protection when update embeddings fail, cross-tenant isolation (`Company 101` vs `Company 202` and isolated duplicate PDF uploads between `Company 404` and `Company 505`), soft-delete exclusion, embedding provider outage handling (`503` + `FAILED` status with `0` partial chunks), prompt-injection delimiter escaping, and Top-1 retrieval precision on a 3-document CRM evaluation dataset.

## Verification Audit (Phase 0 — Project Foundation)

- **Build & Compilation**: `mvn -B clean test` and `mvn -B -DskipTests package` succeeded cleanly on Java `25.0.3` and Maven `3.9.14`.
- **Automated Tests**: `6/6` passed (`0` failures, `0` errors, `0` skipped) covering unit properties validation and full Testcontainers (`pgvector/pgvector:pg17` + `redis:7.2-alpine`) integration tests.
- **Database & pgvector**: Flyway V1 applied cleanly (`13` `ai_*` tables, `pgcrypto 1.3`, `vector 0.8.7`), Hibernate `7.4.15.Final` `ddl-auto: validate` succeeded, and zero unmanaged `vector_store` table was created.
- **Live Stack & Security**: Docker Compose `crm-ai-postgres` (`127.0.0.1:54329`) and `crm-ai-redis` (`127.0.0.1:63799`) started healthy without colliding with running `crm-postgres` (`54323`) or `crm-redis` (`63790`). Live app returned `200 OK` (`status: UP`) on `/actuator/health` and failed closed (`403`) on `/api/v1/probe` with zero Spring `WARN`/`ERROR` startup logs (`UserDetailsServiceAutoConfiguration` cleanly excluded).
- **Antigravity Customizations**: Verified live glob-based auto-activation of `.agents/rules/java-spring.md` and `.agents/rules/testing.md` during Java edits.
