# Lesson 1: Full System Architecture & Three-App Integration (`crm-dashboard` + `crm` + `crm-agent`)

> **Target Audience**: Developers, AI Engineers, and Architects onboarding to the Bronx CRM AI Platform.  
> **Goal**: Understand how the three repositories (`crm-dashboard`, `crm`, `crm-agent`) connect end-to-end, where every integration boundary lives in code, how authentication and streaming work, and how to configure, run, and modify the full stack.

---

## Lesson Series Index

1. **[FULL_ARCHITECUTRE.md](./01_FULL_ARCHITECUTRE.md)** *(You are here)* — Complete 3-system architecture, topology, auth, SSE streaming, HITL approvals, RAG policy sync, and local setup.
2. **[02_PROJECT_STRUCTURE_AND_CONFIGURATION.md](./02_PROJECT_STRUCTURE_AND_CONFIGURATION.md)** — Modular monolith package layout, dependency boundaries, Java 25 & Spring Boot 4.1.3 conventions, `@ConfigurationProperties`, Flyway, and short-transaction rules.
3. **[03_DESIGN_PATTERNS_IN_PRODUCTION.md](./03_DESIGN_PATTERNS_IN_PRODUCTION.md)** — Production design patterns implemented in `crm-agent` (SPI Hooks, FSM + CAS, Spring AI Advisors, Sealed Results, Strategy Routing, ThreadLocal Propagation, Circuit Breaker, Redis Lua Locks).
4. **[04_RAG_AND_CONTEXT_ENGINEERING.md](./04_RAG_AND_CONTEXT_ENGINEERING.md)** — Document ingestion, Tika extraction, chunking, `768`-dim embeddings, `pgvector` HNSW tenant search, prompt-injection neutralization, token budgeting, and citation normalization.
5. **[05_AI_AGENT_ORCHESTRATION_AND_TOOLS.md](./05_AI_AGENT_ORCHESTRATION_AND_TOOLS.md)** — Durable ReAct orchestration, `IntentClassifier` & `AllowedToolPolicy`, the 27 `@Tool` modules, `ToolExecutionService`, conversation memory, and read-after-write verification.
6. **[06_SYSTEM_DESIGN_SECURITY_AND_RELIABILITY.md](./06_SYSTEM_DESIGN_SECURITY_AND_RELIABILITY.md)** — Zero-trust RSA JWT + `token_version`, RBAC & `TargetUserScoped`, loop/budget guards, HITL separation of duties, Redis lock fencing, OTel trace correlation, and automated evaluations.
7. **[07_AGENT_SCOPE_AND_LIMITATIONS.md](./07_AGENT_SCOPE_AND_LIMITATIONS.md)** — Clear guide to what `crm-agent` supports, what is out-of-scope/unsupported, runtime limits, and concrete security/invalid-question examples.
8. **[08_FUTURE_FEATURES_ROADMAP.md](./08_FUTURE_FEATURES_ROADMAP.md)** — Prioritized backlog of future features (new tools, token streaming, hybrid RAG, dashboard governance UIs, quotas, event-driven sync) with exact extension points.

---

## 1. The Three Systems at a Glance

The Bronx CRM AI Platform is split cleanly into **three cooperating applications** with strict responsibilities so the AI layer never corrupts business truth or bypasses CRM permissions:

| Application | Repository Path | Tech Stack | Default Local Port | Core Responsibility |
|---|---|---|---|---|
| **1. Frontend Dashboard** | `../crm-dashboard` | Next.js `16.2.6`, React `19`, TypeScript `5.7.3`, TanStack Query `5`, Tailwind v4, `pnpm` | `4000` | Human UI: CRM operations, floating **CRM AI** Copilot drawer, inline HITL approval buttons, and `SYSTEM_ADMIN` policy manager (`/super-admin/ai-policies`) |
| **2. Core CRM Backend** | `../crm` | Java `25`, Spring Boot `4.0.5` (parent in `pom.xml`), PostgreSQL `17` + PostGIS, Redis `7.2`, Liquibase | `8090` (or `8091` in dashboard dev config) | **System of Record**: issues RS256/RS512 JWTs, owns customers, products, inventory, orders, invoices, payments, reports, and enforces `@RequiresPermission` |
| **3. AI Agent Platform** | `./` (`crm-agent`) | Java `25`, Spring Boot `4.1.3`, Spring AI `2.0.3`, PostgreSQL `17` + `pgvector`, Redis `7.2`, Flyway | `8095` | **AI Orchestration & RAG**: durable agent runs, ReAct tool calling via `crm` REST APIs, `pgvector` policy RAG, conversation memory, HITL approvals, guardrails, and SSE streaming |

### Why Three Separate Services (and Not Inside `crm`)?

1. **Failure Isolation**: Slow LLM calls (`10s–120s`), vector embeddings, and Apache Tika PDF parsing never tie up `crm` HTTP threads or `crm` database connection pools.
2. **Independent Data Lifecycle**: `crm-agent` owns `13` `ai_*` operational tables (runs, checkpoints, vector chunks, approvals, memories, audit logs, token usage, evaluations) managed by Flyway, while `crm` manages business tables via Liquibase.
3. **Security Defense-in-Depth**: `crm-agent` verifies the caller's JWT and enforces `ToolAuthorizationService` + `ScopePolicyGuard` first, then **forwards the caller's JWT** to `crm` so `crm` remains the final authority on business permissions and data invariants.

---

## 2. Full System Topology & Port Map

> **Need Zoom In / Zoom Out / Pan?** Open [`diagram-viewer.html`](./diagram-viewer.html) in your browser to inspect and zoom every diagram in `docs/lessons/` and `docs/AgentFlow/` interactively (supports mouse-wheel zoom, drag-to-pan, and loading any `.md` file).

```mermaid
flowchart TD
    User["User Browser\n(Owner / Sales / SYSTEM_ADMIN)"] -->|"HTTP :4000"| UI

    subgraph Dashboard["1. crm-dashboard (Next.js 16 :4000)"]
        UI["CRM Pages, CrmAiLauncher\n& /super-admin/ai-policies"]
        Client["lib/api/ai-agent.ts\n(aiCopilotApi & aiPolicyApi)"]
        Proxy["next.config.mjs Rewrites\n/api/v1/*  |  /api/auth/*  |  /api/ai/*"]
        UI --> Client --> Proxy
    end

    Proxy -->|"/api/v1/* & /api/auth/*\n-> :8090"| CrmApi
    Proxy -->|"/api/ai/*\n-> :8095/api/v1/*"| Sec

    subgraph CRM["2. crm (Core CRM Backend :8090)"]
        CrmAuth["Auth & RS512 JWT Issuer\n(.keys/private_key.pem)"]
        CrmApi["Business REST API\n(/v1/orders, invoices, payments, reports, me)"]
        CrmDB[("crm-postgres:17\n:54323 / crm_app")]
        CrmRedis[("crm-redis:7.2\n:63790")]
        CrmAuth --> CrmDB
        CrmApi --> CrmDB
        CrmApi --> CrmRedis
    end

    subgraph Agent["3. crm-agent (AI Platform :8095)"]
        Sec["BronxJwtAuthFilter\n+ TraceCorrelationFilter"]
        Orch["AgentOrchestrator\n+ StateMachine + Verification"]
        Rag["RAG Pipeline\n(Tika + Chunking + pgvector)"]
        Tools["27 @Tools + ToolExecutionService\n+ BronxCrmClient"]
        AgentDB[("crm-ai-postgres:17 pgvector\n:54329 / crm_ai_agent")]
        AgentRedis[("crm-ai-redis:7.2\n:63799")]

        Sec --> Orch
        Orch --> Rag --> AgentDB
        Orch --> Tools
        Orch --> AgentDB
        Orch --> AgentRedis
    end

    Tools -->|"Authorized REST\nBearer JWT + X-Company-Id\n+ Idempotency-Key"| CrmApi
    CrmDB -.->|"scripts/sync-crm-database.sh\n(offline clone)"| AgentDB

    subgraph LLM["4. External / Local AI Providers"]
        ChatLLM["Chat LLM (Spring AI ChatClient)\nGemini / OpenAI / Groq / Ollama Cloud"]
        EmbedLLM["EmbeddingModel (768-dim)\nLocal Ollama (:11434) / OpenAI"]
    end

    Orch --> ChatLLM
    Rag --> EmbedLLM
```

### Infrastructure Port Isolation (ADR-006)

Per [DECISIONS.md](../DECISIONS.md), ports are isolated so `crm` and `crm-agent` run side-by-side on the same workstation without port conflicts:

| Component | `crm` Host Port | `crm-agent` Host Port | Container / Config Source |
|---|---|---|---|
| **Backend HTTP** | `8090` (or `8091`) | `8095` | [application.yml](../../src/main/resources/application.yml#L86-L88) |
| **PostgreSQL** | `54323` (`crm_app`) | `54329` (`crm_ai_agent`) | [docker-compose.yml](../../docker-compose.yml#L11-L12) |
| **Redis** | `63790` | `63799` | [docker-compose.yml](../../docker-compose.yml#L33-L34) |
| **Frontend Next.js** | `4000` | *(same dashboard)* | [package.json](../../../crm-dashboard/package.json#L6) |

---

## 3. How `crm-dashboard` Connects to Both `crm` and `crm-agent`

### 3.1 Same-Origin Proxy Rewrites (`next.config.mjs`)

To avoid browser CORS headaches and hide internal backend URLs, `crm-dashboard` exposes relative paths and forwards them server-side via Next.js fallback rewrites in [next.config.mjs](../../../crm-dashboard/next.config.mjs#L58-L111):

1. `/api/v1/:path*` and `/api/auth/:path*` -> forwarded to `crm` (`NEXT_PUBLIC_API_BACKEND_URL` / `API_BACKEND_URL`, e.g., `http://localhost:8090` or `8091`).
2. `/api/ai/:path*` -> rewritten to `crm-agent`'s `/api/v1/:path*` using `AI_AGENT_BACKEND_URL` (default `http://localhost:8095` in non-production).

Because `/api/ai/agent/runs/stream` is proxied by Next.js directly to `http://localhost:8095/api/v1/agent/runs/stream`, the browser speaks to a single origin (`http://localhost:4000`) while receiving live `text/event-stream` Server-Sent Events (SSE).

> **Also Supported**: Direct browser-to-`8095` calls work too because [SecurityConfig.java](../../src/main/java/com/bronx/ai/security/SecurityConfig.java#L51-L66) and [CorsProperties.java](../../src/main/java/com/bronx/ai/security/CorsProperties.java) configure CORS for `http://localhost:4000` and `http://127.0.0.1:4000`, allowing `Authorization`, `Content-Type`, `Idempotency-Key`, `X-Trace-Id`, `traceparent`, and `X-Company-Id`.

### 3.2 Typed Frontend AI Client (`lib/api/ai-agent.ts`)

All frontend AI calls go through [ai-agent.ts](../../../crm-dashboard/lib/api/ai-agent.ts):
- `buildAiHeaders()` reads `crm_access_token` (from `localStorage` or cookies) and sets `Authorization: Bearer <token>`.
- It also reads `selectedCompanyId` (from `CompanyContext` or `crm_company_id`) and sets `X-Company-Id`.
- `aiCopilotApi.streamRun(...)` generates a unique `Idempotency-Key` (`ui-<uuid>`), sends `POST /api/ai/agent/runs/stream` with `Accept: text/event-stream`, and parses SSE `data:` frames incrementally via `ReadableStreamDefaultReader`.
- `aiCopilotApi.decideApproval(...)` calls `POST /api/ai/approvals/{id}/approve` or `/reject`.
- `aiPolicyApi` exposes full CRUD + `/documents/search` for company policy documents.

### 3.3 Floating Copilot & Admin Policy UI

- **Copilot Launcher**: [crm-ai-launcher.tsx](../../../crm-dashboard/components/ai/crm-ai-launcher.tsx) renders only when `NEXT_PUBLIC_AI_CHATBOT_ENABLED=true`.
- **Copilot Drawer**: [ai-copilot-drawer.tsx](../../../crm-dashboard/components/ai/ai-copilot-drawer.tsx) attaches `uiContext` derived from the active Next.js route (e.g., `/orders/123` -> `{ route: "/orders/123", entityType: "order", entityId: "123" }`), streams steps in real time, renders clickable `entityReferences` links, shows inline Approve/Reject buttons when `state === "WAITING_APPROVAL"`, and supports `confirmScopeChange=true` re-submission.
- **Policy Manager**: [page.tsx](../../../crm-dashboard/app/%28dashboard%29/super-admin/ai-policies/page.tsx) renders [policy-documents-manager.tsx](../../../crm-dashboard/components/ai/policy-documents-manager.tsx), allowing `SYSTEM_ADMIN` to switch companies via `CompanyContext`, upload PDF/DOCX/TXT/text policies, replace files without downtime, delete docs, and test live RAG retrieval scores.

---

## 4. Shared Security & Multi-Tenant Identity Flow

`crm` and `crm-agent` share the **exact same asymmetric RSA public key** (`JWT_PUBLIC_KEY`). Only `crm` holds the private key (`.keys/private_key.pem`) to sign login tokens.

```mermaid
sequenceDiagram
    autonumber
    participant Browser as crm-dashboard
    participant CRM as crm (:8090)
    participant Agent as crm-agent (:8095)
    participant Redis as ai-redis (:63799)

    Browser->>CRM: POST /api/auth/login (username, password)
    CRM-->>Browser: RS512 JWT (sub="42:USER", companyId=1, authorities, tokenVersion=3)
    Browser->>Agent: POST /api/ai/agent/runs/stream (Bearer JWT + X-Company-Id)
    Agent->>Agent: TraceCorrelationFilter binds X-Trace-Id / MDC
    Agent->>Agent: BronxJwtAuthFilter verifies RSA signature, exp, iss, tokenUse
    Agent->>Redis: TokenRevocationService checks token_version (Redis -> DB fallback)
    alt Regular Tenant User (JWT has companyId=1)
        Agent->>Agent: Lock TenantContext.companyId = 1 (ignore spoofed X-Company-Id)
    else Platform SYSTEM_ADMIN (JWT companyId=null + ROLE_SYSTEM_ADMIN)
        Agent->>Agent: Resolve TenantContext.companyId from X-Company-Id header (fail-closed if missing)
    end
    Agent->>Agent: Store raw JWT in CallerTokenHolder (ThreadLocal)
    Agent->>CRM: Tool call -> GET/POST/PATCH /v1/... (Bearer caller JWT + X-Company-Id)
    CRM->>CRM: Verify JWT + @RequiresPermission + CompanyIdResolver
    CRM-->>Agent: ApiResponse<T>
    Agent->>Agent: Finally block clears TenantContextHolder, CallerTokenHolder, MDC
```

### Key Implementation Files

- **JWT Verification & Identity Resolution**: [BronxJwtAuthFilter.java](../../src/main/java/com/bronx/ai/security/BronxJwtAuthFilter.java)
- **Immutable Principal Record**: [TenantContext.java](../../src/main/java/com/bronx/ai/security/TenantContext.java) (`isCompanyAdmin()`, `isCompanyAdminOrHasPermission(...)`)
- **Token Revocation Stamp**: [TokenRevocationService.java](../../src/main/java/com/bronx/ai/security/TokenRevocationService.java) (checks Redis `ai:{companyId}:auth:token-version:{userId}` or `ai:platform:auth:token-version:{userId}`, falling back to `users` / `system_admins` tables)
- **Token Forwarding to CRM**: [CallerTokenHolder.java](../../src/main/java/com/bronx/ai/security/CallerTokenHolder.java) -> read by [BronxCrmClient.java](../../src/main/java/com/bronx/ai/tools/client/BronxCrmClient.java#L58-L101)

> **Security Rule**: Because `BronxCrmClient` forwards the user's own JWT, even if an LLM somehow tried to call a tool, **both** `crm-agent`'s `ToolAuthorizationService` **and** `crm`'s `@RequiresPermission` must allow it.

---

## 5. End-to-End Agent Execution & Live SSE Flow

When a user sends a prompt in `crm-dashboard`, here is the exact lifecycle across all three systems:

```mermaid
sequenceDiagram
    autonumber
    participant UI as AiCopilotDrawer
    participant API as AgentController / AppService
    participant Lock as DistributedLockService (Redis)
    participant Orch as AgentOrchestrator
    participant Plan as IntentClassifier & AllowedToolPolicy
    participant RAG as DocumentRetrievalService (pgvector)
    participant LLM as ModelRoutingService (Spring AI)
    participant Exec as ToolExecutionService
    participant CRM as crm REST API
    participant Ver as VerificationService

    UI->>API: POST /api/ai/agent/runs/stream (Idempotency-Key)
    API->>API: Capture TenantContext, CallerToken, CorrelationContext
    API-->>UI: Open SseEmitter (Virtual Thread started)
    API->>Orch: submitAndExecute(command)
    Orch->>Lock: Acquire ai:{companyId}:lock:idempotency:{key}
    Orch->>Orch: AgentStateMachine.findOrCreateRun() -> NEW -> PLANNING
    Orch-->>UI: SSE event: step.completed (PLANNING)
    Orch->>Plan: IntentClassifier.classify(query, confirmScopeChange)
    Note over Plan: If mixed analytics + write & !confirmScopeChange -> FAILED (scope escalation prompt)
    Orch->>Plan: AllowedToolPolicy filters 27 @Tools by intent
    Orch->>RAG: Retrieve top-K company chunks + MemoryService notes
    Orch->>Orch: ContextBuilder wraps <untrusted_context> & <untrusted_memory>
    Orch->>Orch: Transition PLANNING -> EXECUTING
    Orch->>LLM: ChatClient.call() with AgentCheckpointAdvisor + ScopePolicyContext
    loop ReAct Tool Loop (bounded by LoopGuardProperties)
        LLM->>Exec: Invoke @Tool (e.g. getDashboardSummary or createDraftOrder)
        Exec->>Exec: Validate args -> ScopePolicyGuard -> ToolAuthorizationService -> LoopGuard
        alt High-Risk / Financial Mutation & Not Yet Approved
            Exec-->>Orch: Throw ApprovalRequiredException (aborts ReAct loop)
            Orch-->>UI: 202 / SSE approval.required (WAITING_APPROVAL + pendingApprovalId)
        else Permitted Tool Execution
            Exec->>CRM: BronxCrmClient HTTP + Bearer JWT + Idempotency-Key
            CRM-->>Exec: ApiResponse<T> unwrapped
            Exec-->>LLM: ToolResult.Success(data)
        end
    end
    Orch->>Orch: Transition EXECUTING -> VERIFYING
    Orch->>Ver: Read-after-write GET on CRM for every write tool
    Ver->>CRM: GET /v1/orders/{id} (or invoice/payment)
    CRM-->>Ver: Confirmed CRM state
    Orch->>Orch: StructuredOutputValidator sanitizes citations & output
    Orch->>Orch: Persist AiConversation messages + Transition VERIFYING -> COMPLETED
    Orch-->>UI: SSE run.completed (answer, entityReferences, citations, traceId)
```

---

## 6. Database Integration: Option B (Cloned CRM Snapshot + AI Tables)

Per **ADR-002** in [DECISIONS.md](../DECISIONS.md), `crm-agent` uses a dedicated PostgreSQL 17 container (`crm-ai-postgres:17-pgvector-postgis` on port `54329`) built from [Dockerfile.postgres](../../Dockerfile.postgres):

1. **13 AI Operational Tables** (`ai_*`): Owned by `crm-agent` and versioned via Flyway (`V1` through `V6` in `src/main/resources/db/migration/`).
2. **128 Cloned CRM Tables**: Cloned from `crm-postgres` (`crm_app`) into `crm_ai_agent` so `crm-agent` can validate `token_version` (`users` / `system_admins`), run offline analytics/research, and keep tenant IDs aligned without putting load on `crm`'s live database.
3. **Live Writes Still Go Through `crm` APIs**: Any business mutation (`createDraftOrder`, `updateOrderStatus`, `createInvoiceFromOrder`, `voidInvoice`, `createPayment`) **always** calls `crm` over HTTP (`BronxCrmClient`)—never SQL directly against `crm_app` or cloned CRM tables.
4. **Re-Syncing CRM Snapshot Safely**: Run [`scripts/sync-crm-database.sh`](../../scripts/sync-crm-database.sh). It uses `pg_dump --exclude-table='ai_*'`, refreshing CRM tables without touching `ai_*` operational tables.

---

## 7. Step-by-Step: How to Configure, Run, and Verify All 3 Projects

### Step 1: Start `crm` (Core CRM Backend)

Ensure `crm` is running on port `8090` (or `8091`) with its RSA keys generated (`.keys/public_key.pem` & `.keys/private_key.pem`). See [crm/README.md](../../../crm/README.md).

### Step 2: Configure `crm-agent` `.env`

In `crm-agent/.env` (untracked):
1. Copy the **base64 RSA public key** from `crm` into `JWT_PUBLIC_KEY=...` (must match `crm`'s `JWT_PUBLIC_KEY`, and `JWT_ISSUER=crm-app`).
2. Point `CRM_API_BASE_URL=http://localhost:8090/api` (or `8091/api` depending on where `crm` listens).
3. Configure your LLM provider:
   - **Chat (`AI_CHAT_PROVIDER=openai`)**: Set `OPENAI_BASE_URL` (default `https://generativelanguage.googleapis.com/v1beta/openai`), `OPENAI_API_KEY`, and `OPENAI_CHAT_MODEL`.
   - **Embeddings (`AI_EMBEDDING_PROVIDER=ollama`)**: Ensure local Ollama (`http://localhost:11434`) has `nomic-embed-text` pulled (`ollama pull nomic-embed-text`) — or set `AI_EMBEDDING_PROVIDER=openai` with `OPENAI_EMBEDDING_MODEL=gemini-embedding-001` (`768` dimensions to match `vector(768)` in `ai_document_chunks`).
4. Ensure `CORS_ALLOWED_ORIGINS=http://localhost:4000,http://127.0.0.1:4000`.

### Step 3: Start `crm-agent` Infrastructure & App

```bash
# 1. Start PostgreSQL 17 (pgvector) on :54329 and Redis 7.2 on :63799
docker compose up -d postgres redis

# 2. (Optional) Sync latest CRM companies/users/data into crm_ai_agent
./scripts/sync-crm-database.sh

# 3. Run crm-agent on :8095 (Flyway runs V1..V6 automatically)
./mvnw spring-boot:run -Dspring-boot.run.profiles=dev
```

Verify health:
```bash
curl -s http://localhost:8095/actuator/health | jq
```

### Step 4: Configure & Run `crm-dashboard` (`:4000`)

In `crm-dashboard/.env.development` (or `.env`):
```dotenv
NEXT_PUBLIC_API_BACKEND_URL=http://localhost:8090
NEXT_PUBLIC_AI_CHATBOT_ENABLED=true
NEXT_PUBLIC_AI_AGENT_URL=http://localhost:8095
AI_AGENT_BACKEND_URL=http://localhost:8095
```
Start the dashboard:
```bash
pnpm dev
```
Open `http://localhost:4000`:
- Log in via `crm`.
- Click the floating **CRM AI** button (bottom-right) to test SSE chat, tool calls, and HITL approvals.
- Log in as `SYSTEM_ADMIN` and visit `http://localhost:4000/super-admin/ai-policies` to upload company policy PDFs (sample policies live in [docs/policies/](../policies/)) and test RAG retrieval.

---

## 8. Common Integration Troubleshooting

| Symptom | Likely Cause | Where to Check |
|---|---|---|
| `401 Unauthorized` on `/api/ai/*` | `JWT_PUBLIC_KEY` mismatch or empty, or `JWT_ISSUER` mismatch, or `X-Company-Id` missing for `SYSTEM_ADMIN` | [BronxJwtAuthFilter.java](../../src/main/java/com/bronx/ai/security/BronxJwtAuthFilter.java), [application.yml](../../src/main/resources/application.yml#L139-L144) |
| `403 Forbidden` when calling a tool | Caller lacks CRM permission in JWT (`ORDER:READ`, `REPORT:READ`, etc.) or non-admin passed another user's `targetUserId` | [ToolAuthorizationService.java](../../src/main/java/com/bronx/ai/security/ToolAuthorizationService.java), `crm` role permissions |
| `502` or connection refused from `crm-dashboard` `/api/ai/*` | `crm-agent` not running on `8095` or `AI_AGENT_BACKEND_URL` misconfigured | [next.config.mjs](../../../crm-dashboard/next.config.mjs#L94-L106) |
| RAG search fails with dimension error | Embedding model output dimension != `768` (`RAG_EMBEDDING_DIMENSIONS`) | [EmbeddingService.java](../../src/main/java/com/bronx/ai/rag/embedding/EmbeddingService.java#L90-L95), [application.yml](../../src/main/resources/application.yml#L153-L155) |
| CRM tools return `RETRYABLE_ERROR` (`circuitOpen: true`) | `CRM_API_BASE_URL` unreachable or `crm` returning 5xx | [BronxCrmClient.java](../../src/main/java/com/bronx/ai/tools/client/BronxCrmClient.java), [CrmCircuitBreaker.java](../../src/main/java/com/bronx/ai/reliability/CrmCircuitBreaker.java) |
