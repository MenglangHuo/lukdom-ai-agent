package com.bronx.ai.approval.api.dto;

import jakarta.validation.constraints.Size;

/**
 * Optional rationale supplied by a human reviewer when approving, rejecting, or cancelling.
 */
public record ApprovalDecisionRequest(
        @Size(max = 500, message = "reason must not exceed 500 characters")
        String reason
) {}
