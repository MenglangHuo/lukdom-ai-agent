package com.bronx.ai.provider;

import io.micrometer.observation.ObservationRegistry;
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

import java.util.List;
import java.util.Locale;

/**
 * Unified provider routing abstraction backed by Spring AI {@link ChatClient} / {@link ChatModel},
 * {@code ai_model_configs}, and {@link BronxAiProviderProperties}.
 * Domain/agent services never reference Ollama-specific or vendor-specific classes directly.
 */
@Service
public class ModelRoutingService {

    private final ObjectProvider<ChatModel> chatModelProvider;
    private final AiModelConfigRepository modelConfigRepository;
    private final BronxAiProviderProperties providerProperties;
    private final ToolExecutionExceptionProcessor toolExecutionExceptionProcessor;
    private final ObservationRegistry observationRegistry;

    public ModelRoutingService(
            ObjectProvider<ChatModel> chatModelProvider,
            AiModelConfigRepository modelConfigRepository,
            BronxAiProviderProperties providerProperties
    ) {
        this.chatModelProvider = chatModelProvider;
        this.modelConfigRepository = modelConfigRepository;
        this.providerProperties = providerProperties;
        this.toolExecutionExceptionProcessor = null;
        this.observationRegistry = ObservationRegistry.NOOP;
    }

    @Autowired
    public ModelRoutingService(
            ObjectProvider<ChatModel> chatModelProvider,
            AiModelConfigRepository modelConfigRepository,
            BronxAiProviderProperties providerProperties,
            ObjectProvider<ToolExecutionExceptionProcessor> toolExecutionExceptionProcessorProvider,
            ObjectProvider<ObservationRegistry> observationRegistryProvider
    ) {
        this.chatModelProvider = chatModelProvider;
        this.modelConfigRepository = modelConfigRepository;
        this.providerProperties = providerProperties;
        this.toolExecutionExceptionProcessor =
                toolExecutionExceptionProcessorProvider != null
                        ? toolExecutionExceptionProcessorProvider.getIfAvailable()
                        : null;
        this.observationRegistry =
                observationRegistryProvider != null
                        ? observationRegistryProvider.getIfAvailable(() -> ObservationRegistry.NOOP)
                        : ObservationRegistry.NOOP;
    }

    public record ResolvedChatRoute(
            String provider,
            String modelName,
            ToolCallingChatOptions chatOptions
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
        AiModelConfig config = modelConfigRepository
                .findFirstByCompanyIdAndPurposeAndDefaultConfigTrueAndEnabledTrue(
                        companyId, AiModelConfig.ModelPurpose.CHAT)
                .or(() -> modelConfigRepository
                        .findFirstByCompanyIdIsNullAndPurposeAndDefaultConfigTrueAndEnabledTrue(
                                AiModelConfig.ModelPurpose.CHAT))
                .orElse(null);

        if (config != null) {
            ToolCallingChatOptions.Builder<?> options = ToolCallingChatOptions.builder()
                    .model(config.getModelName());
            if (config.getMaxTokens() != null) {
                options.maxTokens(config.getMaxTokens());
            }
            if (config.getTemperature() != null) {
                options.temperature(config.getTemperature().doubleValue());
            }
            return new ResolvedChatRoute(
                    config.getProvider().name().toLowerCase(Locale.ROOT),
                    config.getModelName(),
                    options.build()
            );
        }

        String defaultProvider = providerProperties.defaultProvider().toLowerCase(Locale.ROOT);
        String defaultModel = providerProperties.ollama().chatModel();
        return new ResolvedChatRoute(
                defaultProvider,
                defaultModel,
                ToolCallingChatOptions.builder().model(defaultModel).build()
        );
    }

    /**
     * Builds a Spring AI {@link ChatClient} bound to the resolved route, tools, and advisors.
     */
    public RoutedChatClient openChatClient(
            long companyId,
            List<CallAdvisor> advisors,
            List<ToolCallback> toolCallbacks
    ) {
        ChatModel chatModel = chatModelProvider.getIfAvailable();
        if (chatModel == null) {
            throw new ModelUnavailableException("No Spring AI ChatModel bean is currently configured");
        }
        ResolvedChatRoute route = resolveChatRoute(companyId);
        ToolCallingChatOptions.Builder<?> optionsBuilder = (ToolCallingChatOptions.Builder<?>) route.chatOptions().mutate();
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
}
