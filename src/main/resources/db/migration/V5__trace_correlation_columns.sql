-- V5: End-to-end trace correlation columns and indexes across runs, audit logs, and usage records.

ALTER TABLE ai_agent_runs
    ADD COLUMN IF NOT EXISTS trace_id VARCHAR(64);

ALTER TABLE ai_audit_logs
    ADD COLUMN IF NOT EXISTS trace_id VARCHAR(64);

ALTER TABLE ai_usage_records
    ADD COLUMN IF NOT EXISTS trace_id VARCHAR(64);

CREATE INDEX IF NOT EXISTS idx_ai_agent_runs_company_trace
    ON ai_agent_runs (company_id, trace_id)
    WHERE trace_id IS NOT NULL;

CREATE INDEX IF NOT EXISTS idx_ai_audit_logs_company_trace
    ON ai_audit_logs (company_id, trace_id)
    WHERE trace_id IS NOT NULL;

CREATE INDEX IF NOT EXISTS idx_ai_usage_records_company_trace
    ON ai_usage_records (company_id, trace_id)
    WHERE trace_id IS NOT NULL;
