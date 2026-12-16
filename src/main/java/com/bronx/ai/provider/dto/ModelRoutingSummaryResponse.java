package com.bronx.ai.provider.dto;

import com.bronx.ai.provider.entity.AiModelConfig.ProviderType;
import java.util.List;

/**
 * Summary of active effective chat/embedding routes, enabled providers, and configured overrides.
 */
public record ModelRoutingSummaryResponse(
        long companyId,
        EffectiveRouteDto activeChatRoute,
        EffectiveRouteDto activeEmbeddingRoute,
        int embeddingDimensions,
        List<ProviderType> enabledChatProviders,
        List<ProviderType> enabledEmbeddingProviders,
        List<ModelConfigResponse> companyOverrides,
        List<ModelConfigResponse> platformDefaults
) {
    public record EffectiveRouteDto(String provider, String modelName) {}
}
