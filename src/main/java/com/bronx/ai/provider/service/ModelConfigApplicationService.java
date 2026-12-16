package com.bronx.ai.provider.service;

import com.bronx.ai.audit.enums.AuditOutcome;
import com.bronx.ai.audit.service.AuditLogService;
import com.bronx.ai.common.exception.ResourceNotFoundException;
import com.bronx.ai.provider.config.BronxAiProviderProperties;
import com.bronx.ai.provider.dto.ModelConfigResponse;
import com.bronx.ai.provider.dto.ModelRoutingSummaryResponse;
import com.bronx.ai.provider.dto.UpsertDefaultModelRequest;
import com.bronx.ai.provider.entity.AiModelConfig;
import com.bronx.ai.provider.entity.AiModelConfig.ModelPurpose;
import com.bronx.ai.provider.entity.AiModelConfig.ProviderType;
import com.bronx.ai.provider.repository.AiModelConfigRepository;
import com.bronx.ai.security.context.TenantContextHolder;
import com.bronx.ai.security.dto.TenantContext;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Application service managing dynamic per-company and platform-wide model routing
 * configurations backed by {@code ai_model_configs}.
 */
@Service
public class ModelConfigApplicationService {

    private final AiModelConfigRepository modelConfigRepository;
    private final ModelRoutingService modelRoutingService;
    private final ProviderClientRegistry clientRegistry;
    private final BronxAiProviderProperties providerProperties;
    private final AuditLogService auditLogService;

    public ModelConfigApplicationService(
            AiModelConfigRepository modelConfigRepository,
            ModelRoutingService modelRoutingService,
            ProviderClientRegistry clientRegistry,
            BronxAiProviderProperties providerProperties,
            AuditLogService auditLogService
    ) {
        this.modelConfigRepository = Objects.requireNonNull(modelConfigRepository, "modelConfigRepository");
        this.modelRoutingService = Objects.requireNonNull(modelRoutingService, "modelRoutingService");
        this.clientRegistry = Objects.requireNonNull(clientRegistry, "clientRegistry");
        this.providerProperties = Objects.requireNonNull(providerProperties, "providerProperties");
        this.auditLogService = Objects.requireNonNull(auditLogService, "auditLogService");
    }

    @Transactional(readOnly = true)
    public ModelRoutingSummaryResponse getRoutingSummary() {
        TenantContext tenant = TenantContextHolder.get();
        if (!tenant.isCompanyAdminOrHasPermission("MODEL_CONFIG:READ")) {
            throw new AccessDeniedException("Missing MODEL_CONFIG:READ permission");
        }
        long companyId = tenant.companyId();
        var activeChat = modelRoutingService.resolveChatRoute(companyId);
        var activeEmbedding = modelRoutingService.resolveEmbeddingRoute(companyId);

        List<ModelConfigResponse> companyOverrides = modelConfigRepository
                .findByCompanyIdOrderByPurposeAscUpdatedAtDesc(companyId).stream()
                .map(ModelConfigResponse::from)
                .toList();
        List<ModelConfigResponse> platformDefaults = modelConfigRepository
                .findByCompanyIdIsNullOrderByPurposeAscUpdatedAtDesc().stream()
                .map(ModelConfigResponse::from)
                .toList();

        return new ModelRoutingSummaryResponse(
                companyId,
                new ModelRoutingSummaryResponse.EffectiveRouteDto(
                        activeChat.provider(), activeChat.modelName()),
                new ModelRoutingSummaryResponse.EffectiveRouteDto(
                        activeEmbedding.providerType().name().toLowerCase(Locale.ROOT),
                        activeEmbedding.modelName()),
                providerProperties.embeddingDimensions(),
                clientRegistry.enabledChatProviders(),
                clientRegistry.enabledEmbeddingProviders(),
                companyOverrides,
                platformDefaults
        );
    }

    @Transactional
    public ModelConfigResponse upsertDefaultRoute(UpsertDefaultModelRequest request) {
        TenantContext tenant = TenantContextHolder.get();
        if (request.platformDefault()) {
            if (!isSystemAdmin(tenant)) {
                throw new AccessDeniedException("Only SYSTEM_ADMIN can modify platform-wide model defaults");
            }
        } else if (!tenant.isCompanyAdminOrHasPermission("MODEL_CONFIG:WRITE")) {
            throw new AccessDeniedException("Missing MODEL_CONFIG:WRITE permission");
        }

        validateModelSelection(request.provider(), request.purpose());

        Long scopeCompanyId = request.platformDefault() ? null : tenant.companyId();
        List<AiModelConfig> previousDefaults = (scopeCompanyId == null)
                ? modelConfigRepository.findByCompanyIdIsNullAndPurposeAndDefaultConfigTrueAndEnabledTrue(
                        request.purpose())
                : modelConfigRepository.findByCompanyIdAndPurposeAndDefaultConfigTrueAndEnabledTrue(
                        scopeCompanyId, request.purpose());

        for (AiModelConfig prev : previousDefaults) {
            prev.setDefaultConfig(false);
        }
        if (!previousDefaults.isEmpty()) {
            modelConfigRepository.saveAllAndFlush(previousDefaults);
        }

        AiModelConfig saved = modelConfigRepository.saveAndFlush(new AiModelConfig(
                scopeCompanyId,
                request.provider(),
                request.modelName().strip(),
                request.purpose(),
                true,
                true,
                request.maxTokens(),
                request.temperature(),
                "{}"
        ));

        auditLogService.recordEvent(
                tenant.companyId(),
                tenant.userId(),
                null,
                "MODEL_CONFIG_UPDATED",
                "ai_model_configs",
                saved.getId().toString(),
                AuditOutcome.SUCCESS,
                tenant.clientIp(),
                Map.of(
                        "provider", saved.getProvider().name(),
                        "modelName", saved.getModelName(),
                        "purpose", saved.getPurpose().name(),
                        "platformDefault", request.platformDefault()));
        return ModelConfigResponse.from(saved);
    }

    @Transactional
    public void deleteOverride(UUID configId) {
        TenantContext tenant = TenantContextHolder.get();
        if (!tenant.isCompanyAdminOrHasPermission("MODEL_CONFIG:WRITE")) {
            throw new AccessDeniedException("Missing MODEL_CONFIG:WRITE permission");
        }
        AiModelConfig config = modelConfigRepository.findById(configId)
                .orElseThrow(() -> new ResourceNotFoundException("Model config not found: " + configId));

        if (config.getCompanyId() == null) {
            if (!isSystemAdmin(tenant)) {
                throw new AccessDeniedException("Only SYSTEM_ADMIN can delete platform default configs");
            }
        } else if (!config.getCompanyId().equals(tenant.companyId())) {
            throw new ResourceNotFoundException("Model config not found: " + configId);
        }

        modelConfigRepository.delete(config);
        auditLogService.recordEvent(
                tenant.companyId(),
                tenant.userId(),
                null,
                "MODEL_CONFIG_DELETED",
                "ai_model_configs",
                configId.toString(),
                AuditOutcome.SUCCESS,
                tenant.clientIp(),
                Map.of("provider", config.getProvider().name(), "purpose", config.getPurpose().name()));
    }

    private void validateModelSelection(ProviderType provider, ModelPurpose purpose) {
        if (!providerProperties.isProviderEnabled(provider)) {
            throw new IllegalArgumentException(
                    "Provider '" + provider + "' is currently disabled in application configuration");
        }
        if (purpose == ModelPurpose.EMBEDDING && provider == ProviderType.ANTHROPIC) {
            throw new IllegalArgumentException(
                    "Anthropic does not provide an embedding API; choose OPENAI, GEMINI, or OLLAMA");
        }
    }

    private static boolean isSystemAdmin(TenantContext tenant) {
        return tenant.hasPermission("ROLE_SYSTEM_ADMIN") || tenant.hasPermission("SYSTEM_ADMIN");
    }
}
