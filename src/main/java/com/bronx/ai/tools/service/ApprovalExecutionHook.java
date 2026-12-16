package com.bronx.ai.tools.service;

import com.bronx.ai.tools.dto.ToolDescriptor;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * Decoupled SPI allowing {@link ToolExecutionService} to enforce human-in-the-loop
 * escalation policies before external CRM writes without introducing circular dependencies
 * from {@code tools} onto {@code approval} or {@code agent}.
 */
public interface ApprovalExecutionHook {

    /**
     * Evaluates whether a tool call requires human approval or matches an approved proposal.
     *
     * @throws ApprovalRequiredException when execution must pause for human review
     */
    ApprovalGateOutcome evaluateBeforeExecute(
            Optional<ToolExecutionHook.ToolRunBinding> binding,
            long companyId,
            long userId,
            ToolDescriptor descriptor,
            String sanitizedRequestJson,
            String idempotencyKey
    );

    sealed interface ApprovalGateOutcome permits ApprovalGateOutcome.Proceed, ApprovalGateOutcome.Approved {
        record Proceed() implements ApprovalGateOutcome {}

        record Approved(UUID approvalId) implements ApprovalGateOutcome {}
    }

    /**
     * Domain exception raised when a sensitive or high-risk write must pause cleanly in
     * {@code WAITING_APPROVAL} until decided by an authorized human approver.
     */
    final class ApprovalRequiredException extends RuntimeException {
        private final UUID approvalId;
        private final String actionType;
        private final String riskLevel;
        private final Instant expiresAt;

        public ApprovalRequiredException(
                UUID approvalId,
                String actionType,
                String riskLevel,
                Instant expiresAt,
                String message
        ) {
            super(message);
            this.approvalId = approvalId;
            this.actionType = actionType;
            this.riskLevel = riskLevel;
            this.expiresAt = expiresAt;
        }

        public UUID getApprovalId() {
            return approvalId;
        }

        public String getActionType() {
            return actionType;
        }

        public String getRiskLevel() {
            return riskLevel;
        }

        public Instant getExpiresAt() {
            return expiresAt;
        }
    }
}
