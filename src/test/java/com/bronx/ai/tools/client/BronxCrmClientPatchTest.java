package com.bronx.ai.tools.client;

import static org.assertj.core.api.Assertions.assertThat;

import com.bronx.ai.security.context.CallerTokenHolder;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import com.bronx.ai.tools.config.CrmClientProperties;

class BronxCrmClientPatchTest {

    private HttpServer server;
    private final AtomicReference<String> observedMethod = new AtomicReference<>();
    private final AtomicReference<String> observedPath = new AtomicReference<>();
    private final AtomicReference<String> observedAuth = new AtomicReference<>();
    private final AtomicReference<String> observedIdem = new AtomicReference<>();
    private final AtomicReference<String> observedBody = new AtomicReference<>();

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(
                "/v1/orders/",
                exchange -> {
                    observedMethod.set(exchange.getRequestMethod());
                    observedPath.set(exchange.getRequestURI().getPath());
                    observedAuth.set(exchange.getRequestHeaders().getFirst("Authorization"));
                    observedIdem.set(exchange.getRequestHeaders().getFirst("Idempotency-Key"));
                    observedBody.set(
                            new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                    byte[] response =
                            "{\"success\":true,\"data\":{\"id\":5001,\"status\":\"POSTED\"}}"
                                    .getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().add("Content-Type", "application/json");
                    exchange.sendResponseHeaders(200, response.length);
                    try (OutputStream out = exchange.getResponseBody()) {
                        out.write(response);
                    }
                });
        server.start();
    }

    @AfterEach
    void tearDown() {
        CallerTokenHolder.clear();
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void patchSendsHttpPatchWithBearerTokenIdempotencyKeyAndJsonBody() {
        CallerTokenHolder.set("caller-jwt-123");
        int port = server.getAddress().getPort();
        BronxCrmClient client =
                new BronxCrmClient(
                        new CrmClientProperties("http://127.0.0.1:" + port, 1000, 2000),
                        JsonMapper.builder().build());

        JsonNode result =
                client.patch(
                        "/v1/orders/5001/status",
                        Map.of("status", "POSTED"),
                        "idem-patch-5001");

        assertThat(observedMethod.get()).isEqualTo("PATCH");
        assertThat(observedPath.get()).isEqualTo("/v1/orders/5001/status");
        assertThat(observedAuth.get()).isEqualTo("Bearer caller-jwt-123");
        assertThat(observedIdem.get()).isEqualTo("idem-patch-5001");
        assertThat(observedBody.get()).contains("\"status\":\"POSTED\"");
        assertThat(result.get("status").asString()).isEqualTo("POSTED");
    }
}
