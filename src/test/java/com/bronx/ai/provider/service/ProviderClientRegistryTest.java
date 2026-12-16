package com.bronx.ai.provider.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.bronx.ai.provider.config.BronxAiProviderProperties;
import com.bronx.ai.provider.config.BronxAiProviderProperties.AnthropicProperties;
import com.bronx.ai.provider.config.BronxAiProviderProperties.VendorProperties;
import com.bronx.ai.provider.entity.AiModelConfig.ProviderType;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;

class ProviderClientRegistryTest {

    @Test
    void buildsGeminiChatModelWithSyncAndAsyncClientsWithoutOsEnvKey() throws IOException {
        AtomicReference<String> authHeader = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1beta/openai/chat/completions", exchange -> {
            authHeader.set(exchange.getRequestHeaders().getFirst("Authorization"));
            byte[] payload = """
                    {
                      "id": "chatcmpl-test",
                      "object": "chat.completion",
                      "created": 1730000000,
                      "model": "gemini-3.5-flash-lite",
                      "choices": [
                        {
                          "index": 0,
                          "message": {"role": "assistant", "content": "Hello from Gemini"},
                          "finish_reason": "stop"
                        }
                      ],
                      "usage": {"prompt_tokens": 5, "completion_tokens": 3, "total_tokens": 8}
                    }
                    """.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, payload.length);
            exchange.getResponseBody().write(payload);
            exchange.close();
        });
        server.start();
        try {
            int port = server.getAddress().getPort();
            var props = new BronxAiProviderProperties(
                    "gemini",
                    null,
                    "gemini",
                    768,
                    5000,
                    15000,
                    null,
                    new VendorProperties(
                            true,
                            "http://127.0.0.1:" + port + "/v1beta/openai",
                            "test-gemini-key",
                            "gemini-3.5-flash-lite",
                            "gemini-embedding-001"),
                    null,
                    null);
            var registry = new ProviderClientRegistry(props, null, null);
            ChatModel chatModel = registry.getChatModel(ProviderType.GEMINI);

            ChatResponse response = chatModel.call(new Prompt("hi"));

            assertThat(authHeader.get()).isEqualTo("Bearer test-gemini-key");
            assertThat(response.getResult().getOutput().getText()).isEqualTo("Hello from Gemini");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void buildsAnthropicChatModelWithSyncAndAsyncClientsWithoutOsEnvKey() {
        var props = new BronxAiProviderProperties(
                "anthropic",
                null,
                "gemini",
                768,
                5000,
                15000,
                null,
                null,
                new AnthropicProperties(
                        true,
                        "https://api.anthropic.com",
                        "test-anthropic-key",
                        "claude-sonnet-4-5-20250929",
                        4096),
                null);
        var registry = new ProviderClientRegistry(props, null, null);

        ChatModel chatModel = registry.getChatModel(ProviderType.ANTHROPIC);

        assertThat(chatModel).isNotNull();
        assertThat(chatModel.getOptions().getModel()).isEqualTo("claude-sonnet-4-5-20250929");
    }

    @Test
    void normalizesGeminiOpenAiCompatibleEmbeddingResponseMissingUsageAndIndex() throws IOException {
        AtomicReference<String> requestPath = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1beta/openai/embeddings", exchange -> {
            requestPath.set(exchange.getRequestURI().getPath());
            byte[] payload = """
                    {
                      "data": [
                        {"embedding": [0.1, 0.2, 0.3], "object": "embedding"},
                        {"embedding": [0.4, 0.5, 0.6], "object": "embedding"}
                      ],
                      "model": "gemini-embedding-001",
                      "object": "list"
                    }
                    """.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, payload.length);
            exchange.getResponseBody().write(payload);
            exchange.close();
        });
        server.start();
        try {
            int port = server.getAddress().getPort();
            var props = new BronxAiProviderProperties(
                    "gemini",
                    null,
                    "gemini",
                    768,
                    5000,
                    15000,
                    null,
                    new VendorProperties(
                            true,
                            "http://127.0.0.1:" + port + "/v1beta/openai",
                            "test-gemini-key",
                            "gemini-3.5-flash-lite",
                            "gemini-embedding-001"),
                    null,
                    null);
            var registry = new ProviderClientRegistry(props, null, null);
            EmbeddingModel model = registry.getEmbeddingModel(ProviderType.GEMINI, "gemini-embedding-001");

            EmbeddingResponse response = model.call(new EmbeddingRequest(List.of("hello", "world"), null));

            assertThat(requestPath.get()).isEqualTo("/v1beta/openai/embeddings");
            assertThat(response.getResults()).hasSize(2);
            assertThat(response.getResults().get(0).getOutput()).containsExactly(0.1f, 0.2f, 0.3f);
            assertThat(response.getResults().get(1).getOutput()).containsExactly(0.4f, 0.5f, 0.6f);
            assertThat(response.getMetadata().getUsage().getPromptTokens()).isZero();
            assertThat(response.getMetadata().getUsage().getTotalTokens()).isZero();
        } finally {
            server.stop(0);
        }
    }

    @Test
    void preservesExistingUsageWhenOpenAiCompatibleEndpointProvidesIt() throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/embeddings", exchange -> {
            byte[] payload = """
                    {
                      "data": [
                        {"embedding": [0.9, 0.8], "index": 0, "object": "embedding"}
                      ],
                      "model": "text-embedding-3-small",
                      "object": "list",
                      "usage": {
                        "prompt_tokens": 7,
                        "total_tokens": 7
                      }
                    }
                    """.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, payload.length);
            exchange.getResponseBody().write(payload);
            exchange.close();
        });
        server.start();
        try {
            int port = server.getAddress().getPort();
            var props = new BronxAiProviderProperties(
                    "openai",
                    null,
                    "openai",
                    768,
                    5000,
                    15000,
                    new VendorProperties(
                            true,
                            "http://127.0.0.1:" + port + "/v1",
                            "sk-test-openai",
                            "gpt-4.1-mini",
                            "text-embedding-3-small"),
                    null,
                    null,
                    null);
            var registry = new ProviderClientRegistry(props, null, null);
            EmbeddingModel model = registry.getEmbeddingModel(ProviderType.OPENAI, "text-embedding-3-small");

            EmbeddingResponse response = model.call(new EmbeddingRequest(List.of("hello"), null));

            assertThat(response.getResults()).hasSize(1);
            assertThat(response.getResults().get(0).getOutput()).containsExactly(0.9f, 0.8f);
            assertThat(response.getMetadata().getUsage().getPromptTokens()).isEqualTo(7);
            assertThat(response.getMetadata().getUsage().getTotalTokens()).isEqualTo(7);
        } finally {
            server.stop(0);
        }
    }
}
