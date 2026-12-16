package com.bronx.ai.audit.enums;

/**
 * Audit outcome matching {@code chk_ai_audit_logs_outcome} in {@code ai_audit_logs}.
 */
public enum AuditOutcome {
    ALLOWED,
    DENIED,
    SUCCESS,
    FAILED,
    ESCALATED
}
