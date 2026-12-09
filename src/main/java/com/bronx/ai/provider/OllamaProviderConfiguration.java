package com.bronx.ai.provider;

import org.springframework.ai.ollama.api.OllamaApi;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.web.client.ResponseErrorHandler;
import org.springframework.web.client.RestClient;
import org.springframework.web.reactive.function.client.WebClient;

/**
 * Configures {@link OllamaApi} so both Ollama Cloud (with Bearer API key) and
 * unauthenticated local Ollama instances work cleanly without leaking provider
 * credentials onto shared HTTP client builders used for Bronx CRM calls.
 */
@Configuration
public class OllamaProviderConfiguration {

    @Bean
    public OllamaApi ollamaApi(
            BronxAiProviderProperties providerProperties,
            ObjectProvider<ResponseErrorHandler> responseErrorHandlerProvider
    ) {
        BronxAiProviderProperties.OllamaProperties ollama = providerProperties.ollama();

        RestClient.Builder restClientBuilder = RestClient.builder();
        WebClient.Builder webClientBuilder = WebClient.builder();

        if (ollama.hasApiKey()) {
            String bearerToken = "Bearer " + ollama.apiKey().trim();
            restClientBuilder.defaultHeader(HttpHeaders.AUTHORIZATION, bearerToken);
            webClientBuilder.defaultHeader(HttpHeaders.AUTHORIZATION, bearerToken);
        }

        OllamaApi.Builder apiBuilder = OllamaApi.builder()
                .baseUrl(ollama.baseUrl())
                .restClientBuilder(restClientBuilder)
                .webClientBuilder(webClientBuilder);

        responseErrorHandlerProvider.ifAvailable(apiBuilder::responseErrorHandler);

        return apiBuilder.build();
    }
}
