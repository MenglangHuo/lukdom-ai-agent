package com.bronx.ai.evaluation.domain;

/**
 * Failure-mode taxonomy covered by the automated AI evaluation harness (Track 4).
 */
public enum EvaluationCategory {
    CONTEXT_RAG_INJECTION,
    TOOL_FAILURE_RESILIENCE,
    STATE_MACHINE_REPLAY,
    MEMORY_POLICY_ISOLATION,
    VERIFICATION_OUTPUT,
    PERMISSION_RBAC,
    LOOP_BUDGET_GUARD,
    SCOPE_DRIFT_PLANNER,
    APPROVAL_ESCALATION,
    COORDINATION_LOCK_ISOLATION
}
