package com.bronx.ai.provider;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "bronx.ai.provider")
public record BronxAiProviderProperties(
        @NotBlank String defaultProvider,
        @NotNull @Valid OllamaProperties ollama
) {

    public record OllamaProperties(
            @NotBlank String baseUrl,
            String apiKey,
            @NotBlank String chatModel,
            @NotBlank String embeddingModel
    ) {
        public boolean hasApiKey() {
            return apiKey != null && !apiKey.isBlank();
        }
    }
}
