# MEMORY.md — Persistent Project Knowledge

## 1. Project Identity

- **Project Name**: `crm-ai-agent` (Bronx CRM AI Platform)
- **Root Package**: `com.bronx.ai`
- **Repository Location**: `/media/menglanghuo/Menglang/Bronx/crm-app/crm-agent` (inside parent git repository `/media/menglanghuo/Menglang/Bronx/crm-app`)
- **Sibling Systems (Read-Only Reference)**:
  - `../crm`: Bronx CRM Spring Boot 4.0.5 backend (PostgreSQL 17 + PostGIS on `127.0.0.1:54323`, Redis 7.2 on `127.0.0.1:63790`, HTTP port `8090`, RS256 JWT auth, `company_id` BIGINT multi-tenancy).
  - `../crm-dashboard`: Next.js CRM web frontend.
- **Purpose**: Production-oriented, multi-tenant SaaS AI Agent platform enabling business owners and employees to query, analyze, and execute verified CRM workflows in natural language.

## 2. Current Architecture

- **Style**: Modular monolith (`com.bronx.ai.*`).
- **Database Architecture (Option B — Cloned Snapshot)**: 
  - Dedicated PostgreSQL 17 database (`crm_ai_agent`) running in `crm-ai-postgres:17-pgvector-postgis` (port `54329`) with `pgvector`, `postgis`, and `pgcrypto` enabled.
  - Contains all **128 CRM tables, sequences, constraints, and live data** cloned from `crm-postgres:crm_app` (companies, users, products, customers, orders, invoices, locations, etc.), plus the **13 `ai_*` operational tables** managed by Flyway.
  - The AI Agent can query CRM data directly for research/analytics and vector indexing without causing any side effects or load on the live CRM API.
  - Re-syncing from `crm_app` is automated via [`scripts/sync-crm-database.sh`](./scripts/sync-crm-database.sh).
- **Caching / Coordination**: Dedicated Redis 7.2 instance (`crm-ai-redis`, port `63799`).
- **LLM Integration**: Spring AI `2.0.3` with Ollama (`spring-ai-starter-model-ollama`) configured for Ollama Cloud (Bearer API key) and local Ollama via a custom `OllamaApi` / `RestClient` header customizer. Designed for multi-provider expansion (OpenAI, Gemini, Anthropic).
- **Security Posture (Foundation)**: Stateless Spring Security with fail-closed default (`anyRequest().authenticated()`), permitting only `/actuator/health`, `/actuator/health/**`, and `/actuator/info`. Full RS256 JWT verification, RBAC, and `TenantContext` scheduled for Project 06 (with minimal bootstrap in Project 01).

## 3. Technology Versions

Verified against local runtime, official Spring documentation, and Maven Central:

| Component | Version | Notes |
|---|---|---|
| Java | `25` (`25.0.3` Amazon Corretto LTS local) | Target bytecode & compiler source/target |
| Maven | `3.9.14` (local) | Build tool (`pom.xml` at workspace root) |
| Spring Boot | `4.1.3` | `spring-boot-starter-parent:4.1.3` (modular Boot 4 starters; Hibernate `7.4.15.Final`, Tomcat `11.0.27`) |
| Spring AI | `2.0.3` | `spring-ai-bom:2.0.3` (official pair for Spring Boot 4.1.x) |
| PostgreSQL + pgvector | `pgvector/pgvector:pg17` (PostgreSQL `17.12`, `vector 0.8.7`, `pgcrypto 1.3`) | Matches CRM PostgreSQL 17; verified via Flyway + Testcontainers + Docker Compose |
| Flyway | Managed by Spring Boot `4.1.3` | `spring-boot-starter-flyway` + `flyway-database-postgresql` |
| Redis | `redis:7.2-alpine` (`7.2.14`) | Matches CRM Redis 7.2; verified via Testcontainers + Docker Compose |
| OpenTelemetry | Managed by Spring Boot `4.1.3` (`1.62.0` SDK) | `spring-boot-starter-opentelemetry` |
| Testcontainers | `2.0.5` + `com.redis:testcontainers-redis:2.2.4` | Managed by Spring Boot `4.1.3` (`testcontainers-junit-jupiter`, `testcontainers-postgresql`) |
| Docker / Compose | `29.7.2` / `v5.4.0` (local) | Local dev & verification stack |

## 4. Important Architectural Decisions

- **ADR-001**: Modular Monolith over Microservices (`DECISIONS.md`).
- **ADR-002**: Dedicated AI Operational Database (`crm_ai_agent`) with `pgvector` and Flyway; CRM remains API-only source of truth (`DECISIONS.md`).
- **ADR-003**: Spring Boot `4.1.3` + Spring AI `2.0.3` on Java 25 with Maven (`DECISIONS.md`).
- **ADR-004**: Ollama Cloud (API key Bearer auth) as initial LLM provider behind a provider-agnostic routing abstraction (`DECISIONS.md`).
- **ADR-005**: No Lombok, MapStruct, or LangChain4j; use Java 25 `record`s and official Spring AI (`DECISIONS.md`).
- **ADR-006**: Non-conflicting local infrastructure ports (`54329` Postgres, `63799` Redis, `8095` App) to coexist safely with running `crm-postgres` (`54323`) and `crm-redis` (`63790`).

## 5. Completed Modules

- **Phase 0 — Project Foundation (`COMPLETED` & Verified)**:
  - Persistent documentation system, Antigravity rules/skills/agents, Maven `pom.xml`, Flyway V1 (`13` `ai_*` tables + `128` cloned CRM tables), Docker Compose + `Dockerfile.postgres`, fail-closed `SecurityConfig`, `OllamaProviderConfiguration`, `PgVectorHealthIndicator`.
- **Project 01 — Context Failure (`COMPLETED` & Verified)**:
  - **Security Bootstrap & Admin RBAC**: `JwtProperties`, `TenantContext` (`isCompanyAdminOrHasPermission`), `TenantContextHolder`, `BronxJwtAuthFilter` (RSA RS256/RS384/RS512 aligned with Bronx CRM claims, fail-closed when key is empty).
  - **RAG Pipeline & Document Management**: `RagProperties` (`768`-dim `nomic-embed-text`), `AiDocument` (with `DOCX` source type), `AiDocumentChunk` (`@JdbcTypeCode(SqlTypes.JSON)`), `AiDocumentRepository`, `AiDocumentChunkRepository`, `DocumentVectorStore` (tenant-scoped `JdbcClient` pgvector cosine search; `PgVectorStoreAutoConfiguration` excluded), `DocumentTextExtractor` (`spring-ai-tika-document-reader` for PDF/DOCX/TXT/MD), `ChunkingService`, `EmbeddingService`, `DocumentIngestionService` (split short TXs around slow embedding calls, `updateDocument` preserving active v1 chunks if replacement embedding fails, admin-only mutations), `DocumentRetrievalService`.
  - **Context Engineering**: `TokenEstimator`, `ContextPolicy`, `ContextValidator` (prompt-injection detection + boundary escaping), `ContextCompressor`, `ContextBuilder`, versioned templates (`prompts/rag-system.st`, `prompts/rag-user.st`).
  - **REST API & Tests**: `common.web.GlobalExceptionHandler` (`ProblemDetail` incl. `403`, `409`, `413`, `503`), `common.exception` (`ResourceNotFoundException`, `DuplicateDocumentException`), `rag.api.DocumentApplicationService` (thin orchestration facade), `rag.api.DocumentController` (pure HTTP router for `/api/v1/documents`, `/upload`, `PUT /{id}`, `PUT /{id}/upload`, `/search`), `rag.domain` (entities + JPA repositories co-located), `24/24` tests passing.
- **Project 02 — Tool Failure (`COMPLETED` & Verified)**:
  - **CRM Client & Token Propagation**: `CallerTokenHolder` (cleared in `BronxJwtAuthFilter` `finally`), `tools.client.CrmClientProperties`, `BronxCrmClient` (isolated `RestClient` + `JdkClientHttpRequestFactory` timeouts, unwraps CRM `ApiResponse<T>`, propagates `Authorization` & `Idempotency-Key`).
  - **Resilience & Tool Execution Audit**: `ResilienceProperties`, `CrmCircuitBreaker` (per-domain `CLOSED`/`OPEN`/`HALF_OPEN`), `RetryPolicyGuard` (retries only transient `READ_ONLY` or keyed writes), `AiAgentRunStub`, `AiToolExecution` (`ai_tool_executions`), `ToolExecutionService` (validation, split short TXs, typed `ToolResult<T>`).
  - **CRM Domain Tools & API**: `ToolRiskLevel`, `ToolResult`, `ToolDescriptor`, `CrmToolModule`, `ToolRegistry` (`MethodToolCallbackProvider`), `CustomerTools`, `ProductTools`, `InventoryTools`, `OrderTools`, `InvoiceTools`, `PaymentTools`, `tools.api.ToolApplicationService`, thin `tools.api.ToolController` (`/api/v1/tools`), `32/32` total tests passing.
- **Project 03 — State Failure (`COMPLETED` & Verified)**:
  - **Flyway V2 & Schema**: Added `request_payload`, `response_payload`, `@Version` optimistic locking, and `idx_ai_agent_runs_stale_recovery` on `ai_agent_runs`; mapped `step_id` on `AiToolExecution`.
  - **Provider & Context Integration**: Added `AiModelConfig` + `AiModelConfigRepository` + `ModelRoutingService` (`ChatClient` + `ToolCallingChatOptions` resolving tenant/platform `ai_model_configs` or `BronxAiProviderProperties`), extended `ContextBuilder` with `prompts/agent-system.st` (`buildAgentContext`).
  - **Agent State Machine & Checkpointing**: `agent.domain` (`AgentRunState`, `AiAgentRun`, `AiAgentStep`, repositories), `agent.state` (`AgentStateMachine`, `StepCheckpointService`, `AgentRunContext`, `AgentRunContextHolder`, `AgentToolExecutionHook` implementing `tools.audit.ToolExecutionHook` SPI with structural `JsonNode` replay matching).
  - **Orchestrator, Recovery & API**: `AgentProperties`, `AgentCheckpointAdvisor` (Spring AI `CallAdvisor`), `AgentOrchestrator`, `AgentRecoveryService`, `agent.api` (`AgentController`, `AgentApplicationService`, DTOs for `/api/v1/agent/runs` and `/resume`), `40/40` total tests passing.
- **Project 04 — Memory Failure (`COMPLETED` & Verified)**:
  - **Flyway V3 & Schema**: Added active-key partial unique indexes (`uq_ai_memories_active_user_key`, `uq_ai_memories_active_company_key`) and `idx_ai_messages_company_conv_recent` (`created_at DESC`).
  - **Conversation Store (`com.bronx.ai.conversation`)**: `AiConversation`, `AiMessage`, `ConversationStatus`, `MessageRole`, `ConversationService` (bounded sliding working-memory window for Spring AI `ChatClient`, rolling `CONVERSATION_SUMMARY` compression, strict `(company_id, user_id)` ownership, archived conversation guard), `/api/v1/conversations`.
  - **Long-Term Memory (`com.bronx.ai.memory`)**: `AiMemory`, `MemoryScope` (`USER_PREFERENCE`, `COMPANY`, `CONVERSATION_SUMMARY`), `MemoryProperties`, `MemoryPolicyValidator` (anti-staleness blocker for live CRM financials/stock/RBAC overrides), `MemoryService` (upsert replacement, TTL filtering, `<untrusted_memory>` framing via `ContextBuilder`, admin-only `COMPANY` mutations), `/api/v1/memories`, `46/46` total tests passing.
- **Project 05 — Verification Failure (`COMPLETED` & Verified)**:
  - **Verification Domain (`com.bronx.ai.agent.verification`)**: `VerificationOutcome` (evidence snapshot + pass/fail), `WriteToolVerifier` SPI, `OrderWriteVerifier` (read-after-write `GET /v1/orders/{id}` outside open DB transactions verifying tenant `companyId`, active non-cancelled/non-deleted status, `customerId`, and summed `(variantId, quantity)` line items), `VerificationService` (short `TransactionTemplate` persistence of `ai_tool_executions.verification_status`, fail-closed on unregistered write verifiers), `StructuredOutputValidator` (blank-answer guard + Jackson 3/Bean Validation JSON checks).
  - **Orchestrator Integration**: `AgentOrchestrator.verifyAndCompleteRun` invokes `VerificationService` + `StructuredOutputValidator` before transitioning `VERIFYING → COMPLETED` (or `FAILED` on mismatch/404 without persisting conversation history), `58/58` total tests passing.
- **Project 06 — Permission Failure (`COMPLETED` & Verified)**:
  - **Audit Trail (`com.bronx.ai.audit`)**: `AiAuditLog`, `AuditOutcome` (`ALLOWED`, `DENIED`, `SUCCESS`, `FAILED`, `ESCALATED`), `AiAuditLogRepository`, `AuditLogService` (append-only `REQUIRES_NEW` persistence with PII/secret scrubbing in `details`), and admin-only `GET /api/v1/audit-logs` (`AuditLogController` / `AuditLogApplicationService` requiring Company Admin or `AUDIT:READ`).
  - **Revocation, Handlers & Tool RBAC (`com.bronx.ai.security`)**: `TokenRevocationService` (Redis `ai:{companyId}:auth:token-version:{userId}` + `users.token_version` fallback), `ProblemSecurityHandler` (RFC 7807 JSON `401` / `403` + `HTTP_ACCESS_DENIED` logging), `BronxJwtAuthFilter` (`tokenVersion` & `clientIp` extraction + `TOKEN_REVOKED` audit logs), `ToolAuthorizationService` (pre-execution RBAC enforcement wired into `ToolExecutionService` with `0` CRM calls and `DENIED` audit/execution rows on unauthorized tool calls), plus `AgentOrchestrator` `WRITE_VERIFICATION_RESULT` audit logging (`66/66` total tests passing).
- **Project 07 — Looping (`COMPLETED` & Verified)**:
  - **Execution Guardrails (`com.bronx.ai.reliability.guard`)**: `LoopGuardProperties` (`bronx.ai.guard`), `LoopStopReason` (`MAX_ITERATIONS_EXCEEDED`, `MAX_TOOL_CALLS_EXCEEDED`, `DUPLICATE_TOOL_LOOP`, `TOKEN_BUDGET_EXCEEDED`, `RUN_TIMEOUT_EXCEEDED`), `LoopGuardException`, `RunBudgetTracker`, `LoopGuardContextHolder`, and `ExecutionLoopGuard` (with lexicographically sorted canonical JSON SHA-256 duplicate-tool loop detection), enforced across `AgentCheckpointAdvisor`, `ToolExecutionService` (persisting `CANCELLED` rows with `0` CRM calls on trip), and `AgentOrchestrator` (`LOOP_GUARD_TRIGGERED` audit + `FAILED` explainable termination).
  - **Usage & Cost Telemetry (`com.bronx.ai.observability`)**: `AiUsageRecord`, `AiUsageRecordRepository`, `UsageTrackingService` (persisting `ai_usage_records` in short TXs), and tenant-scoped `GET /api/v1/usage` (`UsageController` / `UsageApplicationService` / `UsageRecordDto`), `73/73` total tests passing.
- **Project 08 — Scope Drift (`COMPLETED` & Verified)**:
  - **Planner & Capability Attenuation (`com.bronx.ai.agent.planner`)**: `AgentIntent` (`GENERAL_CHAT`, `CRM_QA`, `ANALYTICS_REPORTING`, `ORDER_MUTATION`, `FINANCIAL_MUTATION`), `IntentClassifier` (mixed read+write escalation flagging unless `confirmScopeChange = true`), `AllowedToolPolicy` (exposing strictly `READ_ONLY` `@Tool`s for read-only/analytical prompts), `PlanValidator` (fail-closed check blocking non-`READ_ONLY` tools in read-only plans), and `AgentPlan`.
  - **Runtime Scope Guard & Confirmation Gate (`com.bronx.ai.reliability.guard` & `AgentOrchestrator`)**: `ScopePolicyContext`, `ScopeContextHolder`, and `ScopePolicyGuard` wired before tool execution inside `ToolExecutionService` (blocking out-of-scope calls with `ExecutionStatus.DENIED` + `SCOPE_DRIFT_BLOCKED` in `ai_audit_logs` and `0` CRM HTTP requests), unconfirmed read-to-write escalations pausing cleanly (`SCOPE_ESCALATION_CONFIRMATION_REQUIRED`, `AuditOutcome.ESCALATED`, `0` LLM/CRM calls), and backward-compatible checkpoint deserialization, `83/83` total tests passing.
- **Project 09 — Bad Escalation (`COMPLETED` & Verified)**:
  - **Database & Risk Classification (`V4` & `com.bronx.ai.approval`)**: Flyway `V4__approval_separation_of_duties.sql` adds `chk_ai_approvals_no_self_decision` (`decided_by IS NULL OR decided_by <> requested_by`) on `ai_approvals`; `ApprovalProperties` (`bronx.ai.approval`) and `RiskEscalationService` escalate `FINANCIAL_MUTATION` tools, bulk `HIGH_RISK_WRITE` (`totalQuantity >= 10`), sensitive payload keywords, and low confidence (`< 0.70`).
  - **HITL Pause-and-Resume & Separation of Duties**: `ApprovalExecutionHook` SPI + `ApprovalExecutionBridge` throw `ApprovalRequiredException` through `AgentToolExecutionConfiguration` (`DefaultToolExecutionExceptionProcessor` wired via `ToolCallAdvisor` in `ModelRoutingService`), aborting the ReAct tool loop cleanly; `AgentOrchestrator` records `APPROVAL_REQUEST` + `WAITING_APPROVAL` (`202 Accepted` with `pendingApprovalId`, `0` CRM writes). `ApprovalController` (`/api/v1/approvals`) + `ApprovalService` enforce `ai:approval:decide`, expiration checks, and `APPROVAL_SELF_DECISION_DENIED` (`403`), invoke `AgentOrchestrator.resumeApprovedRun(...)` once on approval with read-after-write verification (`COMPLETED` + `VERIFIED`), support `/reject` (`FAILED`) and `/cancel` (`CANCELLED`), and run `@Scheduled` `ApprovalExpirationJob` (`EXPIRED` + `TIMED_OUT`), `95/95` total tests passing.
- **Project 10 — Coordination Failure (`COMPLETED` & Verified)**:
  - **Distributed Locks & CAS Fencing (`com.bronx.ai.reliability.lock`, `AgentStateMachine`, `AgentOrchestrator`, `ApprovalService`, `ToolExecutionService`)**: `LockProperties` (`bronx.ai.lock`), `TenantLockKey` (`ai:{companyId}:lock:{run|idempotency|resource}:...`), `DistributedLockService` (Redis `SET NX PX` + atomic Lua compare-and-delete release + safe same-thread reentrancy), and `ResourceLockKeyResolver` enforce mutual exclusion across concurrent duplicate `Idempotency-Key` submissions, simultaneous `/approve`/`/reject`/`/cancel` decisions, and overlapping tenant entity writes (`ConcurrentCoordinationException` -> RFC 7807 `409 Conflict` + `COORDINATION_LOCK_CONFLICT` audit). Added `AgentStateMachine.transitionExpected(...)` CAS checks, `ObjectOptimisticLockingFailureException` translation, and `@Scheduled` `StaleRunRecoveryJob` sweeps.
  - **End-to-End Trace Correlation (`V5` & `com.bronx.ai.observability`)**: Flyway `V5__trace_correlation_columns.sql` adds `trace_id` columns + partial `(company_id, trace_id)` indexes to `ai_agent_runs`, `ai_audit_logs`, and `ai_usage_records`; `TraceCorrelationFilter` + `CorrelationContextHolder` + `logback-spring.xml` propagate sanitized `X-Trace-Id` / W3C `traceparent`, `companyId`, `userId`, `runId`, and `conversationId` across HTTP headers, logs, and persisted records (`108/108` total tests passing).
- **Cross-Cutting Track 4 — Automated AI Evaluation Harness (`COMPLETED` & Verified)**:
  - **Dataset, Persistence & Index (`V6`, `com.bronx.ai.evaluation.domain`, `.dataset`, `.config`)**: Flyway `V6__evaluation_company_index.sql` adds `idx_ai_evaluations_company_dataset_executed`; `AiEvaluation` + strictly `company_id`-scoped `AiEvaluationRepository` map `ai_evaluations`; `EvaluationDatasetLoader` safely loads `evaluations/failure-modes-v1.json` (`27` cases covering all `10` `EvaluationCategory`s) with path-traversal rejection; `EvaluationProperties` (`bronx.ai.evaluation`) configures default dataset, pass threshold (`0.85`), and case budget (`100`).
  - **10 Failure-Mode Evaluators & REST API (`.evaluator`, `.service`, `.api`)**: 10 deterministic `FailureModeEvaluator` beans (`ContextRagInjectionEvaluator`, `ToolFailureResilienceEvaluator`, `StateMachineReplayEvaluator`, `MemoryPolicyIsolationEvaluator`, `VerificationOutputEvaluator`, `PermissionRbacEvaluator`, `LoopBudgetGuardEvaluator`, `ScopeDriftPlannerEvaluator`, `ApprovalEscalationEvaluator`, `CoordinationLockIsolationEvaluator`) exercise real production policies/validators/guards without polluting live tenant circuit breakers or `ai_audit_logs`; `EvaluationRunnerService` + `EvaluationController` (`/api/v1/evaluations/run`, `/api/v1/evaluations`, `/api/v1/evaluations/summary`) enforce `EVALUATION:RUN` / `EVALUATION:READ` (or Company Admin) and strict tenant isolation (`116/116` total tests passing).

## 6. Current Implementation Progress

- **Completed Milestones**: Phase 0 (Foundation), all 10 Failure-Mode Projects (Projects 01–10), and Cross-Cutting Track 4 (Automated AI Evaluation Harness `com.bronx.ai.evaluation`).
- **Next Recommended Optional Track**: External multi-provider routing adapters (OpenAI / Google Gemini / Anthropic Claude) behind `ModelRoutingService` and/or optional live LLM-as-judge evaluators.

## 7. Known Bugs and Limitations

- `AiAgentRunStub` remains only as a fallback anchor when `@Tool` methods are executed standalone outside an active `AgentOrchestrator` run.
- Only `createDraftOrder` currently has a `WriteToolVerifier` (`OrderWriteVerifier`); adding new non-`READ_ONLY` write tools requires registering a paired `WriteToolVerifier` (otherwise `VerificationService` fails closed).
- `Page<...>` serialization in `DocumentController`, `ToolController`, `AgentController`, `ConversationController`, `AuditLogController`, `UsageController`, `ApprovalController`, and `EvaluationController` triggers a Spring Data `PageImpl` JSON stability warning (`REV-008`).

## 8. Pending Tasks

- User review of **Cross-Cutting Track 4 — Automated AI Evaluation Harness** (`EVAL-01`); confirm next priority (e.g., OpenAI/Gemini/Anthropic provider adapters or final monorepo review/commit).

## 9. Important Lessons Learned

- **Spring Boot 4.1.3 breaking/modular shifts**:
  - `spring-boot-starter-webmvc` replaces `spring-boot-starter-web`; `spring-boot-starter-flyway` is mandatory for Flyway auto-config; `spring-boot-starter-webmvc-test` is used for web tests; Jackson 3 uses `tools.jackson.databind.json.JsonMapper` (`JsonNode.asString()` replaces deprecated `asText()`).
  - Jackson 3 rejects missing JSON fields mapped to primitive `boolean`/`int` components on Java `record`s by default (`FAIL_ON_NULL_FOR_PRIMITIVES`), so persisted checkpoint/request records (`RunRequestSnapshot`, `PlanOutput`) should use boxed `Boolean`/`Integer` for evolution-safe backward compatibility.
  - `HealthIndicator` and `Health` live in `org.springframework.boot.health.contributor` (not `actuate.health`).
  - `UserDetailsServiceAutoConfiguration` lives in `org.springframework.boot.security.autoconfigure` and should be excluded in stateless API services to remove the auto-generated dev password.
  - Testcontainers `2.0.5` is managed by Boot `4.1.3` under new artifact IDs `testcontainers-junit-jupiter` and `testcontainers-postgresql` (using non-generic `org.testcontainers.postgresql.PostgreSQLContainer`).
- **Hibernate 7 `ddl-auto: validate` + PostgreSQL `jsonb` / `pgvector`**: Map `jsonb` String fields with `@JdbcTypeCode(SqlTypes.JSON)` and keep `vector(768)` columns in a dedicated `JdbcClient` store (`DocumentVectorStore`) rather than forcing custom Hibernate vector types on regular JPA entities.
- **PostgreSQL `JSONB` Replay Equality**: PostgreSQL `JSONB` normalizes whitespace and reorders object keys, so deterministic tool-call replay matching must compare parsed `JsonNode` trees structurally rather than raw JSON strings.
- **Bronx CRM Contract Alignment**: CRM `OrderController`/`PaymentController` use `Idempotency-Key` (not `X-Idempotency-Key`) and `ApiResponse<T>` envelopes; CRM JWTs (`../crm`) use `RS512`, `companyId`, `authorities`, `tokenUse: "access"`, and `<userId>:<userType>` subjects.
- **Spring DI Multi-Constructor Rule & Lazy SPI Cycle Prevention**:
  - When a Spring bean has a second test-only constructor (like `CrmCircuitBreaker`), annotate the primary constructor with `@Autowired` so Spring doesn't look for a default `<init>()`.
  - Use lazy `ObjectProvider<...>` lookups at invocation time (not eager constructor resolution) across `ToolExecutionService` <-> `ApprovalExecutionHook` <-> `ToolRegistry` to prevent circular bean initialization across `tools`, `approval`, and `agent`.
- **Spring AI 2.0.3 Tool Calling, Observations & Ollama Cloud**:
  - `OllamaApi` uses `OllamaApi.builder()` and has no built-in API key property; isolating `Authorization: Bearer <key>` on a dedicated `OllamaApi` bean supports both Ollama Cloud and local Ollama without leaking keys onto shared HTTP clients.
  - Use `ToolCallingChatOptions.builder()` (rather than plain `ChatOptions.builder()`) when building routed `ChatClient`s with tools; `ChatClientRequestSpec.toolCallbacks(...)` is deprecated in favor of `ToolCallingChatOptions.Builder.toolCallbacks(...)`. In tests mocking `ChatModel`, stub `chatModel.getOptions()` because `DefaultChatClientUtils` calls `.mutate()` on it.
  - `ChatClient.builder(chatModel)` does not automatically apply Spring-managed `ToolExecutionExceptionProcessor` beans; pass a `DefaultToolCallingManager` built with the `ToolExecutionExceptionProcessor` into `ToolCallAdvisor.builder().toolCallingManager(...)` inside `ModelRoutingService` so `ApprovalRequiredException`, `LoopGuardException`, and `ConcurrentCoordinationException` abort the ReAct tool loop immediately.
  - Micrometer `Observation` scopes inside Spring Security and Spring AI `ChatClient` swap SLF4J `MDC("traceId")` with observation span IDs during `call()`; keeping `CorrelationContextHolder`'s `ThreadLocal` authoritative ensures persisted `trace_id` columns on `ai_agent_runs`, `ai_audit_logs`, and `ai_usage_records` always match the client HTTP `X-Trace-Id`.

## 10. Last Updated Date

- `2026-12-10`
