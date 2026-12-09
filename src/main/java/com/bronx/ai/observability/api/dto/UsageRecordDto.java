package com.bronx.ai.observability.api.dto;

import com.bronx.ai.observability.AiUsageRecord;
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
        Instant createdAt) {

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
                entity.getCreatedAt());
    }
}
