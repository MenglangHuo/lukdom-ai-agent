package com.bronx.ai.agent.api.dto;

import com.bronx.ai.agent.domain.AgentRunState;
import com.bronx.ai.agent.domain.AgentVerificationStatus;
import com.bronx.ai.context.ContextBuilder;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record AgentRunResponse(
        UUID id,
        long companyId,
        UUID conversationId,
        AgentRunState state,
        String intent,
        AgentVerificationStatus verificationStatus,
        int iterationCount,
        int toolCallCount,
        String idempotencyKey,
        boolean replayed,
        UUID pendingApprovalId,
        String answer,
        String provider,
        String model,
        List<ContextBuilder.Citation> citations,
        List<String> injectionWarnings,
        List<UUID> toolExecutionIds,
        String verificationNote,
        String errorMessage,
        Instant startedAt,
        Instant completedAt,
        Instant createdAt,
        List<AgentStepDto> steps
) {}
