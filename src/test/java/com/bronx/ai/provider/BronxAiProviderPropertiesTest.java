package com.bronx.ai.provider;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class BronxAiProviderPropertiesTest {

    @Test
    void hasApiKeyReturnsFalseWhenNullOrBlank() {
        var nullKey = new BronxAiProviderProperties.OllamaProperties(
                "http://localhost:11434", null, "llama3", "nomic-embed-text");
        var blankKey = new BronxAiProviderProperties.OllamaProperties(
                "http://localhost:11434", "   ", "llama3", "nomic-embed-text");

        assertThat(nullKey.hasApiKey()).isFalse();
        assertThat(blankKey.hasApiKey()).isFalse();
    }

    @Test
    void hasApiKeyReturnsTrueWhenPresent() {
        var withKey = new BronxAiProviderProperties.OllamaProperties(
                "https://ollama.com", "test-api-key", "gpt-oss:120b-cloud", "nomic-embed-text");

        assertThat(withKey.hasApiKey()).isTrue();
    }
}
