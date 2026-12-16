# DECISIONS.md — Architecture Decision Records (ADRs)

Historical decisions must never be deleted. If a decision changes, add a new ADR that explicitly supersedes the previous one.

---

## ADR-001: Start with a Modular Monolith

- **Date**: `2026-11-30`
- **Status**: Accepted
- **Context**: `crm-ai-agent` integrates RAG, tool calling, memory, state management, verification, RBAC, and approvals for a multi-tenant SaaS CRM. Prematurely splitting into microservices or multi-agent services increases network latency, distributed transaction complexity, and operational burden.
- **Decision**: Implement `crm-ai-agent` as a single deployable Spring Boot modular monolith with strict package boundaries under `com.bronx.ai`. Start with one orchestrator and typed domain tools.
- **Alternatives**:
  - Microservices per capability (RAG service, Orchestrator service, Tool Gateway service).
  - Multi-agent framework (e.g., separate Planner/Executor/Reviewer agents over message queues).
- **Consequences**: Faster iteration, simpler local testing with Testcontainers, transactional state checkpoints, lower operational overhead. Strict module discipline is required so modules can be extracted later if scaling demands it.

---

## ADR-002: AI Database Architecture & Cloned CRM Snapshot

- **Date**: `2026-11-30` (Updated for Option B)
- **Status**: Accepted
- **Context**: `crm-ai-agent` is an exploratory research project. Operating in a mode where all business entities must be accessed over CRM REST APIs would add coupling to ongoing CRM API work. The user explicitly chose **Option B** to clone all schema and data from the CRM database into the AI platform's PostgreSQL database (`crm_ai_agent`) so that the AI platform is completely self-contained.
- **Decision**: 
  1. Build a custom PostgreSQL 17 image (`crm-ai-postgres:17-pgvector-postgis` via [`Dockerfile.postgres`](../Dockerfile.postgres)) containing `pgvector`, `postgis`, and `pgcrypto`.
  2. Clone all CRM tables, sequences, constraints, and live data (128 tables, including products, companies, customers, orders, invoices) from `crm-postgres:crm_app` directly into `crm_ai_agent`.
  3. Co-locate the 13 `ai_*` operational tables alongside the cloned CRM tables.
  4. Provide [`scripts/sync-crm-database.sh`](../scripts/sync-crm-database.sh) as an idempotent reload script to refresh CRM schema and data at any time without impacting `crm_app`.
- **Alternatives**:
  - API-only CRM access (Option A: requires a fully running and stable CRM REST service; rejected per research project requirements).
- **Consequences**: `crm-ai-agent` can execute direct SQL queries, vector search, and analytical workloads across both CRM data and AI tables without affecting the live CRM API. Schema updates in `../crm` can be re-synced on demand.

---

## ADR-003: Technology Baseline — Java 25, Spring Boot 4.1.3, Spring AI 2.0.3, Maven

- **Date**: `2026-11-30`
- **Status**: Accepted
- **Context**: Official Spring releases provide Spring Boot `4.1.3` paired with Spring AI `2.0.3` (mature `.3` patch train) and Spring Boot `4.2.0` paired with Spring AI `2.1.0` (initial `.0` GA). The local environment runs OpenJDK `25.0.3` and Maven `3.9.14`, and the sibling CRM (`../crm`) uses Spring Boot 4 + Maven.
- **Decision**: Standardize on **Java 25**, **Spring Boot `4.1.3`**, **Spring AI `2.0.3`**, and **Maven** (`pom.xml` at repository root), using Spring Boot 4 modular starters (`spring-boot-starter-webmvc`, `spring-boot-starter-flyway`, `spring-boot-starter-opentelemetry`, `spring-boot-starter-webmvc-test`).
- **Alternatives**:
  - Spring Boot `4.2.0` + Spring AI `2.1.0` (newer `.0` release with higher risk of early ecosystem quirks).
  - Gradle (used in the untouched `./ai/` Initializr stub, but inconsistent with `../crm` and platform standards).
- **Consequences**: Stable, mutually compatible GA patch releases; consistent Maven workflow with `../crm`; full Java 25 support. Upgrading to `4.2.x` + `2.1.x` later is straightforward.

---

## ADR-004: Ollama Cloud (API Key Auth) as Initial LLM Provider Behind Provider Abstraction

- **Date**: `2026-11-30`
- **Status**: Accepted
- **Context**: The platform must support Ollama (initially free cloud model with API key), OpenAI, Google Gemini, and Anthropic Claude without hardcoding provider logic. Native `spring-ai-starter-model-ollama` targets unauthenticated local Ollama by default and does not expose a built-in `spring.ai.ollama.api-key` property.
- **Decision**: Start with `spring-ai-starter-model-ollama` and add a lightweight configuration layer (`BronxAiProviderProperties` + `OllamaAuthConfiguration`) that attaches `Authorization: Bearer <apiKey>` to the Ollama HTTP client whenever `bronx.ai.provider.ollama.api-key` is configured, while still working with local unauthenticated Ollama when the key is blank. Keep OpenAI, Gemini, and Anthropic out of Phase 0 dependencies until multi-provider routing is implemented.
- **Alternatives**:
  - Use `spring-ai-starter-model-openai` pointed at Ollama's OpenAI-compatible endpoint (`https://ollama.com/v1`).
  - Include all 4 LLM provider starters in Phase 0.
- **Consequences**: Native Ollama features (local and cloud) work out of the box with zero unused provider auto-configurations cluttering startup; adding OpenAI/Gemini/Anthropic later plugs cleanly into `com.bronx.ai.provider`.

---

## ADR-005: Exclude Lombok, MapStruct, and LangChain4j

- **Date**: `2026-11-30`
- **Status**: Accepted
- **Context**: Java 25 `record`s, pattern matching, and compact constructors eliminate most boilerplate historically solved by Lombok and MapStruct. Mixing Spring AI with LangChain4j introduces competing abstractions and dependency conflicts.
- **Decision**: Do not add Lombok, MapStruct, LangChain4j, or secondary persistence abstractions. Use standard Java 25 `record`s, constructor injection, explicit mapping methods, Spring Data JPA, and official Spring AI APIs.
- **Alternatives**:
  - Mirror `../crm`'s use of Lombok and MapStruct.
- **Consequences**: Faster, cleaner Java 25 compilation without annotation-processor edge cases; lower cognitive overhead; explicit, debuggable mapping code.

---

## ADR-006: Isolated Local Infrastructure Ports

- **Date**: `2026-11-30`
- **Status**: Accepted
- **Context**: The developer workstation already runs `crm-postgres` (`54323`), `crm-redis` (`63790`), `push_postgres` (`54327`), `push_redis` (`6380`), `caspearldb` (`54321`), `keycloakdb` (`54322`), and `crm-service` (`8090`).
- **Decision**: Bind `crm-ai-agent` local Docker Compose services to non-conflicting loopback ports: PostgreSQL + `pgvector` on `127.0.0.1:54329`, Redis on `127.0.0.1:63799`, and the Spring Boot application on `8095` (all overridable via `.env`).
- **Alternatives**:
  - Standard default ports (`5432`, `6379`, `8080`).
- **Consequences**: `crm-ai-agent` and `../crm` can run side by side locally with zero port collisions.

---

## ADR-007: Unified Single-Source Multi-Provider Registry & Dynamic Routing (Supersedes ADR-004)

- **Date**: `2026-12-15`
- **Status**: Accepted (Supersedes ADR-004)
- **Context**: Maintaining duplicate `spring.ai.openai.*`, `spring.ai.ollama.*`, and `bronx.ai.provider.*` properties across `application.yml` made switching or combining providers error-prone, defaulted embeddings to local Ollama, lacked native Anthropic Claude support, and prevented tenants from switching providers dynamically at runtime via `ai_model_configs` when only one Spring AI auto-configured `ChatModel`/`EmbeddingModel` existed.
- **Decision**:
  1. Disable Spring AI vendor model auto-configuration (`spring.ai.model.chat=none`, `spring.ai.model.embedding=none`) and consolidate all vendor URLs, keys, models, dimensions, and toggles (`openai`, `gemini`, `anthropic`, `ollama`) under one block: `bronx.ai.provider.*` (`BronxAiProviderProperties`).
  2. Disable `OLLAMA` by default (`ollama.enabled=false`); default both chat and `768`-dim embeddings to `GEMINI` (with optional `fallback-chat-provider: openai`) and add `spring-ai-starter-model-anthropic` for native Claude (`ANTHROPIC` chat only; Anthropic is rejected for embeddings).
  3. Build per-`ProviderType` Spring AI clients lazily in `ProviderClientRegistry` (isolating vendor headers per client), expose single unambiguous delegating beans via `AiProviderConfiguration` (`@ConditionalOnMissingBean`), resolve per-company/platform overrides dynamically through `ModelRoutingService` + `EmbeddingService`, add safe pre-tool-side-effect fallback in `AgentLlmExecutionService`, and expose `/api/v1/models` (`ModelConfigController` / `ModelConfigApplicationService`).
- **Consequences**: Switching providers or models requires editing only `bronx.ai.provider` (or `.env`) or calling `PUT /api/v1/models/default` per tenant; disabled providers (like `OLLAMA` when `enabled: false`) never initialize HTTP clients; Anthropic works alongside Gemini/OpenAI embeddings without affecting `pgvector(768)` schema compatibility.

