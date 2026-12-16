package com.bronx.ai.provider.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bronx.ai.provider.config.BronxAiProviderProperties.AnthropicProperties;
import com.bronx.ai.provider.config.BronxAiProviderProperties.VendorProperties;
import com.bronx.ai.provider.entity.AiModelConfig.ProviderType;
import org.junit.jupiter.api.Test;

class BronxAiProviderPropertiesTest {

    @Test
    void detectsConfiguredVsPlaceholderKeysAcrossVendors() {
        var missingKey = new VendorProperties(true, "https://api.openai.com/v1", null, "gpt-4.1-mini", "text-embedding-3-small");
        var blankKey = new VendorProperties(true, "https://api.openai.com/v1", "   ", "gpt-4.1-mini", "text-embedding-3-small");
        var placeholder = new VendorProperties(
                true, "https://api.openai.com/v1", "not-configured-set-in-env", "gpt-4.1-mini", "text-embedding-3-small");
        var valid = new VendorProperties(true, "https://api.openai.com/v1", "sk-live-secret", "gpt-4.1-mini", "text-embedding-3-small");
        var anthropic = new AnthropicProperties(true, "https://api.anthropic.com", "sk-ant-123", "claude-sonnet-4-5-20250929", 0);

        assertThat(missingKey.hasApiKey()).isFalse();
        assertThat(blankKey.hasApiKey()).isFalse();
        assertThat(placeholder.hasApiKey()).isFalse();
        assertThat(valid.hasApiKey()).isTrue();
        assertThat(anthropic.hasApiKey()).isTrue();
        assertThat(anthropic.defaultMaxTokens()).isEqualTo(4096);
    }

    @Test
    void parsesProviderNamesCaseInsensitivelyIncludingClaudeAlias() {
        assertThat(BronxAiProviderProperties.parseProviderType("openai")).isEqualTo(ProviderType.OPENAI);
        assertThat(BronxAiProviderProperties.parseProviderType("GEMINI")).isEqualTo(ProviderType.GEMINI);
        assertThat(BronxAiProviderProperties.parseProviderType("claude")).isEqualTo(ProviderType.ANTHROPIC);
        assertThat(BronxAiProviderProperties.parseProviderType("anthropic")).isEqualTo(ProviderType.ANTHROPIC);
        assertThat(BronxAiProviderProperties.parseProviderType("ollama")).isEqualTo(ProviderType.OLLAMA);
        assertThatThrownBy(() -> BronxAiProviderProperties.parseProviderType("unknown"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void appliesSafeDefaultsAndDisablesOllamaByDefault() {
        var props = new BronxAiProviderProperties(
                null, null, null, 0, 0, 0, null, null, null, null);

        assertThat(props.defaultChatProviderType()).isEqualTo(ProviderType.GEMINI);
        assertThat(props.fallbackChatProviderType()).isEmpty();
        assertThat(props.embeddingProviderType()).isEqualTo(ProviderType.GEMINI);
        assertThat(props.embeddingDimensions()).isEqualTo(768);
        assertThat(props.isProviderEnabled(ProviderType.OLLAMA)).isFalse();
        assertThat(props.isProviderEnabled(ProviderType.OPENAI)).isTrue();
        assertThat(props.isProviderEnabled(ProviderType.GEMINI)).isTrue();
        assertThat(props.chatModelFor(ProviderType.ANTHROPIC)).isEqualTo("claude-sonnet-4-5-20250929");
        assertThatThrownBy(() -> props.embeddingModelFor(ProviderType.ANTHROPIC))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
