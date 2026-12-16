package com.bronx.ai.tools.dto;

import com.bronx.ai.tools.enums.ToolRiskLevel;
import com.bronx.ai.tools.entity.AiToolExecution;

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
