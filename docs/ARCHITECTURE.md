# ARCHITECTURE.md — Bronx CRM AI Platform (`crm-ai-agent`)

## 1. Architectural Vision

`crm-ai-agent` is a **multi-tenant modular monolith** built with Java 25, Spring Boot `4.1.3`, and Spring AI `2.0.3`. It provides natural-language reasoning, RAG search, and verified multi-step workflow orchestration on top of the existing Bronx CRM system (`../crm`).

### Core Architectural Boundaries

1. **Bronx CRM (`../crm`) is the sole system of record** for Customers, Products, Inventory, Orders, Invoices, Payments, and Warehouses.
2. **API-Only CRM Access**: `crm-ai-agent` communicates with Bronx CRM exclusively through authenticated CRM REST APIs (`Authorization: Bearer <user_jwt>`). LLMs never receive SQL credentials or direct database access to CRM tables.
3. **Dedicated AI Operational Store**: `crm-ai-agent` owns its own PostgreSQL 17 + `pgvector` database (`crm_ai_agent`) for conversations, runs, steps, tool executions, vector chunks, memories, approvals, usage, evaluations, and audit logs.
4. **Server-Side Security & Tenant Authority**: `company_id`, `user_id`, and permissions are derived strictly from verified JWT claims (`TenantContext`), never from prompt text or LLM tool arguments.
5. **Single Orchestrator First**: Start with one cohesive orchestrator and strongly typed domain tools; do not introduce microservices or multi-agent topologies without demonstrated need.

---

## 2. System Context Diagram

```mermaid
flowchart LR
    User["Business Owner / Employee"] -->|"HTTPS + RS256 JWT"| Dashboard["Bronx CRM Dashboard (Next.js)"]
    Dashboard -->|"Chat / Workflow / Approval API"| Agent["Bronx CRM AI Agent (crm-ai-agent)"]
    Dashboard -->|"Direct Business CRUD"| CRM["Bronx CRM API (../crm :8090)"]

    Agent -->|"Authorized REST Calls (User JWT)"| CRM
    Agent -->|"SQL + pgvector"| AIDB[("AI PostgreSQL 17 + pgvector (:54329)")]
    Agent -->|"Cache / Locks / Rate Limits"| AIRedis[("AI Redis 7.2 (:63799)")]
    Agent -->|"Provider Abstraction"| LLM["LLM Providers (Ollama Cloud / OpenAI / Gemini / Claude)"]
    Agent -.->|"OTLP Traces, Metrics, Logs"| Obs["OpenTelemetry / Grafana / Loki"]
    CRM --> CRMDB[("CRM PostgreSQL 17 + PostGIS (:54323)")]
```

---

## 3. High-Level Component Diagram

```mermaid
flowchart TD
    subgraph Ingress["HTTP / API & Security Layer"]
        Ctrl["Conversation / Agent / Approval Controllers"]
        Sec["Security Filter Chain (RS256 JWT + TenantContext)"]
        Rate["Rate Limiter & Request Validation"]
    end

    subgraph Core["Agentic Core (com.bronx.ai)"]
        Orch["AgentOrchestrator"]
        State["AgentStateMachine & Checkpoint Store"]
        Intent["Intent & Scope Guard"]
        Ctx["ContextBuilder & ContextPolicy"]
        Rag["RAG Pipeline (Ingest / Chunk / Embed / Retrieve)"]
        Mem["MemoryManager (Short / Preference / Company)"]
        Tools["ToolRegistry & CRM Domain Tools"]
        ToolAuth["ToolAuthorizationService"]
        Verify["VerificationService (Read-After-Write)"]
        Appr["ApprovalWorkflowService (Human-in-the-Loop)"]
        Loop["Loop & Budget Guardrails"]
        Prov["LLM Provider Router (Spring AI ChatClient)"]
    end

    subgraph CrossCutting["Cross-Cutting Services"]
        Audit["AuditLogService"]
        Obs["Usage & Observability Recorder"]
        Rel["Resilience (Timeout / Retry / Circuit Breaker)"]
    end

    Ingress --> Orch
    Orch --> State
    Orch --> Intent
    Orch --> Ctx
    Orch --> Loop
    Ctx --> Rag
    Ctx --> Mem
    Orch --> Prov
    Prov --> Tools
    Tools --> ToolAuth
    Tools --> Rel
    Orch --> Appr
    Orch --> Verify
    ToolAuth --> Audit
    Appr --> Audit
    Orch --> Obs
```

---

## 4. Package Structure & Module Dependency Diagram

Root package: `com.bronx.ai`

| Package | Responsibility |
|---|---|
| `common` (`web`, `exception`) | Cross-cutting RFC 7807 `GlobalExceptionHandler` and domain-neutral HTTP/validation exceptions (`ResourceNotFoundException`, `DuplicateDocumentException`) |
| `provider` (`config`, `entity`, `repository`, `service`) | LLM provider abstraction, Ollama Cloud auth customizer, model routing, fallback policies |
| `context` (`dto`, `service`) | `ContextBuilder`, `ContextPolicy`, `ContextCompressor`, `ContextValidator`, prompt templates, token budgets |
| `rag` (`config`, `controller`, `dto`, `entity`, `repository`, `service`) | Document ingestion, tenant-filtered `pgvector` retrieval, source attribution, document/search REST API & DTOs |
| `agent` (`config`, `controller`, `dto`, `entity`, `enums`, `job`, `mapper`, `repository`, `service`, `service.context`, `service.planner`, `service.verification`, `service.verification.impl`) | Thin REST controller, DTOs/snapshots, JPA entities, enums, repositories, mapper, scheduled recovery job, decomposed orchestration/preparation/LLM/finalization/recovery/state-machine services, planning policies, and read-after-write CRM verifiers |
| `memory` (`config`, `controller`, `dto`, `entity`, `enums`, `repository`, `service`) | Short-term conversation memory, long-term user preferences, company memory, TTL & isolation |
| `tools` (`annotation`, `client`, `config`, `controller`, `dto`, `entity`, `enums`, `repository`, `service`, `service.crm`) | Typed Spring AI tools wrapping authorized Bronx CRM REST APIs, `CrmClientProperties`, `BronxCrmClient`, execution audit, and inspection API |
| `security` (`config`, `context`, `dto`, `filter`, `handler`, `service`) | Spring Security filter chain, RS256/RS512 JWT parsing, `TenantContext`, RBAC, `CallerTokenHolder`, `ToolAuthorizationService` |
| `reliability` (`config`, `context`, `dto`, `enums`, `exception`, `service`) | Timeouts, bounded retries, circuit breakers, loop/budget guardrails, idempotency locks |
| `approval` (`config`, `controller`, `dto`, `entity`, `enums`, `job`, `repository`, `service`) | Risk classification, human-in-the-loop approval lifecycle, expiration, escalation queue |
| `observability` (`context`, `controller`, `dto`, `entity`, `filter`, `health`, `repository`, `service`) | Health indicators, OpenTelemetry spans, token/cost usage recording, structured logging |
| `evaluation` (`config`, `controller`, `dto`, `entity`, `enums`, `repository`, `service`, `service.evaluator`, `service.evaluator.impl`) | Automated AI evaluation harness and failure-mode test datasets |
| `conversation` (`controller`, `dto`, `entity`, `enums`, `repository`, `service`) | Conversation and message persistence APIs |
| `audit` (`controller`, `dto`, `entity`, `enums`, `repository`, `service`) | Immutable security and business action audit trail |

```mermaid
flowchart LR
    conversation --> agent
    approval --> agent
    agent --> context
    agent --> memory
    agent --> provider
    agent --> tools
    agent --> reliability
    agent --> approval
    agent --> observability
    agent --> audit
    context --> rag
    context --> memory
    rag --> provider
    tools --> security
    tools --> reliability
    tools --> common
    provider --> common
    security --> common
    observability --> common
```

Dependency rules:
- Controllers depend only on application services, never on JPA repositories directly.
- `tools` must never depend on `agent.service` (prevents cyclic orchestration; `AgentToolExecutionHook` implements `tools.service.ToolExecutionHook`).
- `common`, `security`, and `observability` are foundational and must not depend on domain tool packages.
- `rag` and `memory` must enforce `TenantContext` on every read/write and never accept unverified tenant IDs from LLM inputs.

---

## 5. CRM Integration Architecture

Bronx CRM (`../crm`) enforces RS256 JWT authentication, `token_version` security stamps, two-tier RBAC (`@RequiresPermission`), and `company_id` tenant scoping. `crm-ai-agent` propagates the verified caller's JWT (or scoped downstream credentials where applicable) to CRM REST endpoints so CRM remains the final authorization and business-rule gatekeeper.

```mermaid
sequenceDiagram
    participant U as User / CRM Dashboard
    participant A as crm-ai-agent
    participant Auth as ToolAuthorizationService
    participant CRM as Bronx CRM REST API
    participant V as VerificationService

    U->>A: POST /api/v1/agent/runs (Bearer JWT + Idempotency-Key)
    A->>A: Validate RS256 JWT -> TenantContext (companyId, userId, permissions)
    A->>Auth: Authorize tool + action risk level
    alt High-Risk Write Tool
        A-->>U: 202 WAITING_APPROVAL (approvalId)
        U->>A: POST /api/v1/approvals/{id}/approve (Authorized Approver JWT)
    end
    A->>CRM: Execute authorized CRM API call (Bearer JWT + X-Idempotency-Key)
    CRM-->>A: Typed Business Response (resourceId, status)
    A->>V: Read-after-write GET from CRM API
    V->>CRM: GET /api/v1/{resource}/{id}
    CRM-->>V: Confirmed persisted state
    V-->>A: VerificationResult(VERIFIED)
    A-->>U: Verified Response + Citations + Run Trace ID
```

---

## 6. LLM Provider Abstraction

```mermaid
flowchart TD
    Caller["AgentOrchestrator / RagService"] --> Router["ModelRoutingService"]
    Router --> Policy["Tenant Model Config (ai_model_configs) & Selection Policy"]
    Router --> Fallback["Health & Fallback Guard"]
    Fallback --> Ollama["OllamaProvider (Default: Ollama Cloud API Key / Local)"]
    Fallback -.-> OpenAI["OpenAiProvider (Future Plug-in)"]
    Fallback -.-> Gemini["GeminiProvider (Future Plug-in)"]
    Fallback -.-> Claude["AnthropicProvider (Future Plug-in)"]
    Ollama --> SpringAI["Spring AI ChatClient / ChatModel / EmbeddingModel"]
    OpenAI --> SpringAI
    Gemini --> SpringAI
    Claude --> SpringAI
```

Design notes:
- Phase 0 ships with `spring-ai-starter-model-ollama` plus a `RestClient`/`WebClient` Bearer auth customizer (`BronxAiProviderProperties`) so **Ollama Cloud** (`OLLAMA_API_KEY` + `https://ollama.com`) and local Ollama (`http://localhost:11434`) both work without code changes.
- Additional providers (OpenAI, Google Gemini, Anthropic Claude) are added later behind the same Spring AI `ChatModel` / `ModelRoutingService` contract without changing business logic.
- No hardcoded model names in service code; defaults come from `application.yml` and per-tenant overrides from `ai_model_configs`.

---

## 7. RAG Lifecycle Diagram

```mermaid
flowchart LR
    subgraph Ingestion["Offline / Async Ingestion"]
        Doc["Company Document"] --> Val["Tenant & Format Validator"]
        Val --> Chunk["Deterministic Chunker (Overlap + Metadata)"]
        Chunk --> Embed["EmbeddingModel (Spring AI)"]
        Embed --> Store[("ai_document_chunks (pgvector + company_id)")]
    end

    subgraph Retrieval["Online Query Retrieval"]
        Query["User Query + TenantContext"] --> QEmbed["Query Embedding"]
        QEmbed --> Filter["Vector Search (WHERE company_id = :tenant AND status = ACTIVE)"]
        Filter --> Rerank["Score Threshold & Optional Reranker"]
        Rerank --> Frame["Untrusted Data Framing + Source Citations"]
        Frame --> Ctx["ContextBuilder (Token Budget Enforced)"]
    end
```

---

## 8. Agent Execution Lifecycle (State Machine)

```mermaid
stateDiagram-v2
    [*] --> NEW
    NEW --> PLANNING: Request validated & idempotency registered
    PLANNING --> WAITING_APPROVAL: High-risk write tool planned
    PLANNING --> EXECUTING: Read-only or pre-approved plan
    PLANNING --> FAILED: Policy / scope / budget violation
    WAITING_APPROVAL --> EXECUTING: Authorized human approves
    WAITING_APPROVAL --> FAILED: Rejected, expired, or cancelled
    EXECUTING --> VERIFYING: Tool calls finished
    EXECUTING --> FAILED: Loop / timeout / unrecoverable tool failure
    VERIFYING --> COMPLETED: Read-after-write & invariants verified
    VERIFYING --> FAILED: Verification mismatch or missing evidence
    COMPLETED --> [*]
    FAILED --> [*]
```

---

## 9. Request Lifecycle Summary

1. **Ingress & Authentication**: Validate JWT, bind `TenantContext` (`companyId`, `userId`, roles/permissions), attach correlation IDs (`traceId`, `runId`, `conversationId`).
2. **Idempotency & Run Initialization**: Check `idempotency_key` scoped by `company_id`; create or resume `ai_agent_runs` record in state `NEW`.
3. **Planning & Scope Check**: Classify intent, build bounded context (system rules + framed RAG snippets + scoped memory + conversation history), validate allowed tools.
4. **Approval Gate (if required)**: Transition to `WAITING_APPROVAL` and persist `ai_approvals` record; pause execution until an authorized human approves.
5. **Bounded Execution**: Invoke Spring AI `ChatClient` and authorized CRM tools under iteration, tool-call, retry, latency, and token budgets; checkpoint every step in `ai_agent_steps` and `ai_tool_executions`.
6. **Verification**: Run `VerificationService` (read-after-write CRM checks, business invariants, schema validation) before allowing `COMPLETED`.
7. **Response & Telemetry**: Persist assistant message, token/cost usage (`ai_usage_records`), and audit trail (`ai_audit_logs`); return verified response.

*Note: Only the Foundation bootstrap (Spring Boot app, security baseline, provider config, Flyway schema, and health endpoints) is implemented in Phase 0. Runtime components above are delivered incrementally across Projects 01–10.*
