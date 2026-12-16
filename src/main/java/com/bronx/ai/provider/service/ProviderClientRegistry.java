package com.bronx.ai.provider.service;

import com.anthropic.client.AnthropicClient;
import com.anthropic.client.AnthropicClientAsync;
import com.bronx.ai.provider.config.BronxAiProviderProperties;
import com.bronx.ai.provider.config.BronxAiProviderProperties.AnthropicProperties;
import com.bronx.ai.provider.config.BronxAiProviderProperties.VendorProperties;
import com.bronx.ai.provider.entity.AiModelConfig.ProviderType;
import com.openai.client.OpenAIClient;
import com.openai.client.OpenAIClientAsync;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import java.io.IOException;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import okhttp3.MediaType;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.anthropic.AnthropicChatModel;
import org.springframework.ai.anthropic.AnthropicChatOptions;
import org.springframework.ai.anthropic.AnthropicSetup;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.document.MetadataMode;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.ollama.OllamaChatModel;
import org.springframework.ai.ollama.OllamaEmbeddingModel;
import org.springframework.ai.ollama.api.OllamaApi;
import org.springframework.ai.ollama.api.OllamaChatOptions;
import org.springframework.ai.ollama.api.OllamaEmbeddingOptions;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.OpenAiEmbeddingModel;
import org.springframework.ai.openai.OpenAiEmbeddingOptions;
import org.springframework.ai.openai.http.okhttp.OpenAiHttpClientBuilderCustomizer;
import org.springframework.ai.openai.setup.OpenAiSetup;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.reactive.function.client.WebClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Lazily builds and caches isolated Spring AI {@link ChatModel} and {@link EmbeddingModel}
 * clients per {@link ProviderType} from the unified {@link BronxAiProviderProperties} block.
 *
 * <p>Disabled providers (for example Ollama when {@code bronx.ai.provider.ollama.enabled=false})
 * never instantiate network clients or Spring beans.</p>
 */
@Component
public class ProviderClientRegistry {

    private static final Logger log = LoggerFactory.getLogger(ProviderClientRegistry.class);
    private static final MediaType APPLICATION_JSON = MediaType.parse("application/json");

    private final BronxAiProviderProperties properties;
    private final ObservationRegistry observationRegistry;
    private final MeterRegistry meterRegistry;
    private final JsonMapper jsonMapper;
    private final ConcurrentMap<ProviderType, ChatModel> chatModels = new ConcurrentHashMap<>();
    private final ConcurrentMap<String, EmbeddingModel> embeddingModels = new ConcurrentHashMap<>();

    public ProviderClientRegistry(
            BronxAiProviderProperties properties,
            ObjectProvider<ObservationRegistry> observationRegistryProvider,
            ObjectProvider<MeterRegistry> meterRegistryProvider
    ) {
        this(properties, observationRegistryProvider, meterRegistryProvider, null);
    }

    @Autowired
    public ProviderClientRegistry(
            BronxAiProviderProperties properties,
            ObjectProvider<ObservationRegistry> observationRegistryProvider,
            ObjectProvider<MeterRegistry> meterRegistryProvider,
            ObjectProvider<JsonMapper> jsonMapperProvider
    ) {
        this.properties = Objects.requireNonNull(properties, "properties");
        this.observationRegistry = observationRegistryProvider != null
                ? observationRegistryProvider.getIfAvailable(() -> ObservationRegistry.NOOP)
                : ObservationRegistry.NOOP;
        this.meterRegistry = meterRegistryProvider != null
                ? meterRegistryProvider.getIfAvailable()
                : null;
        this.jsonMapper = jsonMapperProvider != null
                ? jsonMapperProvider.getIfAvailable(() -> JsonMapper.builder().build())
                : JsonMapper.builder().build();
    }

    public ChatModel getChatModel(ProviderType provider) {
        Objects.requireNonNull(provider, "provider");
        if (!properties.isProviderEnabled(provider)) {
            throw new ModelRoutingService.ModelUnavailableException(
                    "AI chat provider '" + provider + "' is disabled in configuration");
        }
        return chatModels.computeIfAbsent(provider, this::createChatModel);
    }

    public EmbeddingModel getEmbeddingModel(ProviderType provider, String modelName) {
        Objects.requireNonNull(provider, "provider");
        if (provider == ProviderType.ANTHROPIC) {
            throw new ModelRoutingService.ModelUnavailableException(
                    "Anthropic does not provide an embedding API; use OPENAI, GEMINI, or OLLAMA");
        }
        if (!properties.isProviderEnabled(provider)) {
            throw new ModelRoutingService.ModelUnavailableException(
                    "AI embedding provider '" + provider + "' is disabled in configuration");
        }
        String effectiveModel = (modelName == null || modelName.isBlank())
                ? properties.embeddingModelFor(provider)
                : modelName.strip();
        String cacheKey = provider.name() + ":" + effectiveModel + ":" + properties.embeddingDimensions();
        return embeddingModels.computeIfAbsent(
                cacheKey, ignored -> createEmbeddingModel(provider, effectiveModel));
    }

    public List<ProviderType> enabledChatProviders() {
        return Arrays.stream(ProviderType.values())
                .filter(properties::isProviderEnabled)
                .toList();
    }

    public List<ProviderType> enabledEmbeddingProviders() {
        return Arrays.stream(ProviderType.values())
                .filter(p -> p != ProviderType.ANTHROPIC && properties.isProviderEnabled(p))
                .toList();
    }

    private ChatModel createChatModel(ProviderType provider) {
        return switch (provider) {
            case OPENAI -> createOpenAiCompatibleChatModel(ProviderType.OPENAI, properties.openai());
            case GEMINI -> createOpenAiCompatibleChatModel(ProviderType.GEMINI, properties.gemini());
            case ANTHROPIC -> createAnthropicChatModel(properties.anthropic());
            case OLLAMA -> createOllamaChatModel(properties.ollama());
        };
    }

    private EmbeddingModel createEmbeddingModel(ProviderType provider, String modelName) {
        return switch (provider) {
            case OPENAI -> createOpenAiCompatibleEmbeddingModel(
                    ProviderType.OPENAI, properties.openai(), modelName);
            case GEMINI -> createOpenAiCompatibleEmbeddingModel(
                    ProviderType.GEMINI, properties.gemini(), modelName);
            case OLLAMA -> createOllamaEmbeddingModel(properties.ollama(), modelName);
            case ANTHROPIC -> throw new ModelRoutingService.ModelUnavailableException(
                    "Anthropic does not provide an embedding API");
        };
    }

    private ChatModel createOpenAiCompatibleChatModel(ProviderType provider, VendorProperties vendor) {
        OpenAIClient client = buildOpenAiClient(provider, vendor);
        OpenAIClientAsync asyncClient = buildOpenAiAsyncClient(provider, vendor);
        return OpenAiChatModel.builder()
                .openAiClient(client)
                .openAiClientAsync(asyncClient)
                .options(OpenAiChatOptions.builder().model(vendor.chatModel()).build())
                .observationRegistry(observationRegistry)
                .meterRegistry(meterRegistry)
                .build();
    }

    private EmbeddingModel createOpenAiCompatibleEmbeddingModel(
            ProviderType provider,
            VendorProperties vendor,
            String modelName
    ) {
        OpenAIClient client = buildOpenAiClient(provider, vendor);
        return OpenAiEmbeddingModel.builder()
                .openAiClient(client)
                .options(OpenAiEmbeddingOptions.builder()
                        .model(modelName)
                        .dimensions(properties.embeddingDimensions())
                        .build())
                .metadataMode(MetadataMode.EMBED)
                .observationRegistry(observationRegistry)
                .build();
    }

    private OpenAIClient buildOpenAiClient(ProviderType provider, VendorProperties vendor) {
        if (!vendor.hasApiKey()) {
            throw new ModelRoutingService.ModelUnavailableException(
                    "API key is not configured for provider " + provider);
        }
        return OpenAiSetup.setupSyncClient(
                vendor.baseUrl(),
                vendor.apiKey().trim(),
                null,
                null,
                null,
                null,
                false,
                false,
                vendor.chatModel(),
                Duration.ofMillis(properties.readTimeoutMs()),
                1,
                null,
                null,
                observationRegistry,
                meterRegistry,
                List.of(createEmbeddingCompatibilityCustomizer(vendor.embeddingModel(), jsonMapper))
        );
    }

    private OpenAIClientAsync buildOpenAiAsyncClient(ProviderType provider, VendorProperties vendor) {
        if (!vendor.hasApiKey()) {
            throw new ModelRoutingService.ModelUnavailableException(
                    "API key is not configured for provider " + provider);
        }
        return OpenAiSetup.setupAsyncClient(
                vendor.baseUrl(),
                vendor.apiKey().trim(),
                null,
                null,
                null,
                null,
                false,
                false,
                vendor.chatModel(),
                Duration.ofMillis(properties.readTimeoutMs()),
                1,
                null,
                null,
                observationRegistry,
                meterRegistry,
                List.of(createEmbeddingCompatibilityCustomizer(vendor.embeddingModel(), jsonMapper))
        );
    }

    /**
     * Normalizes OpenAI-compatible {@code /embeddings} JSON responses (e.g. Google Gemini) that omit
     * the {@code usage} object required by Spring AI 2.0.3 {@link OpenAiEmbeddingModel}.
     */
    static OpenAiHttpClientBuilderCustomizer createEmbeddingCompatibilityCustomizer(
            String fallbackModel,
            JsonMapper jsonMapper
    ) {
        return builder -> builder.interceptor(chain -> {
            Response response = chain.proceed(chain.request());
            if (!chain.request().url().encodedPath().endsWith("/embeddings")
                    || !response.isSuccessful()
                    || response.body() == null) {
                return response;
            }
            return normalizeEmbeddingResponse(response, fallbackModel, jsonMapper);
        });
    }

    private static Response normalizeEmbeddingResponse(
            Response response,
            String fallbackModel,
            JsonMapper jsonMapper
    ) throws IOException {
        ResponseBody body = response.body();
        if (body == null) {
            return response;
        }
        MediaType contentType = body.contentType();
        if (contentType != null && !isJsonMediaType(contentType)) {
            return response;
        }
        byte[] rawBytes = body.bytes();
        MediaType effectiveType = contentType != null ? contentType : APPLICATION_JSON;
        try {
            JsonNode tree = jsonMapper.readTree(rawBytes);
            if (!(tree instanceof ObjectNode root)) {
                return rebuildBody(response, rawBytes, effectiveType);
            }
            boolean hasValidModel = root.hasNonNull("model");
            JsonNode existingUsage = root.get("usage");
            boolean hasValidUsage = existingUsage instanceof ObjectNode usageObj
                    && usageObj.hasNonNull("prompt_tokens")
                    && usageObj.hasNonNull("total_tokens");
            if (hasValidModel && hasValidUsage) {
                return rebuildBody(response, rawBytes, effectiveType);
            }

            if (!hasValidModel && fallbackModel != null && !fallbackModel.isBlank()) {
                root.put("model", fallbackModel);
            }
            ObjectNode usage = (existingUsage instanceof ObjectNode obj)
                    ? obj
                    : jsonMapper.createObjectNode();
            if (!usage.hasNonNull("prompt_tokens")) {
                usage.put("prompt_tokens", 0L);
            }
            if (!usage.hasNonNull("total_tokens")) {
                usage.put("total_tokens", usage.path("prompt_tokens").asLong(0L));
            }
            root.set("usage", usage);

            byte[] patchedBytes = jsonMapper.writeValueAsBytes(root);
            return rebuildBody(response, patchedBytes, effectiveType);
        } catch (RuntimeException ex) {
            log.atDebug()
                    .setCause(ex)
                    .log("Skipping OpenAI-compatible embedding response normalization");
            return rebuildBody(response, rawBytes, effectiveType);
        }
    }

    private static boolean isJsonMediaType(MediaType contentType) {
        String subtype = contentType.subtype().toLowerCase(Locale.ROOT);
        return "json".equals(subtype) || subtype.endsWith("+json");
    }

    private static Response rebuildBody(Response response, byte[] bytes, MediaType contentType) {
        return response.newBuilder()
                .removeHeader("Content-Length")
                .body(ResponseBody.create(bytes, contentType))
                .build();
    }

    private ChatModel createAnthropicChatModel(AnthropicProperties anthropic) {
        if (!anthropic.hasApiKey()) {
            throw new ModelRoutingService.ModelUnavailableException(
                    "API key is not configured for provider ANTHROPIC");
        }
        AnthropicClient client = AnthropicSetup.setupSyncClient(
                anthropic.baseUrl(),
                anthropic.apiKey().trim(),
                Duration.ofMillis(properties.readTimeoutMs()),
                1,
                null,
                Map.of(),
                observationRegistry,
                meterRegistry,
                null,
                List.of()
        );
        AnthropicClientAsync asyncClient = AnthropicSetup.setupAsyncClient(
                anthropic.baseUrl(),
                anthropic.apiKey().trim(),
                Duration.ofMillis(properties.readTimeoutMs()),
                1,
                null,
                Map.of(),
                observationRegistry,
                meterRegistry,
                null,
                List.of()
        );
        return AnthropicChatModel.builder()
                .anthropicClient(client)
                .anthropicClientAsync(asyncClient)
                .options(AnthropicChatOptions.builder()
                        .model(anthropic.chatModel())
                        .maxTokens(anthropic.defaultMaxTokens())
                        .build())
                .observationRegistry(observationRegistry)
                .meterRegistry(meterRegistry)
                .build();
    }

    private ChatModel createOllamaChatModel(VendorProperties ollama) {
        OllamaApi api = buildOllamaApi(ollama);
        return OllamaChatModel.builder()
                .ollamaApi(api)
                .options(OllamaChatOptions.builder().model(ollama.chatModel()).build())
                .observationRegistry(observationRegistry)
                .build();
    }

    private EmbeddingModel createOllamaEmbeddingModel(VendorProperties ollama, String modelName) {
        OllamaApi api = buildOllamaApi(ollama);
        return OllamaEmbeddingModel.builder()
                .ollamaApi(api)
                .options(OllamaEmbeddingOptions.builder().model(modelName).build())
                .observationRegistry(observationRegistry)
                .build();
    }

    private OllamaApi buildOllamaApi(VendorProperties ollama) {
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(properties.connectTimeoutMs()))
                .build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(Duration.ofMillis(properties.readTimeoutMs()));

        RestClient.Builder restClientBuilder = RestClient.builder().requestFactory(requestFactory);
        WebClient.Builder webClientBuilder = WebClient.builder();

        if (ollama.hasApiKey()) {
            String bearerToken = "Bearer " + ollama.apiKey().trim();
            restClientBuilder.defaultHeader(HttpHeaders.AUTHORIZATION, bearerToken);
            webClientBuilder.defaultHeader(HttpHeaders.AUTHORIZATION, bearerToken);
        }

        return OllamaApi.builder()
                .baseUrl(ollama.baseUrl())
                .restClientBuilder(restClientBuilder)
                .webClientBuilder(webClientBuilder)
                .build();
    }
}
