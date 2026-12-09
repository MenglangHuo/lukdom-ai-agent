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

## 6. Current Implementation Progress

- **Completed Milestones**: Phase 0 (Foundation), Project 01 (Context Failure), Project 02 (Tool Failure), plus pre-Phase-3 domain/feature package refactor (eliminated global `api` and `config` buckets; co-located repositories with `rag.domain`; verified `32/32` tests).
- **Next Recommended Milestone**: Project 03 — State Failure (`ai_agent_runs` state machine `NEW -> PLANNING -> WAITING_APPROVAL -> EXECUTING -> VERIFYING -> COMPLETED / FAILED`, `ai_agent_steps` checkpointing, idempotency keys, crash recovery).

## 7. Known Bugs and Limitations

- `BronxJwtAuthFilter` validates RSA signature, `exp`, `nbf`, `iss`, `tokenUse`, `companyId`, and `sub`, but `token_version` (`stamp`) revocation checking and `ToolAuthorizationService` + `ai_audit_logs` are scheduled for Project 06.
- `AiAgentRunStub` anchors standalone tool calls to `ai_agent_runs` until Project 03 replaces it with the persistent state machine.
- `Page<...>` serialization in `DocumentController` and `ToolController` triggers a Spring Data `PageImpl` JSON stability warning (`REV-008`).

## 8. Pending Tasks

- User review of Project 02 and approval to proceed to **Project 03 — State Failure** (`P03-00`).

## 9. Important Lessons Learned

- **Spring Boot 4.1.3 breaking/modular shifts**:
  - `spring-boot-starter-webmvc` replaces `spring-boot-starter-web`; `spring-boot-starter-flyway` is mandatory for Flyway auto-config; `spring-boot-starter-webmvc-test` is used for web tests; Jackson 3 uses `tools.jackson.databind.json.JsonMapper`.
  - `HealthIndicator` and `Health` live in `org.springframework.boot.health.contributor` (not `actuate.health`).
  - `UserDetailsServiceAutoConfiguration` lives in `org.springframework.boot.security.autoconfigure` and should be excluded in stateless API services to remove the auto-generated dev password.
  - Testcontainers `2.0.5` is managed by Boot `4.1.3` under new artifact IDs `testcontainers-junit-jupiter` and `testcontainers-postgresql` (using non-generic `org.testcontainers.postgresql.PostgreSQLContainer`).
- **Hibernate 7 `ddl-auto: validate` + PostgreSQL `jsonb` / `pgvector`**: Map `jsonb` String fields with `@JdbcTypeCode(SqlTypes.JSON)` and keep `vector(768)` columns in a dedicated `JdbcClient` store (`DocumentVectorStore`) rather than forcing custom Hibernate vector types on regular JPA entities.
- **Bronx CRM Contract Alignment**: CRM `OrderController`/`PaymentController` use `Idempotency-Key` (not `X-Idempotency-Key`) and `ApiResponse<T>` envelopes; CRM JWTs (`../crm`) use `RS512`, `companyId`, `authorities`, `tokenUse: "access"`, and `<userId>:<userType>` subjects.
- **Spring DI Multi-Constructor Rule**: When a Spring bean has a second test-only constructor (like `CrmCircuitBreaker`), annotate the primary constructor with `@Autowired` so Spring doesn't look for a default `<init>()`.
- **Spring AI 2.0.3 Ollama Cloud**: `OllamaApi` uses `OllamaApi.builder()` and has no built-in API key property; isolating `Authorization: Bearer <key>` on a dedicated `OllamaApi` bean supports both Ollama Cloud and local Ollama without leaking keys onto shared HTTP clients.

## 10. Last Updated Date

- `2026-12-09`
