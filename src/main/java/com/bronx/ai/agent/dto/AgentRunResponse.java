package com.bronx.ai.agent.dto;

import com.bronx.ai.agent.enums.AgentRunState;
import com.bronx.ai.agent.enums.AgentVerificationStatus;
import com.bronx.ai.context.service.ContextBuilder;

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
        List<AgentStepDto> steps,
        String traceId,
        List<EntityReferenceDto> entityReferences
) {
    public AgentRunResponse {
        citations = citations == null ? List.of() : List.copyOf(citations);
        injectionWarnings = injectionWarnings == null ? List.of() : List.copyOf(injectionWarnings);
        toolExecutionIds = toolExecutionIds == null ? List.of() : List.copyOf(toolExecutionIds);
        steps = steps == null ? List.of() : List.copyOf(steps);
        entityReferences = entityReferences == null ? List.of() : List.copyOf(entityReferences);
    }

    public AgentRunResponse(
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
    ) {
        this(
                id,
                companyId,
                conversationId,
                state,
                intent,
                verificationStatus,
                iterationCount,
                toolCallCount,
                idempotencyKey,
                replayed,
                pendingApprovalId,
                answer,
                provider,
                model,
                citations,
                injectionWarnings,
                toolExecutionIds,
                verificationNote,
                errorMessage,
                startedAt,
                completedAt,
                createdAt,
                steps,
                null,
                List.of()
        );
    }

    public AgentRunResponse(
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
            List<AgentStepDto> steps,
            String traceId
    ) {
        this(
                id,
                companyId,
                conversationId,
                state,
                intent,
                verificationStatus,
                iterationCount,
                toolCallCount,
                idempotencyKey,
                replayed,
                pendingApprovalId,
                answer,
                provider,
                model,
                citations,
                injectionWarnings,
                toolExecutionIds,
                verificationNote,
                errorMessage,
                startedAt,
                completedAt,
                createdAt,
                steps,
                traceId,
                List.of()
        );
    }
}
