package com.bronx.ai.tools.api.dto;

import com.bronx.ai.tools.ToolRiskLevel;
import com.bronx.ai.tools.audit.AiToolExecution;

import java.time.Instant;
import java.util.UUID;

public record ToolExecutionDto(
        UUID id,
        UUID runId,
        String toolName,
        ToolRiskLevel riskLevel,
        AiToolExecution.ExecutionStatus status,
        AiToolExecution.VerificationStatus verificationStatus,
        int retryCount,
        Integer latencyMs,
        String errorMessage,
        Instant createdAt
) {
    public static ToolExecutionDto from(AiToolExecution exec) {
        return new ToolExecutionDto(
                exec.getId(),
                exec.getRunId(),
                exec.getToolName(),
                exec.getRiskLevel(),
                exec.getStatus(),
                exec.getVerificationStatus(),
                exec.getRetryCount(),
                exec.getLatencyMs(),
                exec.getErrorMessage(),
                exec.getCreatedAt()
        );
    }
}
