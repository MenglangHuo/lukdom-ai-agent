package com.bronx.ai.observability.dto;

import java.util.UUID;

/**
 * Immutable request/run correlation metadata propagated across HTTP filters,
 * SLF4J MDC logs, audit events, and AI usage telemetry.
 */
public record CorrelationContext(
        String traceId,
        Long companyId,
        Long userId,
        UUID runId,
        UUID conversationId
) {
    public CorrelationContext withTenant(long companyId, long userId) {
        return new CorrelationContext(traceId, companyId, userId, runId, conversationId);
    }

    public CorrelationContext withRun(UUID runId, UUID conversationId) {
        return new CorrelationContext(
                traceId,
                companyId,
                userId,
                runId,
                conversationId != null ? conversationId : this.conversationId);
    }
}
