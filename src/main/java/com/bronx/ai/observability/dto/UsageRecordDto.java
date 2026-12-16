package com.bronx.ai.observability.dto;

import com.bronx.ai.observability.entity.AiUsageRecord;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record UsageRecordDto(
        UUID id,
        long companyId,
        Long userId,
        UUID runId,
        String provider,
        String modelName,
        String operationType,
        int promptTokens,
        int completionTokens,
        int totalTokens,
        BigDecimal estimatedCostUsd,
        Integer latencyMs,
        Instant createdAt,
        String traceId) {

    public UsageRecordDto(
            UUID id,
            long companyId,
            Long userId,
            UUID runId,
            String provider,
            String modelName,
            String operationType,
            int promptTokens,
            int completionTokens,
            int totalTokens,
            BigDecimal estimatedCostUsd,
            Integer latencyMs,
            Instant createdAt) {
        this(
                id,
                companyId,
                userId,
                runId,
                provider,
                modelName,
                operationType,
                promptTokens,
                completionTokens,
                totalTokens,
                estimatedCostUsd,
                latencyMs,
                createdAt,
                null);
    }

    public static UsageRecordDto fromEntity(AiUsageRecord entity) {
        return new UsageRecordDto(
                entity.getId(),
                entity.getCompanyId(),
                entity.getUserId(),
                entity.getRunId(),
                entity.getProvider(),
                entity.getModelName(),
                entity.getOperationType(),
                entity.getPromptTokens(),
                entity.getCompletionTokens(),
                entity.getTotalTokens(),
                entity.getEstimatedCostUsd(),
                entity.getLatencyMs(),
                entity.getCreatedAt(),
                entity.getTraceId());
    }
}
