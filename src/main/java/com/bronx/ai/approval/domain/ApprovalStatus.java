package com.bronx.ai.approval.domain;

/**
 * Lifecycle statuses matching {@code chk_ai_approvals_status} on {@code ai_approvals}.
 */
public enum ApprovalStatus {
    PENDING,
    APPROVED,
    REJECTED,
    EXPIRED,
    CANCELLED;

    public boolean isPending() {
        return this == PENDING;
    }
}
