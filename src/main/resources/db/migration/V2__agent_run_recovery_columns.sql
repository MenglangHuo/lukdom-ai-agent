-- ============================================================================
-- Bronx CRM AI Agent Platform - V2 Migration
-- Project 03 (State Failure): Durable Run Payloads, Optimistic Locking & Recovery Index
-- ============================================================================

ALTER TABLE ai_agent_runs
    ADD COLUMN request_payload  JSONB  NOT NULL DEFAULT '{}'::jsonb,
    ADD COLUMN response_payload JSONB,
    ADD COLUMN version          BIGINT NOT NULL DEFAULT 0;

CREATE INDEX idx_ai_agent_runs_stale_recovery
    ON ai_agent_runs (state, updated_at ASC)
    WHERE state IN ('PLANNING', 'EXECUTING', 'VERIFYING');
