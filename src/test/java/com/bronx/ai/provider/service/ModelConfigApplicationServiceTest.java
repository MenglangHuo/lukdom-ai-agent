package com.bronx.ai.provider.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.bronx.ai.audit.enums.AuditOutcome;
import com.bronx.ai.audit.service.AuditLogService;
import com.bronx.ai.common.exception.ResourceNotFoundException;
import com.bronx.ai.provider.config.BronxAiProviderProperties;
import com.bronx.ai.provider.config.BronxAiProviderProperties.AnthropicProperties;
import com.bronx.ai.provider.config.BronxAiProviderProperties.VendorProperties;
import com.bronx.ai.provider.dto.ModelConfigResponse;
import com.bronx.ai.provider.dto.UpsertDefaultModelRequest;
import com.bronx.ai.provider.entity.AiModelConfig;
import com.bronx.ai.provider.entity.AiModelConfig.ModelPurpose;
import com.bronx.ai.provider.entity.AiModelConfig.ProviderType;
import com.bronx.ai.provider.repository.AiModelConfigRepository;
import com.bronx.ai.security.context.TenantContextHolder;
import com.bronx.ai.security.dto.TenantContext;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.util.ReflectionTestUtils;

class ModelConfigApplicationServiceTest {

    @AfterEach
    void tearDown() {
        TenantContextHolder.clear();
    }

    private static BronxAiProviderProperties props() {
        return new BronxAiProviderProperties(
                "gemini",
                "openai",
                "gemini",
                768,
                5000,
                30000,
                new VendorProperties(true, "https://api.openai.com/v1", "sk-openai", "gpt-4.1-mini", "text-embedding-3-small"),
                new VendorProperties(true, "https://generativelanguage.googleapis.com/v1beta/openai", "sk-gemini", "gemini-3.5-flash-lite", "gemini-embedding-001"),
                new AnthropicProperties(true, "https://api.anthropic.com", "sk-anthropic", "claude-sonnet-4-5-20250929", 4096),
                new VendorProperties(false, "http://localhost:11434", "", "gpt-oss:120b-cloud", "nomic-embed-text")
        );
    }

    private static ModelConfigApplicationService newService(
            AiModelConfigRepository repo,
            ModelRoutingService routing,
            ProviderClientRegistry registry,
            AuditLogService audit
    ) {
        return new ModelConfigApplicationService(repo, routing, registry, props(), audit);
    }

    @Test
    void upsertsTenantDefaultAndDeactivatesPreviousDefaults() {
        TenantContextHolder.set(new TenantContext(101L, 1001L, "admin@acme.test", Set.of("ROLE_COMPANY_ADMIN"), 1, "127.0.0.1"));
        AiModelConfigRepository repo = mock(AiModelConfigRepository.class);
        AuditLogService audit = mock(AuditLogService.class);

        AiModelConfig previous = new AiModelConfig(
                101L, ProviderType.GEMINI, "gemini-3.5-flash-lite", ModelPurpose.CHAT, true, true, null, null, "{}");
        when(repo.findByCompanyIdAndPurposeAndDefaultConfigTrueAndEnabledTrue(101L, ModelPurpose.CHAT))
                .thenReturn(List.of(previous));
        when(repo.saveAndFlush(any(AiModelConfig.class))).thenAnswer(inv -> {
            AiModelConfig cfg = inv.getArgument(0);
            if (cfg.getId() == null) {
                ReflectionTestUtils.setField(cfg, "id", UUID.randomUUID());
            }
            return cfg;
        });

        ModelConfigApplicationService service = newService(
                repo, mock(ModelRoutingService.class), mock(ProviderClientRegistry.class), audit);

        ModelConfigResponse response = service.upsertDefaultRoute(new UpsertDefaultModelRequest(
                ProviderType.ANTHROPIC,
                "claude-sonnet-4-5-20250929",
                ModelPurpose.CHAT,
                4096,
                new BigDecimal("0.30"),
                false
        ));

        assertThat(previous.isDefaultConfig()).isFalse();
        assertThat(response.companyId()).isEqualTo(101L);
        assertThat(response.provider()).isEqualTo(ProviderType.ANTHROPIC);
        assertThat(response.modelName()).isEqualTo("claude-sonnet-4-5-20250929");
        verify(audit).recordEvent(
                eq(101L), eq(1001L), eq(null), eq("MODEL_CONFIG_UPDATED"),
                eq("ai_model_configs"), any(), eq(AuditOutcome.SUCCESS), eq("127.0.0.1"), any());
    }

    @Test
    void rejectsPlatformDefaultUpdateFromNonSystemAdmin() {
        TenantContextHolder.set(new TenantContext(101L, 1001L, "admin@acme.test", Set.of("ROLE_COMPANY_ADMIN"), 1, "127.0.0.1"));
        ModelConfigApplicationService service = newService(
                mock(AiModelConfigRepository.class),
                mock(ModelRoutingService.class),
                mock(ProviderClientRegistry.class),
                mock(AuditLogService.class));

        assertThatThrownBy(() -> service.upsertDefaultRoute(new UpsertDefaultModelRequest(
                ProviderType.OPENAI, "gpt-4.1-mini", ModelPurpose.CHAT, null, null, true)))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void rejectsAnthropicForEmbeddingAndRejectsDisabledOllama() {
        TenantContextHolder.set(new TenantContext(101L, 1001L, "admin@acme.test", Set.of("MODEL_CONFIG:WRITE"), 1, "127.0.0.1"));
        ModelConfigApplicationService service = newService(
                mock(AiModelConfigRepository.class),
                mock(ModelRoutingService.class),
                mock(ProviderClientRegistry.class),
                mock(AuditLogService.class));

        assertThatThrownBy(() -> service.upsertDefaultRoute(new UpsertDefaultModelRequest(
                ProviderType.ANTHROPIC, "claude-sonnet-4-5-20250929", ModelPurpose.EMBEDDING, null, null, false)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("embedding");

        assertThatThrownBy(() -> service.upsertDefaultRoute(new UpsertDefaultModelRequest(
                ProviderType.OLLAMA, "gpt-oss:120b-cloud", ModelPurpose.CHAT, null, null, false)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("disabled");
    }

    @Test
    void preventsCrossTenantDeleteOverride() {
        TenantContextHolder.set(new TenantContext(101L, 1001L, "admin@acme.test", Set.of("ROLE_COMPANY_ADMIN"), 1, "127.0.0.1"));
        AiModelConfigRepository repo = mock(AiModelConfigRepository.class);
        UUID otherTenantConfigId = UUID.randomUUID();
        AiModelConfig companyBConfig = new AiModelConfig(
                202L, ProviderType.OPENAI, "gpt-4.1-mini", ModelPurpose.CHAT, true, true, null, null, "{}");
        ReflectionTestUtils.setField(companyBConfig, "id", otherTenantConfigId);
        when(repo.findById(otherTenantConfigId)).thenReturn(Optional.of(companyBConfig));

        ModelConfigApplicationService service = newService(
                repo, mock(ModelRoutingService.class), mock(ProviderClientRegistry.class), mock(AuditLogService.class));

        assertThatThrownBy(() -> service.deleteOverride(otherTenantConfigId))
                .isInstanceOf(ResourceNotFoundException.class);
    }
}
