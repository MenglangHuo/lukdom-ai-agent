package com.bronx.ai.provider.dto;

import com.bronx.ai.provider.entity.AiModelConfig;
import com.bronx.ai.provider.entity.AiModelConfig.ModelPurpose;
import com.bronx.ai.provider.entity.AiModelConfig.ProviderType;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * Public API projection of an {@link AiModelConfig} entry.
 */
public record ModelConfigResponse(
        UUID id,
        Long companyId,
        ProviderType provider,
        String modelName,
        ModelPurpose purpose,
        boolean isDefault,
        boolean enabled,
        Integer maxTokens,
        BigDecimal temperature,
        Instant createdAt,
        Instant updatedAt
) {
    public static ModelConfigResponse from(AiModelConfig entity) {
        return new ModelConfigResponse(
                entity.getId(),
                entity.getCompanyId(),
                entity.getProvider(),
                entity.getModelName(),
                entity.getPurpose(),
                entity.isDefaultConfig(),
                entity.isEnabled(),
                entity.getMaxTokens(),
                entity.getTemperature(),
                entity.getCreatedAt(),
                entity.getUpdatedAt()
        );
    }
}
