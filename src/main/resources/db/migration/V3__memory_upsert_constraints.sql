-- ============================================================================
-- Bronx CRM AI Agent Platform - V3 Migration
-- Project 04 (Memory Failure): Conflict-Free Active Memory Upserts & Recent Turn Index
-- ============================================================================

CREATE UNIQUE INDEX uq_ai_memories_active_user_key
    ON ai_memories (company_id, scope, user_id, memory_key)
    WHERE active = TRUE AND user_id IS NOT NULL;

CREATE UNIQUE INDEX uq_ai_memories_active_company_key
    ON ai_memories (company_id, scope, memory_key)
    WHERE active = TRUE AND user_id IS NULL;

CREATE INDEX idx_ai_messages_company_conv_recent
    ON ai_messages (company_id, conversation_id, created_at DESC);
