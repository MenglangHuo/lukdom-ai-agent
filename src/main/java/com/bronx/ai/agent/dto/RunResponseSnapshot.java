package com.bronx.ai.agent.dto;

import com.bronx.ai.context.service.ContextBuilder;

import java.util.List;
import java.util.UUID;

/**
 * Persistent JSONB response snapshot stored on {@code ai_agent_runs.response_payload}.
 */
public record RunResponseSnapshot(
        String answer,
        String provider,
        String model,
        List<ContextBuilder.Citation> citations,
        List<String> injectionWarnings,
        List<UUID> toolExecutionIds,
        Integer promptTokens,
        Integer completionTokens,
        String verificationNote,
        UUID pendingApprovalId,
        List<EntityReferenceDto> entityReferences
) {
    public RunResponseSnapshot(
            String answer,
            String provider,
            String model,
            List<ContextBuilder.Citation> citations,
            List<String> injectionWarnings,
            List<UUID> toolExecutionIds,
            Integer promptTokens,
            Integer completionTokens,
            String verificationNote
    ) {
        this(
                answer,
                provider,
                model,
                citations,
                injectionWarnings,
                toolExecutionIds,
                promptTokens,
                completionTokens,
                verificationNote,
                null,
                List.of());
    }

    public RunResponseSnapshot(
            String answer,
            String provider,
            String model,
            List<ContextBuilder.Citation> citations,
            List<String> injectionWarnings,
            List<UUID> toolExecutionIds,
            Integer promptTokens,
            Integer completionTokens,
            String verificationNote,
            UUID pendingApprovalId
    ) {
        this(
                answer,
                provider,
                model,
                citations,
                injectionWarnings,
                toolExecutionIds,
                promptTokens,
                completionTokens,
                verificationNote,
                pendingApprovalId,
                List.of());
    }
}
