package com.bronx.ai.tools.client;

import com.bronx.ai.reliability.service.RetryPolicyGuard.TransientFailureException;
import com.bronx.ai.security.context.CallerTokenHolder;
import com.bronx.ai.tools.config.CrmClientProperties;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.SocketTimeoutException;
import java.net.http.HttpClient;
import java.net.http.HttpTimeoutException;
import java.time.Duration;

/**
 * Dedicated REST client for Bronx CRM APIs ({@code ../crm}).
 *
 * <p>Uses an isolated {@link RestClient} with strict connect/read timeouts, propagates the
 * authenticated caller's Bearer JWT and {@code Idempotency-Key}, unwraps Bronx CRM
 * {@code ApiResponse<T>} envelopes, and translates HTTP/network errors into typed exceptions
 * for {@code RetryPolicyGuard}.</p>
 */
@Component
public class BronxCrmClient {

    private static final String IDEMPOTENCY_HEADER = "Idempotency-Key";

    private final RestClient restClient;
    private final JsonMapper jsonMapper;

    public BronxCrmClient(CrmClientProperties properties, JsonMapper jsonMapper) {
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(properties.connectTimeoutMs()))
                .build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(Duration.ofMillis(properties.readTimeoutMs()));

        this.restClient = RestClient.builder()
                .baseUrl(properties.baseUrl())
                .requestFactory(requestFactory)
                .build();
        this.jsonMapper = jsonMapper;
    }

    public JsonNode get(String path) {
        return execute(() -> {
            RestClient.RequestHeadersSpec<?> spec = restClient.get()
                    .uri(path)
                    .accept(MediaType.APPLICATION_JSON);
            String token = CallerTokenHolder.getOrNull();
            if (token != null) {
                spec.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
            }
            if (com.bronx.ai.security.context.TenantContextHolder.isPresent()) {
                spec.header(
                        "X-Company-Id",
                        String.valueOf(com.bronx.ai.security.context.TenantContextHolder.get().companyId()));
            }
            return spec.retrieve().body(String.class);
        });
    }

    public JsonNode post(String path, Object body, String idempotencyKey) {
        return executeWithBody(org.springframework.http.HttpMethod.POST, path, body, idempotencyKey);
    }

    public JsonNode patch(String path, Object body, String idempotencyKey) {
        return executeWithBody(org.springframework.http.HttpMethod.PATCH, path, body, idempotencyKey);
    }

    private JsonNode executeWithBody(
            org.springframework.http.HttpMethod method,
            String path,
            Object body,
            String idempotencyKey
    ) {
        return execute(() -> {
            RestClient.RequestBodySpec spec = restClient.method(method)
                    .uri(path)
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON);
            String token = CallerTokenHolder.getOrNull();
            if (token != null) {
                spec.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
            }
            if (com.bronx.ai.security.context.TenantContextHolder.isPresent()) {
                spec.header(
                        "X-Company-Id",
                        String.valueOf(com.bronx.ai.security.context.TenantContextHolder.get().companyId()));
            }
            if (idempotencyKey != null && !idempotencyKey.isBlank()) {
                spec.header(IDEMPOTENCY_HEADER, idempotencyKey.strip());
            }
            if (body != null) {
                spec.body(body);
            }
            return spec.retrieve().body(String.class);
        });
    }

    private JsonNode execute(java.util.function.Supplier<String> httpCall) {
        try {
            String rawBody = httpCall.get();
            if (rawBody == null || rawBody.isBlank()) {
                return jsonMapper.createObjectNode();
            }
            JsonNode root = jsonMapper.readTree(rawBody);
            if (root.isObject() && root.has("success")) {
                if (!root.path("success").asBoolean(true)) {
                    String err = root.path("error").asString(root.path("message").asString("CRM rejected request"));
                    throw new CrmClientException("CRM_BUSINESS_ERROR", err);
                }
                if (root.has("data")) {
                    return root.get("data");
                }
            }
            return root;
        } catch (HttpClientErrorException ex) {
            HttpStatusCode status = ex.getStatusCode();
            if (status.value() == 401 || status.value() == 403) {
                throw new CrmUnauthorizedException("Bronx CRM rejected caller permissions (" + status.value() + ")");
            }
            if (status.value() == 429) {
                throw new TransientFailureException("Bronx CRM rate limit exceeded (429)", false, ex);
            }
            throw new CrmClientException(
                    "CRM_HTTP_" + status.value(),
                    "Bronx CRM client error (" + status.value() + ")",
                    ex
            );
        } catch (HttpServerErrorException ex) {
            throw new TransientFailureException(
                    "Bronx CRM server error (" + ex.getStatusCode().value() + ")", false, ex);
        } catch (ResourceAccessException ex) {
            boolean isTimeout = hasTimeoutCause(ex);
            throw new TransientFailureException(
                    isTimeout ? "Bronx CRM request timed out" : "Bronx CRM network error",
                    isTimeout,
                    ex
            );
        } catch (JacksonException ex) {
            throw new CrmClientException("CRM_MALFORMED_RESPONSE", "Bronx CRM returned malformed JSON", ex);
        }
    }

    private static boolean hasTimeoutCause(Throwable ex) {
        Throwable cursor = ex;
        while (cursor != null) {
            if (cursor instanceof SocketTimeoutException || cursor instanceof HttpTimeoutException) {
                return true;
            }
            String msg = cursor.getMessage();
            if (msg != null && msg.toLowerCase().contains("timed out")) {
                return true;
            }
            cursor = cursor.getCause();
        }
        return false;
    }

    public static final class CrmUnauthorizedException extends RuntimeException {
        public CrmUnauthorizedException(String message) {
            super(message);
        }
    }

    public static final class CrmClientException extends RuntimeException {
        private final String code;

        public CrmClientException(String code, String message) {
            super(message);
            this.code = code;
        }

        public CrmClientException(String code, String message, Throwable cause) {
            super(message, cause);
            this.code = code;
        }

        public String getCode() {
            return code;
        }
    }
}
