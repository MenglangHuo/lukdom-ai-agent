package com.bronx.ai.provider.config;

import com.bronx.ai.provider.entity.AiModelConfig.ProviderType;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;
import org.springframework.validation.annotation.Validated;

import java.util.Locale;
import java.util.Optional;

/**
 * Single-source-of-truth configuration for all AI LLM & embedding providers
 * ({@code OPENAI}, {@code GEMINI}, {@code ANTHROPIC}, {@code OLLAMA}) under
 * {@code bronx.ai.provider}.
 */
@Validated
@ConfigurationProperties(prefix = "bronx.ai.provider")
public record BronxAiProviderProperties(
        @NotBlank String defaultChatProvider,
        String fallbackChatProvider,
        @NotBlank String embeddingProvider,
        @Min(64) @Max(4096) int embeddingDimensions,
        @Min(500) @Max(60000) int connectTimeoutMs,
        @Min(1000) @Max(300000) int readTimeoutMs,
        @NotNull @Valid VendorProperties openai,
        @NotNull @Valid VendorProperties gemini,
        @NotNull @Valid AnthropicProperties anthropic,
        @NotNull @Valid VendorProperties ollama
) {

    @ConstructorBinding
    public BronxAiProviderProperties {
        defaultChatProvider = normalizeOrDefault(defaultChatProvider, "gemini");
        fallbackChatProvider = (fallbackChatProvider == null || fallbackChatProvider.isBlank())
                ? null
                : fallbackChatProvider.strip().toLowerCase(Locale.ROOT);
        embeddingProvider = normalizeOrDefault(embeddingProvider, "gemini");
        if (embeddingDimensions <= 0) {
            embeddingDimensions = 768;
        }
        if (connectTimeoutMs <= 0) {
            connectTimeoutMs = 5_000;
        }
        if (readTimeoutMs <= 0) {
            readTimeoutMs = 120_000;
        }
        if (openai == null) {
            openai = new VendorProperties(
                    true, "https://api.openai.com/v1", "", "gpt-4.1-mini", "text-embedding-3-small");
        }
        if (gemini == null) {
            gemini = new VendorProperties(
                    true,
                    "https://generativelanguage.googleapis.com/v1beta/openai",
                    "",
                    "gemini-3.5-flash-lite",
                    "gemini-embedding-001");
        }
        if (anthropic == null) {
            anthropic = new AnthropicProperties(
                    false, "https://api.anthropic.com", "", "claude-sonnet-4-5-20250929", 4096);
        }
        if (ollama == null) {
            ollama = new VendorProperties(
                    false, "http://localhost:11434", "", "gpt-oss:120b-cloud", "nomic-embed-text");
        }
    }

    public ProviderType defaultChatProviderType() {
        return parseProviderType(defaultChatProvider);
    }

    public Optional<ProviderType> fallbackChatProviderType() {
        if (fallbackChatProvider == null || fallbackChatProvider.isBlank()) {
            return Optional.empty();
        }
        return Optional.of(parseProviderType(fallbackChatProvider));
    }

    public ProviderType embeddingProviderType() {
        return parseProviderType(embeddingProvider);
    }

    public boolean isProviderEnabled(ProviderType provider) {
        return switch (provider) {
            case OPENAI -> openai.enabled();
            case GEMINI -> gemini.enabled();
            case ANTHROPIC -> anthropic.enabled();
            case OLLAMA -> ollama.enabled();
        };
    }

    public String chatModelFor(ProviderType provider) {
        return switch (provider) {
            case OPENAI -> openai.chatModel();
            case GEMINI -> gemini.chatModel();
            case ANTHROPIC -> anthropic.chatModel();
            case OLLAMA -> ollama.chatModel();
        };
    }

    public String embeddingModelFor(ProviderType provider) {
        return switch (provider) {
            case OPENAI -> openai.embeddingModel();
            case GEMINI -> gemini.embeddingModel();
            case OLLAMA -> ollama.embeddingModel();
            case ANTHROPIC -> throw new IllegalArgumentException(
                    "Anthropic does not provide an embedding API; configure openai, gemini, or ollama");
        };
    }

    public static ProviderType parseProviderType(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("Provider name must not be blank");
        }
        return switch (raw.strip().toUpperCase(Locale.ROOT)) {
            case "OPENAI" -> ProviderType.OPENAI;
            case "GEMINI" -> ProviderType.GEMINI;
            case "ANTHROPIC", "CLAUDE" -> ProviderType.ANTHROPIC;
            case "OLLAMA" -> ProviderType.OLLAMA;
            default -> throw new IllegalArgumentException("Unsupported AI provider: " + raw);
        };
    }

    private static String normalizeOrDefault(String value, String fallback) {
        return (value == null || value.isBlank()) ? fallback : value.strip().toLowerCase(Locale.ROOT);
    }

    public record VendorProperties(
            boolean enabled,
            @NotBlank String baseUrl,
            String apiKey,
            @NotBlank String chatModel,
            @NotBlank String embeddingModel
    ) {
        public boolean hasApiKey() {
            return hasUsableKey(apiKey);
        }
    }

    public record AnthropicProperties(
            boolean enabled,
            @NotBlank String baseUrl,
            String apiKey,
            @NotBlank String chatModel,
            @Min(1) @Max(64000) int defaultMaxTokens
    ) {
        public AnthropicProperties {
            if (defaultMaxTokens <= 0) {
                defaultMaxTokens = 4096;
            }
        }

        public boolean hasApiKey() {
            return hasUsableKey(apiKey);
        }
    }

    private static boolean hasUsableKey(String key) {
        if (key == null || key.isBlank()) {
            return false;
        }
        String trimmed = key.trim();
        return !"not-configured-set-in-env".equals(trimmed)
                && !"your-api-key-here".equals(trimmed);
    }
}
