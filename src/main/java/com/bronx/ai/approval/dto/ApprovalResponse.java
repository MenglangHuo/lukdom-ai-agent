package com.bronx.ai.approval.dto;

import com.bronx.ai.approval.entity.AiApproval;
import com.bronx.ai.approval.enums.ApprovalStatus;
import com.bronx.ai.tools.enums.ToolRiskLevel;

import java.time.Instant;
import java.util.UUID;

/**
 * API view of an {@code ai_approvals} record.
 */
public record ApprovalResponse(
        UUID id,
        long companyId,
        UUID runId,
        long requestedBy,
        Long decidedBy,
        String actionType,
        ToolRiskLevel riskLevel,
        ApprovalStatus status,
        String proposedPayload,
        String decisionReason,
        Instant expiresAt,
        Instant decidedAt,
        Instant createdAt
) {
    public static ApprovalResponse from(AiApproval entity) {
        return new ApprovalResponse(
                entity.getId(),
                entity.getCompanyId(),
                entity.getRunId(),
                entity.getRequestedBy(),
                entity.getDecidedBy(),
                entity.getActionType(),
                entity.getRiskLevel(),
                entity.getStatus(),
                entity.getProposedPayload(),
                entity.getDecisionReason(),
                entity.getExpiresAt(),
                entity.getDecidedAt(),
                entity.getCreatedAt()
        );
    }
}
