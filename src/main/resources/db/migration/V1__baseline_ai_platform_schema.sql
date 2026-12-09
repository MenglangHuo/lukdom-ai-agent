-- =============================================================================
-- V1__baseline_ai_platform_schema.sql
-- Bronx CRM AI Platform (crm-ai-agent) — Baseline Operational & Vector Schema
-- =============================================================================

CREATE EXTENSION IF NOT EXISTS pgcrypto;
CREATE EXTENSION IF NOT EXISTS vector;

-- 1. Model configurations (per-company or platform default when company_id IS NULL)
CREATE TABLE ai_model_configs (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    company_id      BIGINT,
    provider        VARCHAR(50) NOT NULL,
    model_name      VARCHAR(150) NOT NULL,
    purpose         VARCHAR(30) NOT NULL,
    is_default      BOOLEAN NOT NULL DEFAULT FALSE,
    enabled         BOOLEAN NOT NULL DEFAULT TRUE,
    max_tokens      INTEGER,
    temperature     NUMERIC(3, 2),
    settings        JSONB NOT NULL DEFAULT '{}'::jsonb,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT chk_ai_model_configs_purpose
        CHECK (purpose IN ('CHAT', 'EMBEDDING', 'RERANKING')),
    CONSTRAINT chk_ai_model_configs_provider
        CHECK (provider IN ('OLLAMA', 'OPENAI', 'GEMINI', 'ANTHROPIC')),
    CONSTRAINT chk_ai_model_configs_temperature
        CHECK (temperature IS NULL OR (temperature >= 0.00 AND temperature <= 2.00)),
    CONSTRAINT chk_ai_model_configs_max_tokens
        CHECK (max_tokens IS NULL OR max_tokens > 0)
);

CREATE UNIQUE INDEX uq_ai_model_configs_company_default
    ON ai_model_configs (company_id, purpose)
    WHERE company_id IS NOT NULL AND is_default = TRUE AND enabled = TRUE;

CREATE UNIQUE INDEX uq_ai_model_configs_platform_default
    ON ai_model_configs (purpose)
    WHERE company_id IS NULL AND is_default = TRUE AND enabled = TRUE;

CREATE INDEX idx_ai_model_configs_company_purpose
    ON ai_model_configs (company_id, purpose, enabled);

-- 2. Conversations (strictly tenant-owned)
CREATE TABLE ai_conversations (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    company_id      BIGINT NOT NULL,
    user_id         BIGINT NOT NULL,
    title           VARCHAR(255),
    status          VARCHAR(30) NOT NULL DEFAULT 'ACTIVE',
    metadata        JSONB NOT NULL DEFAULT '{}'::jsonb,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT chk_ai_conversations_status
        CHECK (status IN ('ACTIVE', 'ARCHIVED'))
);

CREATE INDEX idx_ai_conversations_company_user_updated
    ON ai_conversations (company_id, user_id, updated_at DESC);

-- 3. Conversation messages
CREATE TABLE ai_messages (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    company_id      BIGINT NOT NULL,
    conversation_id UUID NOT NULL REFERENCES ai_conversations (id) ON DELETE CASCADE,
    role            VARCHAR(30) NOT NULL,
    content         TEXT NOT NULL,
    token_count     INTEGER,
    citations       JSONB NOT NULL DEFAULT '[]'::jsonb,
    metadata        JSONB NOT NULL DEFAULT '{}'::jsonb,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT chk_ai_messages_role
        CHECK (role IN ('USER', 'ASSISTANT', 'SYSTEM', 'TOOL'))
);

CREATE INDEX idx_ai_messages_company_conv_created
    ON ai_messages (company_id, conversation_id, created_at ASC);

-- 4. Agent runs (persistent execution state machine)
CREATE TABLE ai_agent_runs (
    id                  UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    company_id          BIGINT NOT NULL,
    user_id             BIGINT NOT NULL,
    conversation_id     UUID REFERENCES ai_conversations (id) ON DELETE SET NULL,
    idempotency_key     VARCHAR(128),
    state               VARCHAR(32) NOT NULL DEFAULT 'NEW',
    intent              VARCHAR(100),
    verification_status VARCHAR(32) NOT NULL DEFAULT 'NOT_REQUIRED',
    iteration_count     INTEGER NOT NULL DEFAULT 0,
    tool_call_count     INTEGER NOT NULL DEFAULT 0,
    error_message       TEXT,
    started_at          TIMESTAMPTZ,
    completed_at        TIMESTAMPTZ,
    created_at          TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at          TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT chk_ai_agent_runs_state
        CHECK (state IN ('NEW', 'PLANNING', 'WAITING_APPROVAL', 'EXECUTING', 'VERIFYING', 'COMPLETED', 'FAILED')),
    CONSTRAINT chk_ai_agent_runs_verification_status
        CHECK (verification_status IN ('NOT_REQUIRED', 'PENDING', 'VERIFIED', 'FAILED')),
    CONSTRAINT chk_ai_agent_runs_counts
        CHECK (iteration_count >= 0 AND tool_call_count >= 0)
);

CREATE UNIQUE INDEX uq_ai_agent_runs_company_idempotency
    ON ai_agent_runs (company_id, idempotency_key)
    WHERE idempotency_key IS NOT NULL;

CREATE INDEX idx_ai_agent_runs_company_state_created
    ON ai_agent_runs (company_id, state, created_at DESC);

CREATE INDEX idx_ai_agent_runs_company_conversation
    ON ai_agent_runs (company_id, conversation_id, created_at DESC);

-- 5. Agent execution checkpoints / steps
CREATE TABLE ai_agent_steps (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    company_id      BIGINT NOT NULL,
    run_id          UUID NOT NULL REFERENCES ai_agent_runs (id) ON DELETE CASCADE,
    step_number     INTEGER NOT NULL,
    step_type       VARCHAR(50) NOT NULL,
    status          VARCHAR(30) NOT NULL,
    input_payload   JSONB,
    output_payload  JSONB,
    latency_ms      INTEGER,
    error_message   TEXT,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uq_ai_agent_steps_run_step_number UNIQUE (run_id, step_number),
    CONSTRAINT chk_ai_agent_steps_step_number CHECK (step_number >= 1),
    CONSTRAINT chk_ai_agent_steps_status
        CHECK (status IN ('STARTED', 'COMPLETED', 'FAILED', 'SKIPPED'))
);

CREATE INDEX idx_ai_agent_steps_company_run_step
    ON ai_agent_steps (company_id, run_id, step_number ASC);

-- 6. Tool executions (CRM API tool call history & verification evidence)
CREATE TABLE ai_tool_executions (
    id                  UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    company_id          BIGINT NOT NULL,
    run_id              UUID NOT NULL REFERENCES ai_agent_runs (id) ON DELETE CASCADE,
    step_id             UUID REFERENCES ai_agent_steps (id) ON DELETE SET NULL,
    tool_name           VARCHAR(120) NOT NULL,
    risk_level          VARCHAR(32) NOT NULL DEFAULT 'READ_ONLY',
    status              VARCHAR(32) NOT NULL,
    idempotency_key     VARCHAR(128),
    request_payload     JSONB,
    response_payload    JSONB,
    verification_status VARCHAR(32) NOT NULL DEFAULT 'NOT_REQUIRED',
    retry_count         INTEGER NOT NULL DEFAULT 0,
    latency_ms          INTEGER,
    error_message       TEXT,
    created_at          TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT chk_ai_tool_executions_risk_level
        CHECK (risk_level IN ('READ_ONLY', 'LOW_RISK_WRITE', 'HIGH_RISK_WRITE', 'FINANCIAL_MUTATION')),
    CONSTRAINT chk_ai_tool_executions_status
        CHECK (status IN ('PENDING', 'SUCCESS', 'FAILED', 'TIMEOUT', 'DENIED', 'CANCELLED')),
    CONSTRAINT chk_ai_tool_executions_verification_status
        CHECK (verification_status IN ('NOT_REQUIRED', 'PENDING', 'VERIFIED', 'FAILED')),
    CONSTRAINT chk_ai_tool_executions_retry_count CHECK (retry_count >= 0)
);

CREATE INDEX idx_ai_tool_executions_company_run_created
    ON ai_tool_executions (company_id, run_id, created_at ASC);

CREATE INDEX idx_ai_tool_executions_company_tool_created
    ON ai_tool_executions (company_id, tool_name, created_at DESC);

-- 7. RAG Documents
CREATE TABLE ai_documents (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    company_id      BIGINT NOT NULL,
    source_type     VARCHAR(50) NOT NULL,
    source_ref      VARCHAR(500),
    title           VARCHAR(255) NOT NULL,
    content_hash    VARCHAR(64) NOT NULL,
    status          VARCHAR(30) NOT NULL DEFAULT 'PENDING',
    metadata        JSONB NOT NULL DEFAULT '{}'::jsonb,
    uploaded_by     BIGINT,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uq_ai_documents_company_hash UNIQUE (company_id, content_hash),
    CONSTRAINT chk_ai_documents_status
        CHECK (status IN ('PENDING', 'ACTIVE', 'FAILED', 'DELETED'))
);

CREATE INDEX idx_ai_documents_company_status_updated
    ON ai_documents (company_id, status, updated_at DESC);

-- 8. RAG Document Chunks with pgvector embeddings (default 768-dim for Ollama embeddings)
CREATE TABLE ai_document_chunks (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    company_id      BIGINT NOT NULL,
    document_id     UUID NOT NULL REFERENCES ai_documents (id) ON DELETE CASCADE,
    chunk_index     INTEGER NOT NULL,
    content         TEXT NOT NULL,
    token_count     INTEGER,
    embedding       vector(768),
    metadata        JSONB NOT NULL DEFAULT '{}'::jsonb,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uq_ai_document_chunks_doc_idx UNIQUE (document_id, chunk_index),
    CONSTRAINT chk_ai_document_chunks_index CHECK (chunk_index >= 0)
);

CREATE INDEX idx_ai_document_chunks_company_doc
    ON ai_document_chunks (company_id, document_id, chunk_index ASC);

CREATE INDEX idx_ai_document_chunks_embedding_hnsw
    ON ai_document_chunks USING hnsw (embedding vector_cosine_ops);

-- 9. Agent Memories (user preferences, company notes, conversation summaries — never authoritative CRM financials)
CREATE TABLE ai_memories (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    company_id      BIGINT NOT NULL,
    user_id         BIGINT,
    scope           VARCHAR(32) NOT NULL,
    memory_key      VARCHAR(150) NOT NULL,
    content         TEXT NOT NULL,
    confidence      NUMERIC(4, 3) NOT NULL DEFAULT 1.000,
    expires_at      TIMESTAMPTZ,
    active          BOOLEAN NOT NULL DEFAULT TRUE,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT chk_ai_memories_scope
        CHECK (scope IN ('USER_PREFERENCE', 'COMPANY', 'CONVERSATION_SUMMARY')),
    CONSTRAINT chk_ai_memories_user_scope
        CHECK (scope <> 'USER_PREFERENCE' OR user_id IS NOT NULL),
    CONSTRAINT chk_ai_memories_confidence
        CHECK (confidence >= 0.000 AND confidence <= 1.000)
);

CREATE INDEX idx_ai_memories_company_scope_user_active
    ON ai_memories (company_id, scope, user_id, active);

CREATE INDEX idx_ai_memories_expires_at
    ON ai_memories (expires_at)
    WHERE active = TRUE AND expires_at IS NOT NULL;

-- 10. Human-in-the-Loop Approvals
CREATE TABLE ai_approvals (
    id               UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    company_id       BIGINT NOT NULL,
    run_id           UUID NOT NULL REFERENCES ai_agent_runs (id) ON DELETE CASCADE,
    requested_by     BIGINT NOT NULL,
    decided_by       BIGINT,
    action_type      VARCHAR(120) NOT NULL,
    risk_level       VARCHAR(32) NOT NULL,
    status           VARCHAR(30) NOT NULL DEFAULT 'PENDING',
    proposed_payload JSONB NOT NULL,
    decision_reason  TEXT,
    expires_at       TIMESTAMPTZ NOT NULL,
    decided_at       TIMESTAMPTZ,
    created_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT chk_ai_approvals_risk_level
        CHECK (risk_level IN ('LOW_RISK_WRITE', 'HIGH_RISK_WRITE', 'FINANCIAL_MUTATION')),
    CONSTRAINT chk_ai_approvals_status
        CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED', 'EXPIRED', 'CANCELLED')),
    CONSTRAINT chk_ai_approvals_decision_actor
        CHECK (status NOT IN ('APPROVED', 'REJECTED') OR (decided_by IS NOT NULL AND decided_at IS NOT NULL))
);

CREATE INDEX idx_ai_approvals_company_status_expires
    ON ai_approvals (company_id, status, expires_at);

CREATE INDEX idx_ai_approvals_company_run
    ON ai_approvals (company_id, run_id);

-- 11. Immutable Security & Governance Audit Logs
CREATE TABLE ai_audit_logs (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    company_id      BIGINT NOT NULL,
    actor_user_id   BIGINT,
    run_id          UUID,
    event_type      VARCHAR(100) NOT NULL,
    resource_type   VARCHAR(80),
    resource_id     VARCHAR(128),
    outcome         VARCHAR(32) NOT NULL,
    ip_address      VARCHAR(64),
    details         JSONB NOT NULL DEFAULT '{}'::jsonb,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT chk_ai_audit_logs_outcome
        CHECK (outcome IN ('ALLOWED', 'DENIED', 'SUCCESS', 'FAILED', 'ESCALATED'))
);

CREATE INDEX idx_ai_audit_logs_company_created
    ON ai_audit_logs (company_id, created_at DESC);

CREATE INDEX idx_ai_audit_logs_company_event_created
    ON ai_audit_logs (company_id, event_type, created_at DESC);

-- 12. LLM Usage & Cost Tracking
CREATE TABLE ai_usage_records (
    id                  UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    company_id          BIGINT NOT NULL,
    user_id             BIGINT,
    run_id              UUID REFERENCES ai_agent_runs (id) ON DELETE SET NULL,
    provider            VARCHAR(50) NOT NULL,
    model_name          VARCHAR(150) NOT NULL,
    operation_type      VARCHAR(40) NOT NULL,
    prompt_tokens       INTEGER NOT NULL DEFAULT 0,
    completion_tokens   INTEGER NOT NULL DEFAULT 0,
    total_tokens        INTEGER NOT NULL DEFAULT 0,
    estimated_cost_usd  NUMERIC(12, 6) NOT NULL DEFAULT 0.000000,
    latency_ms          INTEGER,
    created_at          TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT chk_ai_usage_records_tokens
        CHECK (prompt_tokens >= 0 AND completion_tokens >= 0 AND total_tokens >= 0),
    CONSTRAINT chk_ai_usage_records_cost
        CHECK (estimated_cost_usd >= 0)
);

CREATE INDEX idx_ai_usage_records_company_created
    ON ai_usage_records (company_id, created_at DESC);

CREATE INDEX idx_ai_usage_records_run
    ON ai_usage_records (run_id);

-- 13. AI Evaluation Results
CREATE TABLE ai_evaluations (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    company_id      BIGINT,
    dataset_name    VARCHAR(120) NOT NULL,
    test_case_id    VARCHAR(120) NOT NULL,
    category        VARCHAR(60) NOT NULL,
    provider        VARCHAR(50) NOT NULL,
    model_name      VARCHAR(150) NOT NULL,
    passed          BOOLEAN NOT NULL,
    score           NUMERIC(5, 4),
    metrics         JSONB NOT NULL DEFAULT '{}'::jsonb,
    failure_reason  TEXT,
    executed_at     TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT chk_ai_evaluations_score
        CHECK (score IS NULL OR (score >= 0.0000 AND score <= 1.0000))
);

CREATE INDEX idx_ai_evaluations_dataset_category_executed
    ON ai_evaluations (dataset_name, category, executed_at DESC);
