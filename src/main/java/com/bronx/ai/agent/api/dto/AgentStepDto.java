package com.bronx.ai.agent.api.dto;

import com.bronx.ai.agent.domain.AgentStepStatus;
import com.bronx.ai.agent.domain.AgentStepType;
import com.bronx.ai.agent.domain.AiAgentStep;

import java.time.Instant;
import java.util.UUID;

public record AgentStepDto(
        UUID id,
        int stepNumber,
        AgentStepType stepType,
        AgentStepStatus status,
        Integer latencyMs,
        String errorMessage,
        Instant createdAt
) {
    public static AgentStepDto from(AiAgentStep step) {
        return new AgentStepDto(
                step.getId(),
                step.getStepNumber(),
                step.getStepType(),
                step.getStatus(),
                step.getLatencyMs(),
                step.getErrorMessage(),
                step.getCreatedAt()
        );
    }
}
