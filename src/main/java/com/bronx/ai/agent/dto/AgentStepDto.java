package com.bronx.ai.agent.dto;

import com.bronx.ai.agent.entity.AiAgentStep;
import com.bronx.ai.agent.enums.AgentStepStatus;
import com.bronx.ai.agent.enums.AgentStepType;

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
