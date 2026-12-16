# Lesson 2: Project Structure, Modular Monolith Preparation & Spring Boot 4 Configuration

> **Goal**: Learn how `crm-agent` is structured so you immediately know where every class, config record, migration, prompt, and test lives—and how to add new features without breaking architectural boundaries.

---

## 1. Why Modular Monolith (`com.bronx.ai`)?

Per **ADR-001** in [DECISIONS.md](../DECISIONS.md), `crm-agent` is a **single deployable Spring Boot modular monolith** instead of microservices. In an AI agent system, splitting RAG, Planning, Tool Execution, Memory, and State Checkpoints into separate network services early creates massive latency, distributed transaction bugs, and debugging pain.

Instead, we enforce **strict package boundaries** inside `src/main/java/com/bronx/ai/`:

```text
src/main/java/com/bronx/ai/
├── CrmAiAgentApplication.java       # Main entrypoint (@ConfigurationPropertiesScan, @EnableScheduling)
├── common/                          # Shared HTTP error handling, pagination config, domain exceptions
│   ├── exception/                   # ResourceNotFoundException, ConcurrentCoordinationException, etc.
│   └── web/                         # GlobalExceptionHandler (RFC 7807), WebSerializationConfig (VIA_DTO)
├── security/                        # Fail-closed SecurityConfig, JWT filter, TenantContext, ToolAuthorizationService
├── audit/                           # Append-only ai_audit_logs (REQUIRES_NEW) + GET /api/v1/audit-logs
├── observability/                   # TraceCorrelationFilter, MDC CorrelationContextHolder, AiUsageRecord, HealthIndicator
├── provider/                        # Multi-provider LLM routing (ModelRoutingService, OllamaProviderConfiguration)
├── context/                         # ContextBuilder, ContextPolicy, ContextValidator, ContextCompressor, TokenEstimator
├── rag/                             # Document ingestion (Tika), chunking, embeddings, pgvector DocumentVectorStore
├── conversation/                    # Multi-turn AiConversation + AiMessage + sliding window & rolling summary
├── memory/                          # Long-term AiMemory (USER_PREFERENCE, COMPANY, CONVERSATION_SUMMARY)
├── tools/                           # 27 Spring AI @Tools across 8 domains + ToolExecutionService + BronxCrmClient
├── reliability/                     # Circuit breaker, retries, ExecutionLoopGuard, ScopePolicyGuard, Redis locks
├── approval/                        # RiskEscalationService, ApprovalExecutionBridge, ApprovalService, ExpirationJob
├── agent/                           # AgentOrchestrator, StateMachine, Planner, Verifiers, SSE Broker, Recovery
└── evaluation/                      # Automated regression harness for 10 AI agent failure modes
```

### Package Dependency Rules (How Modules Talk Safely)

```mermaid
flowchart TD
    API["Controllers & Application Services (agent.api, rag.api, approval.api, ...)"]
    AGENT["agent (orchestrator, planner, state, verification)"]
    CAP["Capabilities: context, rag, conversation, memory, tools, approval"]
    FOUND["Foundational: common, security, audit, observability, reliability, provider"]
    DATA["PostgreSQL 17 (pgvector) & Redis 7.2 & Bronx CRM REST"]

    API --> AGENT
    API --> CAP
    AGENT --> CAP
    AGENT --> FOUND
    CAP --> FOUND
    FOUND --> DATA
```

**Golden Dependency Rules**:
1. **Controllers never touch JPA Repositories directly**: Controllers call a single `*ApplicationService` facade (e.g., [AgentController.java](../../src/main/java/com/bronx/ai/agent/api/AgentController.java) -> [AgentApplicationService.java](../../src/main/java/com/bronx/ai/agent/api/AgentApplicationService.java)).
2. **Never expose JPA Entities in API responses**: Map `@Entity` objects to immutable Java `record` DTOs (`AgentRunResponse`, `DocumentResponse`, `ApprovalResponse`).
3. **`tools` MUST NEVER import `agent`**: If `ToolExecutionService` imported `AgentOrchestrator`, you would create a circular dependency. Instead, `tools` defines SPI interfaces (`ToolExecutionHook`, `ApprovalExecutionHook`) and `agent` / `approval` implement them (`AgentToolExecutionHook`, `ApprovalExecutionBridge`).
4. **`common`, `security`, and `observability` stay foundational**: They must never import `tools.*` or `agent.*`.

---

## 2. How Each Feature Module Is Structured Internally

When you open any domain package (like `rag`, `agent`, `approval`, `conversation`, `memory`, `evaluation`), you will see the **exact same 4-layer layout**:

```text
<module>/
├── api/
│   ├── *Controller.java             # Pure HTTP router: @Valid, HTTP status codes, delegates to ApplicationService
│   ├── *ApplicationService.java     # Facade: reads TenantContext, coordinates services, maps Entity -> DTO
│   └── dto/                         # Immutable Java records for Request & Response
├── config/
│   └── *Properties.java             # @ConfigurationProperties record with @Validated
├── domain/
│   ├── Ai*.java                     # JPA @Entity (private setters/domain methods, @Version where needed)
│   └── Ai*Repository.java           # Spring Data JPA interface (every query filtered by companyId!)
└── service/ (or ingestion/retrieval/state)
    └── *Service.java                # Cohesive business logic & TransactionTemplate boundaries
```

**Why this matters for developers**: If you need to change HTTP routes or validation, look in `api/`. If you need to change a DB column or query, look in `domain/`. If you need to change business logic or thresholds, look in `service/` or `config/`.

---

## 3. Java 25 & Spring Boot 4.1.3 Conventions Used Here

Look at [pom.xml](../../pom.xml) and [CrmAiAgentApplication.java](../../src/main/java/com/bronx/ai/CrmAiAgentApplication.java):

1. **Java 25 Idioms (No Lombok, No MapStruct — ADR-005)**:
   - Immutable `record`s for DTOs, value objects, and `@ConfigurationProperties`.
   - `sealed interface` with `permits` for exhaustive result types (e.g., [ToolResult.java](../../src/main/java/com/bronx/ai/tools/ToolResult.java) and `ApprovalGateOutcome` in [ApprovalExecutionHook.java](../../src/main/java/com/bronx/ai/tools/audit/ApprovalExecutionHook.java)).
   - Constructor injection everywhere (no `@Autowired` field injection). If a class has a second test-only constructor, the primary Spring constructor is annotated `@Autowired` (see [ModelRoutingService.java](../../src/main/java/com/bronx/ai/provider/ModelRoutingService.java#L47-L66) and [CrmCircuitBreaker.java](../../src/main/java/com/bronx/ai/reliability/CrmCircuitBreaker.java#L30-L33)).
   - Virtual threads enabled globally via `spring.threads.virtual.enabled: true` in [application.yml](../../src/main/resources/application.yml#L8-L10), plus explicit `Thread.startVirtualThread(...)` for SSE streaming in [AgentApplicationService.java](../../src/main/java/com/bronx/ai/agent/api/AgentApplicationService.java#L113).

2. **Spring Boot 4.1.3 Modular Starters (Important Gotchas)**:
   - Web starter is `spring-boot-starter-webmvc` (not `-web`), and web test starter is `spring-boot-starter-webmvc-test`.
   - Flyway requires `spring-boot-starter-flyway` + `flyway-database-postgresql`.
   - Jackson 3 uses `tools.jackson.databind.json.JsonMapper` (note `JsonNode.asString()` instead of Jackson 2's `asText()`).
   - **Jackson 3 Primitive Rule**: Jackson 3 fails on missing JSON fields mapped to primitive `boolean`/`int` in Java `record`s (`FAIL_ON_NULL_FOR_PRIMITIVES`). Always use boxed `Boolean` / `Integer` for persisted checkpoint/snapshot records that may evolve!
   - **Auto-Configuration Exclusions** in [CrmAiAgentApplication.java](../../src/main/java/com/bronx/ai/CrmAiAgentApplication.java#L10-L13):
     - `UserDetailsServiceAutoConfiguration.class` is excluded because authentication is 100% stateless RSA JWT (removes Spring Security's auto-generated dev password).
     - `PgVectorStoreAutoConfiguration.class` is excluded because we use a custom tenant-scoped `JdbcClient` store ([DocumentVectorStore.java](../../src/main/java/com/bronx/ai/rag/retrieval/DocumentVectorStore.java)) instead of Spring AI's generic `vector_store` table.

---

## 4. Configuration Architecture (`@ConfigurationProperties` + `application.yml`)

Every tunable limit in `crm-agent` is bound into an immutable, Bean-Validated Java `record` scanned by `@ConfigurationPropertiesScan` in [CrmAiAgentApplication.java](../../src/main/java/com/bronx/ai/CrmAiAgentApplication.java#L14).

### Complete Configuration Map

| Prefix in `application.yml` | Java Config Record | Controls |
|---|---|---|
| `bronx.ai.provider.*` | [BronxAiProviderProperties.java](../../src/main/java/com/bronx/ai/provider/BronxAiProviderProperties.java) | Default chat vs embedding provider (`openai` / `ollama`), base URLs, API keys, models |
| `bronx.ai.crm.*` | [CrmClientProperties.java](../../src/main/java/com/bronx/ai/tools/client/CrmClientProperties.java) | `CRM_API_BASE_URL`, connect/read timeouts (`3000ms` / `10000ms`) |
| `bronx.ai.security.jwt.*` | [JwtProperties.java](../../src/main/java/com/bronx/ai/security/JwtProperties.java) | `JWT_PUBLIC_KEY`, `JWT_ISSUER`, clock skew, `token_version` enforcement |
| `bronx.ai.security.cors.*` | [CorsProperties.java](../../src/main/java/com/bronx/ai/security/CorsProperties.java) | Allowed dashboard origins (`http://localhost:4000`), headers, exposed headers |
| `bronx.ai.rag.*` | [RagProperties.java](../../src/main/java/com/bronx/ai/rag/config/RagProperties.java) | `768` dimensions, `1200`-char chunks, `120`-char overlap, `topK=5`, `minSimilarity=0.55`, token budgets |
| `bronx.ai.resilience.*` | [ResilienceProperties.java](../../src/main/java/com/bronx/ai/reliability/ResilienceProperties.java) | Read/write retries, exponential backoff, circuit breaker threshold (`5`) & open duration (`30s`) |
| `bronx.ai.agent.*` | [AgentProperties.java](../../src/main/java/com/bronx/ai/agent/orchestrator/AgentProperties.java) | `max-tool-iterations` (`6`), stale recovery (`120s`), `include-rag-by-default`, `stream-timeout-ms` (`60000`) |
| `bronx.ai.guard.*` | [LoopGuardProperties.java](../../src/main/java/com/bronx/ai/reliability/guard/LoopGuardProperties.java) | `max-tool-calls-per-run` (`12`), `max-duplicate-calls` (`2`), `max-token-budget-per-run` (`64000`), `max-run-duration-seconds` (`60`) |
| `bronx.ai.lock.*` | [LockProperties.java](../../src/main/java/com/bronx/ai/reliability/lock/LockProperties.java) | Redis lock TTLs (`run=60s`, `resource=15s`, `idempotency=15s`) & `local-fallback-enabled` |
| `bronx.ai.memory.*` | [MemoryProperties.java](../../src/main/java/com/bronx/ai/memory/service/MemoryProperties.java) | `max-history-messages` (`10`), `summary-trigger-messages` (`16`), `90d` TTL |
| `bronx.ai.approval.*` | [ApprovalProperties.java](../../src/main/java/com/bronx/ai/approval/config/ApprovalProperties.java) | `60m` TTL, bulk qty threshold (`10`), financial mutation mandatory flag, `min-confidence-score` (`0.70`) |
| `bronx.ai.evaluation.*` | [EvaluationProperties.java](../../src/main/java/com/bronx/ai/evaluation/config/EvaluationProperties.java) | Default dataset (`failure-modes-v1`), `pass-threshold` (`0.85`), `max-cases-per-run` (`100`) |

### Independent Chat vs. Embedding Providers

Look closely at [application.yml](../../src/main/resources/application.yml#L48-L85):
- `spring.ai.model.chat` defaults to `openai` (can point to Google Gemini OpenAI-compatible endpoint, OpenAI, Groq, etc.), while `spring.ai.model.embedding` defaults to `ollama` (`nomic-embed-text`, `768` dims).
- Why? You can run a **cloud reasoning LLM** for tool calling and chat while keeping **local Ollama embeddings free and private** (or switch both via env vars `AI_CHAT_PROVIDER` and `AI_EMBEDDING_PROVIDER` without touching Java code).

---

## 5. Persistence, Flyway & Transaction Discipline

### 5.1 Flyway + Hibernate Validation

- `spring.jpa.hibernate.ddl-auto: validate` and `spring.jpa.open-in-view: false` in [application.yml](../../src/main/resources/application.yml#L27-L30).
- **Never edit an already-applied Flyway script.** Always create `V{N}__{description}.sql` under `src/main/resources/db/migration/`:
  - `V1__baseline_ai_platform_schema.sql`: 13 `ai_*` tables, `pgvector` extension, HNSW index.
  - `V2__agent_run_recovery_columns.sql`: `request_payload`, `response_payload`, `version`, stale recovery index.
  - `V3__memory_upsert_constraints.sql`: partial unique indexes for active memories + recent message index.
  - `V4__approval_separation_of_duties.sql`: `chk_ai_approvals_no_self_decision` (`decided_by IS NULL OR decided_by <> requested_by`).
  - `V5__trace_correlation_columns.sql`: `trace_id` columns + partial `(company_id, trace_id)` indexes.
  - `V6__evaluation_company_index.sql`: `idx_ai_evaluations_company_dataset_executed`.

### 5.2 Short Transactions Only (`TransactionTemplate`)

In an AI app, holding `@Transactional` across an LLM call or CRM HTTP request will **exhaust your HikariCP connection pool (`15` connections)** in seconds.

Therefore, `crm-agent` uses `TransactionTemplate` in:
- [DocumentIngestionService.java](../../src/main/java/com/bronx/ai/rag/ingestion/DocumentIngestionService.java): Short TX 1 registers `PENDING` -> **outside TX** chunks & calls `EmbeddingService` -> Short TX 2 persists chunks & marks `ACTIVE`.
- [AgentStateMachine.java](../../src/main/java/com/bronx/ai/agent/state/AgentStateMachine.java): Each state transition (`NEW -> PLANNING -> EXECUTING -> VERIFYING -> COMPLETED`) commits in milliseconds.
- [ToolExecutionService.java](../../src/main/java/com/bronx/ai/tools/audit/ToolExecutionService.java): `BronxCrmClient` HTTP calls happen outside any DB transaction; only `ai_tool_executions` row writes use `TransactionTemplate`.
- [VerificationService.java](../../src/main/java/com/bronx/ai/agent/verification/VerificationService.java): Read-after-write CRM `GET` happens outside TX; status update runs in a tiny `TransactionTemplate`.

---

## 6. Global Error Handling & Pagination Serialization

- **RFC 7807 `ProblemDetail`**: [GlobalExceptionHandler.java](../../src/main/java/com/bronx/ai/common/web/GlobalExceptionHandler.java) translates domain exceptions (`ResourceNotFoundException` -> `404`, `ConcurrentCoordinationException` / `IdempotencyConflictException` / `InvalidStateTransitionException` -> `409`, `AccessDeniedException` -> `403`, `MethodArgumentNotValidException` -> `400`) without leaking stack traces or SQL.
- **Stable Pagination JSON**: [WebSerializationConfig.java](../../src/main/java/com/bronx/ai/common/web/WebSerializationConfig.java) enables `@EnableSpringDataWebSupport(pageSerializationMode = VIA_DTO)` so every `Page<T>` endpoint returns `{ content: [...], page: { size, number, totalElements, totalPages } }` matching [ai-agent.ts](../../../crm-dashboard/lib/api/ai-agent.ts#L6-L14).

---

## 7. Developer Recipe: How to Add a New Module or Config

1. **Create package**: `src/main/java/com/bronx/ai/<newmodule>/{api,config,domain,service}/`.
2. **Add Flyway migration** (if DB tables needed): `V7__<description>.sql` with `company_id BIGINT NOT NULL`, UTC `TIMESTAMPTZ`, and `company_id`-leading indexes.
3. **Add config record** (if needed): `@Validated @ConfigurationProperties(prefix = "bronx.ai.<newmodule>") public record NewModuleProperties(...) {}` and bind defaults in [application.yml](../../src/main/resources/application.yml). (`@ConfigurationPropertiesScan` discovers it automatically!)
4. **Add repository**: Filter **every** query method by `companyId` (`findByIdAndCompanyId(...)`).
5. **Add service + thin controller**: Keep DB transactions short (`TransactionTemplate` around writes if external HTTP/LLM calls exist), map entities to `record` DTOs in `*ApplicationService`, and return DTOs from `*Controller`.
6. **Add unit + Testcontainers tests**: Cover happy path, cross-tenant `404`/`403` isolation, and validation errors.
