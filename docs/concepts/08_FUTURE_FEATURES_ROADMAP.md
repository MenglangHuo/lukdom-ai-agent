# Lesson 8: Future Features & Extension Roadmap

> **Goal**: A practical engineering backlog of **future features** to build next across `crm-agent`, `crm`, and `crm-dashboard`—organized by priority, business value, and **exact codebase extension points** so any developer can pick up a feature and start coding immediately.

---

## Priority Overview

| Tier | Focus Area | Key Value |
|---|---|---|
| **Tier 1** | CRM Domain & Tool Expansion | More read-only analytics + additional verified CRM write workflows |
| **Tier 2** | Streaming, Hybrid RAG & Multi-Provider Resilience | Token-by-token UI typing, keyword+vector Hybrid RAG, automatic LLM failover |
| **Tier 3** | Dashboard Governance UIs & Tenant Quotas | Admin UIs for Approvals, Usage/Cost, Audit Logs, Evaluations, plus rate/budget quotas |
| **Tier 4** | Event-Driven Sync & Proactive Intelligence | Real-time CRM-to-AI sync, scheduled digest alerts, auto-extracted user preferences |

---

## Tier 1: High-Value CRM Domain & Tool Expansion

### 1.1 Additional Read-Only Analytics & CRM Tools
Currently `crm-agent` has `27` `@Tool`s across `8` domains ([ToolRegistry.java](../../src/main/java/com/bronx/ai/tools/ToolRegistry.java)). High-impact additions:
- **`SupplierTools` & `WarehouseTools`**: Search suppliers, supplier returns, warehouse transfers, and stock per warehouse.
- **`AgingAndReceivablesTools`**: Overdue invoice aging buckets (`30/60/90` days) and customer credit utilization summaries.
- **How to implement**:
  1. Add new `CrmToolModule` `@Component` under `com.bronx.ai.tools.<domain>`.
  2. Call existing `../crm` REST endpoints via [BronxCrmClient.java](../../src/main/java/com/bronx/ai/tools/client/BronxCrmClient.java).
  3. Update [AllowedToolPolicy.java](../../src/main/java/com/bronx/ai/agent/planner/AllowedToolPolicy.java) (since they are `READ_ONLY`, they are automatically available to `CRM_QA` and `ANALYTICS_REPORTING`).

### 1.2 Customer & Inventory Write Tools (+ Paired Verifiers)
- **What's missing today**: Creating/updating customers, updating product prices/SKUs, or submitting stock adjustments.
- **How to implement**:
  1. Add `@Tool` methods with `ToolRiskLevel.HIGH_RISK_WRITE` and `requiresIdempotencyKey = true`.
  2. Add corresponding `WriteToolVerifier` beans in `com.bronx.ai.agent.verification` (reusing [CrmVerificationSupport.java](../../src/main/java/com/bronx/ai/agent/verification/CrmVerificationSupport.java))—remember [`VerificationService`](../../src/main/java/com/bronx/ai/agent/verification/VerificationService.java) fails closed if a write tool has no verifier!
  3. Extend `AgentIntent` / [IntentClassifier.java](../../src/main/java/com/bronx/ai/agent/planner/IntentClassifier.java) and [AllowedToolPolicy.java](../../src/main/java/com/bronx/ai/agent/planner/AllowedToolPolicy.java).

---

## Tier 2: Token Streaming, Hybrid RAG & Multi-Provider Failover

### 2.1 Token-by-Token LLM Streaming over SSE
- **Current behavior**: `POST /api/v1/agent/runs/stream` ([AgentController.java](../../src/main/java/com/bronx/ai/agent/api/AgentController.java)) streams lifecycle step events (`run.started`, `step.completed`, `approval.required`, `run.completed`), then sends the complete final `answer` at `run.completed`.
- **Future upgrade**: Use Spring AI `ChatClient.prompt(...).stream().chatResponse()` for the final synthesis turn to emit `token.delta` SSE events into [AgentRunStreamBroker.java](../../src/main/java/com/bronx/ai/agent/orchestrator/AgentRunStreamBroker.java) and render incremental typing in [ai-copilot-drawer.tsx](../../../crm-dashboard/components/ai/ai-copilot-drawer.tsx), while still running `StructuredOutputValidator` before final persistence.

### 2.2 Hybrid RAG (pgvector Cosine + PostgreSQL Full-Text `tsvector` + Reranking)
- **Why**: Pure vector similarity can miss exact SKU codes, invoice numbers, or policy section codes (`POL-004`).
- **How to implement**:
  1. Add a Flyway `V7__rag_hybrid_fts.sql` adding a generated `tsvector` column + GIN index on `ai_document_chunks.content`.
  2. Update [DocumentVectorStore.java](../../src/main/java/com/bronx/ai/rag/retrieval/DocumentVectorStore.java) to combine vector cosine rank and `ts_rank_cd` via **Reciprocal Rank Fusion (RRF)** (`WHERE company_id = :companyId`).
  3. Activate `ModelPurpose.RERANKING` (already defined in [AiModelConfig.java](../../src/main/java/com/bronx/ai/provider/AiModelConfig.java)!) to re-score top-20 hybrid candidates down to top-5.

### 2.3 Automatic Multi-Provider LLM Failover & Native Anthropic Adapter
- **Current behavior**: [ModelRoutingService.java](../../src/main/java/com/bronx/ai/provider/ModelRoutingService.java) resolves one active `ChatModel` per company (`ai_model_configs` or `.env`).
- **Future upgrade**:
  1. Add `spring-ai-starter-model-anthropic` to [pom.xml](../../pom.xml) behind `ModelRoutingService`.
  2. Support ordered fallback chains per tenant (e.g., `Gemini -> OpenAI -> Ollama Cloud`) when the primary provider returns `429` or `503`.

---

## Tier 3: Dashboard Governance UIs, Quotas & Rate Limiting

### 3.1 Dedicated `crm-dashboard` Pages for Existing `crm-agent` APIs
`crm-agent` **already exposes** these REST APIs, which do not yet have dedicated admin pages in `crm-dashboard`:
- **Approval Queue Page (`/approvals`)**: Backed by `GET /api/v1/approvals` + `/approve`, `/reject`, `/cancel` ([ApprovalController.java](../../src/main/java/com/bronx/ai/approval/api/ApprovalController.java)) so managers can review all pending AI proposals across employees in one table.
- **AI Usage & Cost Dashboard (`/super-admin/ai-usage`)**: Backed by `GET /api/v1/usage` ([UsageController.java](../../src/main/java/com/bronx/ai/observability/api/UsageController.java)) showing token consumption and estimated USD cost per tenant/model.
- **AI Audit Log & Evaluation Console**: Backed by `GET /api/v1/audit-logs` ([AuditLogController.java](../../src/main/java/com/bronx/ai/audit/api/AuditLogController.java)) and `/api/v1/evaluations/*` ([EvaluationController.java](../../src/main/java/com/bronx/ai/evaluation/api/EvaluationController.java)).

### 3.2 Tenant Token Quotas & Redis API Rate Limiting
- **Monthly / Daily Token Quotas**: Query aggregated `total_tokens` / `estimated_cost_usd` from `ai_usage_records` (or Redis counter `ai:{companyId}:quota:tokens:{yyyyMM}`) before starting a run in [AgentOrchestrator.java](../../src/main/java/com/bronx/ai/agent/orchestrator/AgentOrchestrator.java), returning `429 Too Many Requests` when exceeded.
- **Per-User / Per-Tenant Rate Limiter**: Add a Redis token-bucket filter (mirroring `crm`'s rate limiter) on `/api/v1/agent/runs*` and `/api/v1/documents/upload`.

### 3.3 CI/CD Automated Evaluation Gate & Live OTLP Stack
- Wire `POST /api/v1/evaluations/run` into GitHub Actions as a release gate (failing builds if pass rate drops below `EVALUATION_PASS_THRESHOLD=0.85`).
- Enable `OTEL_TRACING_ENABLED=true` in [application.yml](../../src/main/resources/application.yml#L100-L116) pointing to Grafana Tempo / Prometheus / Loki alongside `crm`.

---

## Tier 4: Event-Driven Sync & Proactive AI Workflows

1. **Event-Driven CRM Sync (Replacing Manual Snapshot Script)**:
   - Instead of manually running [`scripts/sync-crm-database.sh`](../../scripts/sync-crm-database.sh), publish domain events from `../crm` (via Redis Streams / Kafka / Debezium CDC) to keep `crm_ai_agent` reference tables and product catalog embeddings fresh automatically.
2. **Proactive Scheduled AI Briefings & Alerts**:
   - Scheduled jobs (`@Scheduled`) that generate daily morning summaries for company owners (low stock, overdue invoices, pending approvals) and push them to `crm-dashboard` via `crm`'s push notification service.
3. **Suggested Memory Extraction**:
   - Detect repeated user preferences across conversations (e.g., *"Always group by warehouse"*) and offer a one-click prompt in `crm-dashboard` to save it via `PUT /api/v1/memories/preferences`.
