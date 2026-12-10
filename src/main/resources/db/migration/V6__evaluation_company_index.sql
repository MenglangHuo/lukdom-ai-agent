-- Cross-Cutting Track 4: Automated AI Evaluation Harness
-- Adds tenant-scoped index on ai_evaluations (table created in V1__baseline_ai_platform_schema.sql)
-- to keep tenant evaluation listing and category summary queries fast.

CREATE INDEX IF NOT EXISTS idx_ai_evaluations_company_dataset_executed
    ON ai_evaluations (company_id, dataset_name, executed_at DESC);
