package com.bronx.ai.provider.config;

import com.bronx.ai.provider.service.ProviderClientRegistry;
import java.util.List;
import java.util.Objects;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingOptions;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Registers a single delegating {@link ChatModel} and {@link EmbeddingModel} bean backed
 * by {@link ProviderClientRegistry}, keeping Spring context unambiguous for both runtime
 * per-company routing and {@code @MockitoBean} integration tests.
 */
@Configuration
public class AiProviderConfiguration {

    /**
     * Marker interface distinguishing the platform's delegating bean from test mocks.
     */
    public interface ManagedDelegatingModel {}

    @Bean
    @ConditionalOnMissingBean(ChatModel.class)
    public ChatModel primaryChatModel(
            ProviderClientRegistry registry,
            BronxAiProviderProperties properties
    ) {
        return new DelegatingChatModel(registry, properties);
    }

    @Bean
    @ConditionalOnMissingBean(EmbeddingModel.class)
    public EmbeddingModel primaryEmbeddingModel(
            ProviderClientRegistry registry,
            BronxAiProviderProperties properties
    ) {
        return new DelegatingEmbeddingModel(registry, properties);
    }

    private static final class DelegatingChatModel implements ChatModel, ManagedDelegatingModel {

        private final ProviderClientRegistry registry;
        private final BronxAiProviderProperties properties;

        private DelegatingChatModel(
                ProviderClientRegistry registry,
                BronxAiProviderProperties properties
        ) {
            this.registry = Objects.requireNonNull(registry, "registry");
            this.properties = Objects.requireNonNull(properties, "properties");
        }

        @Override
        public ChatResponse call(Prompt prompt) {
            return delegate().call(prompt);
        }

        @Override
        public reactor.core.publisher.Flux<ChatResponse> stream(Prompt prompt) {
            return delegate().stream(prompt);
        }

        @Override
        public ChatOptions getOptions() {
            return delegate().getOptions();
        }

        @Override
        public ChatOptions getDefaultOptions() {
            return delegate().getDefaultOptions();
        }

        private ChatModel delegate() {
            return registry.getChatModel(properties.defaultChatProviderType());
        }
    }

    private static final class DelegatingEmbeddingModel implements EmbeddingModel, ManagedDelegatingModel {

        private final ProviderClientRegistry registry;
        private final BronxAiProviderProperties properties;

        private DelegatingEmbeddingModel(
                ProviderClientRegistry registry,
                BronxAiProviderProperties properties
        ) {
            this.registry = Objects.requireNonNull(registry, "registry");
            this.properties = Objects.requireNonNull(properties, "properties");
        }

        @Override
        public EmbeddingResponse call(EmbeddingRequest request) {
            return delegate().call(request);
        }

        @Override
        public float[] embed(Document document) {
            return delegate().embed(document);
        }

        @Override
        public float[] embed(String text) {
            return delegate().embed(text);
        }

        @Override
        public List<float[]> embed(List<String> texts) {
            return delegate().embed(texts);
        }

        @Override
        public int dimensions() {
            return properties.embeddingDimensions();
        }

        private EmbeddingModel delegate() {
            var provider = properties.embeddingProviderType();
            return registry.getEmbeddingModel(provider, properties.embeddingModelFor(provider));
        }
    }
}
