package com.bronx.ai.approval.dto;

import com.bronx.ai.agent.enums.AgentRunState;
import com.bronx.ai.agent.enums.AgentVerificationStatus;

import java.util.UUID;

/**
 * Combined response returned from approve/reject/cancel actions showing both the updated
 * approval decision and the resulting agent run lifecycle state.
 */
public record ApprovalActionResponse(
        ApprovalResponse approval,
        UUID runId,
        AgentRunState runState,
        AgentVerificationStatus verificationStatus,
        String errorMessage
) {}
