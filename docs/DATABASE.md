# DATABASE.md — AI Platform Database Architecture

## 1. Database Architecture & Cloned CRM Snapshot (Option B)

`crm-ai-agent` uses a dedicated PostgreSQL 17 database (`crm_ai_agent`) running in a customized container (`crm-ai-postgres:17-pgvector-postgis`) with `pgvector`, `postgis`, and `pgcrypto` installed.

Per **ADR-002 (Option B)**, to ensure `crm-ai-agent` operates as an independent research project without affecting ongoing development in `../crm`, all CRM tables, sequences, foreign keys, and existing data were cloned directly from the CRM database (`crm_app`).

| Relation Domain | Origin | Scope | Management |
|---|---|---|---|
| **CRM Business Tables** (`products`, `companies`, `users`, `orders`, `invoices`, etc. — 128 tables) | `crm-postgres:crm_app` | Cloned schema & snapshot data | Synchronized via [`scripts/sync-crm-database.sh`](../scripts/sync-crm-database.sh) |
| **AI Operational Tables** (`ai_conversations`, `ai_messages`, `ai_documents`, `ai_document_chunks`, `ai_approvals`, etc. — 13 tables) | `crm-ai-agent` | AI state, vector search, memories, approvals, audit | Managed by Flyway (`src/main/resources/db/migration/`) |

Rules:
- All tenant-owned tables use `company_id BIGINT NOT NULL` matching `companies.id`.
- The AI Agent can read CRM tables directly for RAG document chunking, prompt context, and analytics without putting load on the live CRM backend.
- The script [`scripts/sync-crm-database.sh`](../scripts/sync-crm-database.sh) allows re-syncing from `crm_app` at any time without dropping or damaging `ai_*` operational tables.

---

## 2. Entity-Relationship Diagram (Mermaid ERD)

```mermaid
erDiagram
    ai_model_configs {
        uuid id PK
        bigint company_id "NULL for platform default"
        varchar provider
        varchar model_name
        varchar purpose
        boolean is_default
        boolean enabled
        integer max_tokens
        numeric temperature
        jsonb settings
        timestamptz created_at
        timestamptz updated_at
    }

    ai_conversations {
        uuid id PK
        bigint company_id
        bigint user_id
        varchar title
        varchar status
        jsonb metadata
        timestamptz created_at
        timestamptz updated_at
    }

    ai_messages {
        uuid id PK
        bigint company_id
        uuid conversation_id FK
        varchar role
        text content
        integer token_count
        jsonb citations
        jsonb metadata
        timestamptz created_at
    }

    ai_agent_runs {
        uuid id PK
        bigint company_id
        bigint user_id
        uuid conversation_id FK
        varchar idempotency_key
        varchar state
        varchar intent
        varchar verification_status
        integer iteration_count
        integer tool_call_count
        text error_message
        jsonb request_payload
        jsonb response_payload
        bigint version
        timestamptz started_at
        timestamptz completed_at
        timestamptz created_at
        timestamptz updated_at
    }

    ai_agent_steps {
        uuid id PK
        bigint company_id
        uuid run_id FK
        integer step_number
        varchar step_type
        varchar status
        jsonb input_payload
        jsonb output_payload
        integer latency_ms
        text error_message
        timestamptz created_at
    }

    ai_tool_executions {
        uuid id PK
        bigint company_id
        uuid run_id FK
        uuid step_id FK
        varchar tool_name
        varchar risk_level
        varchar status
        varchar idempotency_key
        jsonb request_payload
        jsonb response_payload
        varchar verification_status
        integer retry_count
        integer latency_ms
        text error_message
        timestamptz created_at
    }

    ai_documents {
        uuid id PK
        bigint company_id
        varchar source_type
        varchar source_ref
        varchar title
        varchar content_hash
        varchar status
        jsonb metadata
        bigint uploaded_by
        timestamptz created_at
        timestamptz updated_at
    }

    ai_document_chunks {
        uuid id PK
        bigint company_id
        uuid document_id FK
        integer chunk_index
        text content
        integer token_count
        vector embedding "vector(768)"
        jsonb metadata
        timestamptz created_at
    }

    ai_memories {
        uuid id PK
        bigint company_id
        bigint user_id "NULL for company-level"
        varchar scope
        varchar memory_key
        text content
        numeric confidence
        timestamptz expires_at
        boolean active
        timestamptz created_at
        timestamptz updated_at
    }

    ai_approvals {
        uuid id PK
        bigint company_id
        uuid run_id FK
        bigint requested_by
        bigint decided_by
        varchar action_type
        varchar risk_level
        varchar status
        jsonb proposed_payload
        text decision_reason
        timestamptz expires_at
        timestamptz decided_at
        timestamptz created_at
    }

    ai_audit_logs {
        uuid id PK
        bigint company_id
        bigint actor_user_id
        uuid run_id
        varchar event_type
        varchar resource_type
        varchar resource_id
        varchar outcome
        varchar ip_address
        jsonb details
        timestamptz created_at
    }

    ai_usage_records {
        uuid id PK
        bigint company_id
        bigint user_id
        uuid run_id FK
        varchar provider
        varchar model_name
        varchar operation_type
        integer prompt_tokens
        integer completion_tokens
        integer total_tokens
        numeric estimated_cost_usd
        integer latency_ms
        timestamptz created_at
    }

    ai_evaluations {
        uuid id PK
        bigint company_id "NULL for global benchmark"
        varchar dataset_name
        varchar test_case_id
        varchar category
        varchar provider
        varchar model_name
        boolean passed
        numeric score
        jsonb metrics
        text failure_reason
        timestamptz executed_at
    }

    ai_conversations ||--o{ ai_messages : "has"
    ai_conversations ||--o{ ai_agent_runs : "spawns"
    ai_agent_runs ||--o{ ai_agent_steps : "checkpoints"
    ai_agent_runs ||--o{ ai_tool_executions : "invokes"
    ai_agent_steps ||--o{ ai_tool_executions : "records"
    ai_agent_runs ||--o{ ai_approvals : "requests"
    ai_agent_runs ||--o{ ai_usage_records : "consumes"
    ai_documents ||--o{ ai_document_chunks : "splits into"
```

---

## 3. Core Tables, Tenant Ownership & Constraints

All 13 tables are created in Flyway migration `V1__baseline_ai_platform_schema.sql`:

1. **`ai_model_configs`**: Per-company or platform-default (`company_id IS NULL`) LLM provider and model routing config. Constraints: `purpose IN ('CHAT', 'EMBEDDING', 'RERANKING')`, partial unique indexes ensuring at most one default enabled config per `(company_id, purpose)` and platform default per `purpose`.
2. **`ai_conversations`**: Tenant-scoped chat sessions (`company_id NOT NULL`, `user_id NOT NULL`, `status IN ('ACTIVE', 'ARCHIVED')`).
3. **`ai_messages`**: Ordered messages inside a conversation (`role IN ('USER', 'ASSISTANT', 'SYSTEM', 'TOOL')`), storing source citations in `JSONB`.
4. **`ai_agent_runs`**: Top-level execution state machine record (`state IN ('NEW', 'PLANNING', 'WAITING_APPROVAL', 'EXECUTING', 'VERIFYING', 'COMPLETED', 'FAILED')`), with `UNIQUE (company_id, idempotency_key)` when `idempotency_key IS NOT NULL`, `@Version` optimistic locking, and `trace_id` correlation (`V5`).
5. **`ai_agent_steps`**: Ordered execution checkpoints (`UNIQUE (run_id, step_number)`) enabling deterministic auditing and crash recovery.
6. **`ai_tool_executions`**: Full log of every CRM tool call (masked payloads, latency, retry count, verification status, optional `idempotency_key`).
7. **`ai_documents`**: Metadata and deduplication hash (`UNIQUE (company_id, content_hash)` plus partial unique `uq_ai_documents_global_hash` for `company_id IS NULL`) supporting both tenant-scoped and platform-global RAG documents (`status IN ('PENDING', 'ACTIVE', 'FAILED', 'DELETED')`).
8. **`ai_document_chunks`**: Text chunks and `vector(768)` embeddings with `ON DELETE CASCADE` from `ai_documents` and nullable `company_id` (`company_id = :id` for private company chunks or `NULL` for shared global chunks) for scoped similarity search.
9. **`ai_memories`**: Short-term, user-preference, and company-level memory (`scope IN ('USER_PREFERENCE', 'COMPANY', 'CONVERSATION_SUMMARY')`), with `expires_at` TTL and `CHECK` preventing `USER_PREFERENCE` records without `user_id`.
10. **`ai_approvals`**: Human-in-the-loop approval records (`status IN ('PENDING', 'APPROVED', 'REJECTED', 'EXPIRED', 'CANCELLED')`, enforcing server-side separation of duties via DB check constraint `chk_ai_approvals_no_self_decision` — `decided_by IS NULL OR decided_by <> requested_by` — alongside `ApprovalService` self-approval denial and `decided_by IS NOT NULL` on `APPROVED`/`REJECTED`).
11. **`ai_audit_logs`**: Append-only security and governance audit trail (`company_id`, `actor_user_id`, `trace_id`, `event_type`, `outcome`, sanitized `details`).
12. **`ai_usage_records`**: Token counts, latency, `trace_id`, and estimated USD cost per model call for cost governance and tenant quotas.
13. **`ai_evaluations`**: Repeatable benchmark/evaluation run results across all 10 failure-mode categories.

---

## 4. Vector Storage (`pgvector`)

- Extension enabled via `CREATE EXTENSION IF NOT EXISTS vector;` in `V1__baseline_ai_platform_schema.sql`.
- Column: `ai_document_chunks.embedding vector(768)` (compatible with Ollama embedding models such as `nomic-embed-text`).
- Index: HNSW cosine-distance index (`CREATE INDEX idx_ai_document_chunks_embedding_hnsw ON ai_document_chunks USING hnsw (embedding vector_cosine_ops);`) plus B-tree index on `(company_id, document_id)` for fast tenant pre-filtering.
- Dimension note: If a different embedding model dimension (e.g., `1536` for OpenAI `text-embedding-3-small`) is selected in Project 01, a versioned Flyway migration will update the vector column and rebuild the HNSW index.

---

## 5. Indexing Strategy

Every tenant-scoped table has composite leading `company_id` indexes aligned with actual access patterns:
- `ai_conversations (company_id, user_id, updated_at DESC)`
- `ai_messages (company_id, conversation_id, created_at ASC)` and `(company_id, conversation_id, created_at DESC)` (`V3` working-memory window)
- `ai_agent_runs (company_id, state, created_at DESC)` + partial unique `(company_id, idempotency_key)` + partial `(state, updated_at ASC)` (`V2`) + partial `(company_id, trace_id)` (`V5`)
- `ai_agent_steps (company_id, run_id, step_number ASC)`
- `ai_tool_executions (company_id, run_id, created_at ASC)` and `(company_id, tool_name, created_at DESC)`
- `ai_documents (company_id, status, updated_at DESC)` and partial `(status, updated_at DESC) WHERE company_id IS NULL` (`V7`)
- `ai_document_chunks (company_id, document_id, chunk_index ASC)` + partial `(document_id, chunk_index ASC) WHERE company_id IS NULL` (`V7`) + HNSW vector index
- `ai_memories (company_id, scope, user_id, active)` + partial index on `expires_at` + active-key unique indexes `uq_ai_memories_active_user_key` & `uq_ai_memories_active_company_key` (`V3`)
- `ai_approvals (company_id, status, expires_at)`
- `ai_audit_logs (company_id, created_at DESC)`, `(company_id, event_type, created_at DESC)`, and partial `(company_id, trace_id)` (`V5`)
- `ai_usage_records (company_id, created_at DESC)` and partial `(company_id, trace_id)` (`V5`)
- `ai_evaluations (dataset_name, category, executed_at DESC)` and `(company_id, dataset_name, executed_at DESC)` (`V6` tenant evaluation queries)

---

## 6. Migration History

| Version | File | Summary |
|---|---|---|
| `V1` | `V1__baseline_ai_platform_schema.sql` | Enables `pgvector` (`vector` extension) and creates all 13 `ai_*` tables, constraints, and indexes. |
| `V2` | `V2__agent_run_recovery_columns.sql` | Adds `request_payload` JSONB, `response_payload` JSONB, `version` (`@Version`), and `idx_ai_agent_runs_stale_recovery` on `ai_agent_runs`. |
| `V3` | `V3__memory_upsert_constraints.sql` | Adds active-key partial unique upsert indexes (`uq_ai_memories_active_user_key`, `uq_ai_memories_active_company_key`) and `idx_ai_messages_company_conv_recent`. |
| `V4` | `V4__approval_separation_of_duties.sql` | Adds `chk_ai_approvals_no_self_decision` (`decided_by IS NULL OR decided_by <> requested_by`) on `ai_approvals` to enforce proposer ≠ approver separation of duties at the database layer. |
| `V5` | `V5__trace_correlation_columns.sql` | Adds nullable `trace_id VARCHAR(64)` columns and partial `(company_id, trace_id)` indexes to `ai_agent_runs`, `ai_audit_logs`, and `ai_usage_records`. |
| `V6` | `V6__evaluation_company_index.sql` | Adds `idx_ai_evaluations_company_dataset_executed` (`(company_id, dataset_name, executed_at DESC)`) on `ai_evaluations` for tenant-scoped evaluation listings and summaries. |
| `V7` | `V7__global_rag_documents.sql` | Allows nullable `company_id` on `ai_documents` and `ai_document_chunks` with positive-ID checks and partial indexes/uniqueness (`uq_ai_documents_global_hash`) for shared platform-global baseline documents. |
