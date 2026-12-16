package com.bronx.ai.provider.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.bronx.ai.provider.config.BronxAiProviderProperties;
import com.bronx.ai.provider.config.BronxAiProviderProperties.AnthropicProperties;
import com.bronx.ai.provider.config.BronxAiProviderProperties.VendorProperties;
import com.bronx.ai.provider.entity.AiModelConfig;
import com.bronx.ai.provider.entity.AiModelConfig.ModelPurpose;
import com.bronx.ai.provider.entity.AiModelConfig.ProviderType;
import com.bronx.ai.provider.repository.AiModelConfigRepository;
import java.math.BigDecimal;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.ObjectProvider;

class ModelRoutingServiceTest {

    private static BronxAiProviderProperties defaultProps(boolean ollamaEnabled, boolean anthropicEnabled) {
        return new BronxAiProviderProperties(
                "gemini",
                "openai",
                "gemini",
                768,
                5000,
                30000,
                new VendorProperties(true, "https://api.openai.com/v1", "sk-openai", "gpt-4.1-mini", "text-embedding-3-small"),
                new VendorProperties(true, "https://generativelanguage.googleapis.com/v1beta/openai", "sk-gemini", "gemini-3.5-flash-lite", "gemini-embedding-001"),
                new AnthropicProperties(anthropicEnabled, "https://api.anthropic.com", "sk-anthropic", "claude-sonnet-4-5-20250929", 4096),
                new VendorProperties(ollamaEnabled, "http://localhost:11434", "", "gpt-oss:120b-cloud", "nomic-embed-text")
        );
    }

    private static <T> ObjectProvider<T> singletonProvider(T value) {
        return new ObjectProvider<>() {
            @Override
            public T getObject() throws BeansException {
                return value;
            }

            @Override
            public T getObject(Object... args) throws BeansException {
                return value;
            }

            @Override
            public T getIfAvailable() throws BeansException {
                return value;
            }

            @Override
            public T getIfUnique() throws BeansException {
                return value;
            }
        };
    }

    @Test
    void resolvesTenantChatOverrideBeforePlatformAndConfigDefaults() {
        AiModelConfigRepository repo = mock(AiModelConfigRepository.class);
        AiModelConfig tenantConfig = new AiModelConfig(
                101L,
                ProviderType.OPENAI,
                "gpt-4.1",
                ModelPurpose.CHAT,
                true,
                true,
                2048,
                new BigDecimal("0.20"),
                "{}");
        when(repo.findFirstByCompanyIdAndPurposeAndDefaultConfigTrueAndEnabledTrue(101L, ModelPurpose.CHAT))
                .thenReturn(Optional.of(tenantConfig));

        var service = new ModelRoutingService(
                singletonProvider(mock(ChatModel.class)), repo, defaultProps(false, false));

        ModelRoutingService.ResolvedChatRoute route = service.resolveChatRoute(101L);
        assertThat(route.provider()).isEqualTo("openai");
        assertThat(route.modelName()).isEqualTo("gpt-4.1");
        assertThat(route.chatOptions().getMaxTokens()).isEqualTo(2048);
        assertThat(route.chatOptions().getTemperature()).isEqualTo(0.2);
    }

    @Test
    void resolvesAnthropicChatRouteWithConfiguredDefaultMaxTokensWhenUnset() {
        AiModelConfigRepository repo = mock(AiModelConfigRepository.class);
        AiModelConfig tenantConfig = new AiModelConfig(
                202L,
                ProviderType.ANTHROPIC,
                "claude-sonnet-4-5-20250929",
                ModelPurpose.CHAT,
                true,
                true,
                null,
                null,
                "{}");
        when(repo.findFirstByCompanyIdAndPurposeAndDefaultConfigTrueAndEnabledTrue(202L, ModelPurpose.CHAT))
                .thenReturn(Optional.of(tenantConfig));

        var service = new ModelRoutingService(
                singletonProvider(mock(ChatModel.class)), repo, defaultProps(false, true));

        ModelRoutingService.ResolvedChatRoute route = service.resolveChatRoute(202L);
        assertThat(route.providerType()).isEqualTo(ProviderType.ANTHROPIC);
        assertThat(route.chatOptions().getMaxTokens()).isEqualTo(4096);
    }

    @Test
    void skipsDisabledOllamaOverrideAndFallsBackToPlatformOrPropertyDefault() {
        AiModelConfigRepository repo = mock(AiModelConfigRepository.class);
        AiModelConfig disabledOllama = new AiModelConfig(
                303L,
                ProviderType.OLLAMA,
                "llama3.3",
                ModelPurpose.CHAT,
                true,
                true,
                null,
                null,
                "{}");
        when(repo.findFirstByCompanyIdAndPurposeAndDefaultConfigTrueAndEnabledTrue(303L, ModelPurpose.CHAT))
                .thenReturn(Optional.of(disabledOllama));
        when(repo.findFirstByCompanyIdIsNullAndPurposeAndDefaultConfigTrueAndEnabledTrue(ModelPurpose.CHAT))
                .thenReturn(Optional.empty());

        var service = new ModelRoutingService(
                singletonProvider(mock(ChatModel.class)), repo, defaultProps(false, false));

        ModelRoutingService.ResolvedChatRoute route = service.resolveChatRoute(303L);
        assertThat(route.providerType()).isEqualTo(ProviderType.GEMINI);
        assertThat(route.modelName()).isEqualTo("gemini-3.5-flash-lite");
    }

    @Test
    void resolvesTenantEmbeddingRouteAndFallbackChatProvider() {
        AiModelConfigRepository repo = mock(AiModelConfigRepository.class);
        AiModelConfig tenantEmbedding = new AiModelConfig(
                101L,
                ProviderType.OPENAI,
                "text-embedding-3-small",
                ModelPurpose.EMBEDDING,
                true,
                true,
                null,
                null,
                "{}");
        when(repo.findFirstByCompanyIdAndPurposeAndDefaultConfigTrueAndEnabledTrue(101L, ModelPurpose.EMBEDDING))
                .thenReturn(Optional.of(tenantEmbedding));

        var service = new ModelRoutingService(
                singletonProvider(mock(ChatModel.class)), repo, defaultProps(false, true));

        ModelRoutingService.ResolvedEmbeddingRoute embRoute = service.resolveEmbeddingRoute(101L);
        assertThat(embRoute.providerType()).isEqualTo(ProviderType.OPENAI);
        assertThat(embRoute.modelName()).isEqualTo("text-embedding-3-small");

        Optional<ModelRoutingService.ResolvedChatRoute> fallback =
                service.resolveFallbackChatRoute(ProviderType.GEMINI);
        assertThat(fallback).isPresent();
        assertThat(fallback.get().providerType()).isEqualTo(ProviderType.OPENAI);
        assertThat(service.resolveFallbackChatRoute(ProviderType.OPENAI)).isEmpty();
    }

    @Test
    void failsFastWhenConfiguredDefaultProviderIsDisabledAndNoOverrideExists() {
        AiModelConfigRepository repo = mock(AiModelConfigRepository.class);
        when(repo.findFirstByCompanyIdAndPurposeAndDefaultConfigTrueAndEnabledTrue(404L, ModelPurpose.CHAT))
                .thenReturn(Optional.empty());
        when(repo.findFirstByCompanyIdIsNullAndPurposeAndDefaultConfigTrueAndEnabledTrue(ModelPurpose.CHAT))
                .thenReturn(Optional.empty());

        BronxAiProviderProperties ollamaDefaultDisabled = new BronxAiProviderProperties(
                "ollama",
                null,
                "gemini",
                768,
                5000,
                30000,
                new VendorProperties(true, "https://api.openai.com/v1", "sk-openai", "gpt-4.1-mini", "text-embedding-3-small"),
                new VendorProperties(true, "https://generativelanguage.googleapis.com/v1beta/openai", "sk-gemini", "gemini-3.5-flash-lite", "gemini-embedding-001"),
                new AnthropicProperties(false, "https://api.anthropic.com", "", "claude-sonnet-4-5-20250929", 4096),
                new VendorProperties(false, "http://localhost:11434", "", "gpt-oss:120b-cloud", "nomic-embed-text")
        );

        var service = new ModelRoutingService(
                singletonProvider(mock(ChatModel.class)), repo, ollamaDefaultDisabled);
        assertThatThrownBy(() -> service.resolveChatRoute(404L))
                .isInstanceOf(ModelRoutingService.ModelUnavailableException.class)
                .hasMessageContaining("OLLAMA");
    }
}
