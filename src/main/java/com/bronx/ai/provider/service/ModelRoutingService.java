package com.bronx.ai.provider.service;

import com.bronx.ai.provider.config.AiProviderConfiguration.ManagedDelegatingModel;
import com.bronx.ai.provider.config.BronxAiProviderProperties;
import com.bronx.ai.provider.entity.AiModelConfig;
import com.bronx.ai.provider.entity.AiModelConfig.ModelPurpose;
import com.bronx.ai.provider.entity.AiModelConfig.ProviderType;
import com.bronx.ai.provider.repository.AiModelConfigRepository;
import io.micrometer.observation.ObservationRegistry;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.ToolCallAdvisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisor;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.model.tool.DefaultToolCallingManager;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.execution.ToolExecutionExceptionProcessor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Unified provider routing abstraction backed by {@link ProviderClientRegistry},
 * {@code ai_model_configs}, and {@link BronxAiProviderProperties}.
 *
 * <p>Resolves tenant-specific or platform-default chat and embedding models across
 * {@code OPENAI}, {@code GEMINI}, {@code ANTHROPIC}, and optional {@code OLLAMA}
 * without leaking vendor-specific code into business/agent services.</p>
 */
@Service
public class ModelRoutingService {

    private static final Logger log = LoggerFactory.getLogger(ModelRoutingService.class);

    private final ObjectProvider<ChatModel> chatModelProvider;
    private final ProviderClientRegistry clientRegistry;
    private final AiModelConfigRepository modelConfigRepository;
    private final BronxAiProviderProperties providerProperties;
    private final ToolExecutionExceptionProcessor toolExecutionExceptionProcessor;
    private final ObservationRegistry observationRegistry;

    public ModelRoutingService(
            ObjectProvider<ChatModel> chatModelProvider,
            AiModelConfigRepository modelConfigRepository,
            BronxAiProviderProperties providerProperties
    ) {
        this(chatModelProvider, null, modelConfigRepository, providerProperties, null, null);
    }

    @Autowired
    public ModelRoutingService(
            ObjectProvider<ChatModel> chatModelProvider,
            ObjectProvider<ProviderClientRegistry> clientRegistryProvider,
            AiModelConfigRepository modelConfigRepository,
            BronxAiProviderProperties providerProperties,
            ObjectProvider<ToolExecutionExceptionProcessor> toolExecutionExceptionProcessorProvider,
            ObjectProvider<ObservationRegistry> observationRegistryProvider
    ) {
        this.chatModelProvider = chatModelProvider;
        this.clientRegistry = clientRegistryProvider != null ? clientRegistryProvider.getIfAvailable() : null;
        this.modelConfigRepository = Objects.requireNonNull(modelConfigRepository, "modelConfigRepository");
        this.providerProperties = Objects.requireNonNull(providerProperties, "providerProperties");
        this.toolExecutionExceptionProcessor = toolExecutionExceptionProcessorProvider != null
                ? toolExecutionExceptionProcessorProvider.getIfAvailable()
                : null;
        this.observationRegistry = observationRegistryProvider != null
                ? observationRegistryProvider.getIfAvailable(() -> ObservationRegistry.NOOP)
                : ObservationRegistry.NOOP;
    }

    public record ResolvedChatRoute(
            String provider,
            String modelName,
            ToolCallingChatOptions chatOptions
    ) {
        public ProviderType providerType() {
            return BronxAiProviderProperties.parseProviderType(provider);
        }
    }

    public record ResolvedEmbeddingRoute(
            ProviderType providerType,
            String modelName,
            int dimensions
    ) {}

    public record RoutedChatClient(
            ChatClient chatClient,
            ResolvedChatRoute route
    ) {}

    public static final class ModelUnavailableException extends RuntimeException {
        public ModelUnavailableException(String message) {
            super(message);
        }
    }

    /**
     * Resolves the effective chat route for {@code companyId}:
     * tenant default {@code ai_model_configs} -> platform default -> {@link BronxAiProviderProperties}.
     */
    @Transactional(readOnly = true)
    public ResolvedChatRoute resolveChatRoute(long companyId) {
        AiModelConfig config = findDefaultConfig(companyId, ModelPurpose.CHAT).orElse(null);
        if (config != null) {
            ProviderType configuredProvider = config.getProvider();
            if (providerProperties.isProviderEnabled(configuredProvider)) {
                return buildRoute(
                        configuredProvider,
                        config.getModelName(),
                        config.getMaxTokens(),
                        config.getTemperature() != null ? config.getTemperature().doubleValue() : null);
            }
            log.atWarn()
                    .addKeyValue("companyId", companyId)
                    .addKeyValue("disabledProvider", configuredProvider)
                    .log("Configured CHAT provider is disabled; checking fallback/default route");
        }

        ProviderType defaultProvider = providerProperties.defaultChatProviderType();
        if (providerProperties.isProviderEnabled(defaultProvider)) {
            return buildRoute(
                    defaultProvider,
                    providerProperties.chatModelFor(defaultProvider),
                    null,
                    null);
        }

        Optional<ResolvedChatRoute> fallback = resolveFallbackChatRoute(defaultProvider);
        if (fallback.isPresent()) {
            return fallback.get();
        }
        throw new ModelUnavailableException(
                "No enabled AI chat provider is configured (default=" + defaultProvider + ")");
    }

    /**
     * Returns an optional fallback chat route when {@code bronx.ai.provider.fallback-chat-provider}
     * is configured, enabled, and distinct from {@code primaryProvider}.
     */
    public Optional<ResolvedChatRoute> resolveFallbackChatRoute(ProviderType primaryProvider) {
        return providerProperties.fallbackChatProviderType()
                .filter(fb -> fb != primaryProvider && providerProperties.isProviderEnabled(fb))
                .map(fb -> buildRoute(fb, providerProperties.chatModelFor(fb), null, null));
    }

    /**
     * Resolves the effective embedding route for {@code companyId}:
     * tenant default {@code ai_model_configs} -> platform default -> {@link BronxAiProviderProperties}.
     */
    @Transactional(readOnly = true)
    public ResolvedEmbeddingRoute resolveEmbeddingRoute(long companyId) {
        AiModelConfig config = findDefaultConfig(companyId, ModelPurpose.EMBEDDING).orElse(null);
        if (config != null
                && config.getProvider() != ProviderType.ANTHROPIC
                && providerProperties.isProviderEnabled(config.getProvider())) {
            return new ResolvedEmbeddingRoute(
                    config.getProvider(),
                    config.getModelName(),
                    providerProperties.embeddingDimensions());
        }
        ProviderType defaultEmbed = providerProperties.embeddingProviderType();
        return new ResolvedEmbeddingRoute(
                defaultEmbed,
                providerProperties.embeddingModelFor(defaultEmbed),
                providerProperties.embeddingDimensions());
    }

    /**
     * Builds a Spring AI {@link ChatClient} bound to the company's resolved route, tools, and advisors.
     */
    public RoutedChatClient openChatClient(
            long companyId,
            List<CallAdvisor> advisors,
            List<ToolCallback> toolCallbacks
    ) {
        ResolvedChatRoute route = resolveChatRoute(companyId);
        return openChatClientForRoute(route, advisors, toolCallbacks);
    }

    /**
     * Builds a Spring AI {@link ChatClient} for an explicit {@link ResolvedChatRoute}
     * (used by primary routing and automatic provider failover).
     */
    public RoutedChatClient openChatClientForRoute(
            ResolvedChatRoute route,
            List<CallAdvisor> advisors,
            List<ToolCallback> toolCallbacks
    ) {
        ChatModel chatModel = selectChatModel(route.providerType());
        // Must mutate ToolCallingChatOptions (not plain ChatOptions) to attach filtered ToolCallbacks.
        ToolCallingChatOptions.Builder<?> optionsBuilder =
                (ToolCallingChatOptions.Builder<?>) route.chatOptions().mutate();
        if (toolCallbacks != null && !toolCallbacks.isEmpty()) {
            optionsBuilder.toolCallbacks(toolCallbacks);
        }

        ChatClient.Builder builder;
        if (toolExecutionExceptionProcessor != null) {
            ToolCallingManager toolCallingManager = DefaultToolCallingManager.builder()
                    .observationRegistry(observationRegistry)
                    .toolExecutionExceptionProcessor(toolExecutionExceptionProcessor)
                    .build();
            builder = ChatClient.builder(
                    chatModel,
                    observationRegistry,
                    null,
                    null,
                    ToolCallAdvisor.builder().toolCallingManager(toolCallingManager));
        } else {
            builder = ChatClient.builder(chatModel);
        }
        builder.defaultOptions(optionsBuilder);
        if (advisors != null && !advisors.isEmpty()) {
            builder.defaultAdvisors(advisors.toArray(CallAdvisor[]::new));
        }
        return new RoutedChatClient(builder.build(), route);
    }

    private Optional<AiModelConfig> findDefaultConfig(long companyId, ModelPurpose purpose) {
        return modelConfigRepository
                .findFirstByCompanyIdAndPurposeAndDefaultConfigTrueAndEnabledTrue(companyId, purpose)
                .or(() -> modelConfigRepository
                        .findFirstByCompanyIdIsNullAndPurposeAndDefaultConfigTrueAndEnabledTrue(purpose));
    }

    private ChatModel selectChatModel(ProviderType providerType) {
        ChatModel beanChatModel = chatModelProvider != null ? chatModelProvider.getIfAvailable() : null;
        if (beanChatModel != null && !(beanChatModel instanceof ManagedDelegatingModel)) {
            // Test overrides (for example @MockitoBean ChatModel) take precedence cleanly.
            return beanChatModel;
        }
        if (clientRegistry != null) {
            return clientRegistry.getChatModel(providerType);
        }
        if (beanChatModel != null) {
            return beanChatModel;
        }
        throw new ModelUnavailableException("No Spring AI ChatModel is available for provider " + providerType);
    }

    private ResolvedChatRoute buildRoute(
            ProviderType provider,
            String modelName,
            Integer maxTokens,
            Double temperature
    ) {
        String effectiveModel = (modelName == null || modelName.isBlank())
                ? providerProperties.chatModelFor(provider)
                : modelName.strip();
        ToolCallingChatOptions.Builder<?> options = ToolCallingChatOptions.builder()
                .model(effectiveModel);

        Integer effectiveMaxTokens = maxTokens;
        if (effectiveMaxTokens == null && provider == ProviderType.ANTHROPIC) {
            effectiveMaxTokens = providerProperties.anthropic().defaultMaxTokens();
        }
        if (effectiveMaxTokens != null) {
            options.maxTokens(effectiveMaxTokens);
        }
        if (temperature != null) {
            options.temperature(temperature);
        }
        return new ResolvedChatRoute(
                provider.name().toLowerCase(Locale.ROOT),
                effectiveModel,
                options.build());
    }
}
