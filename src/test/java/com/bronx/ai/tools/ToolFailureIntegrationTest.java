package com.bronx.ai.tools;

import com.bronx.ai.security.context.CallerTokenHolder;
import com.bronx.ai.security.dto.TenantContext;
import com.bronx.ai.security.context.TenantContextHolder;
import com.bronx.ai.tools.entity.AiToolExecution;
import com.bronx.ai.tools.repository.AiToolExecutionRepository;
import com.bronx.ai.tools.service.crm.CustomerTools;
import com.bronx.ai.tools.service.crm.InvoiceTools;
import com.bronx.ai.tools.service.crm.OrderTools;
import com.bronx.ai.tools.service.crm.PaymentTools;
import com.bronx.ai.tools.service.crm.ProductTools;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.redis.testcontainers.RedisContainer;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.client.RestClient;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.JsonNode;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.IntSupplier;

import static org.assertj.core.api.Assertions.assertThat;
import com.bronx.ai.tools.dto.ToolResult;
import com.bronx.ai.tools.enums.ToolRiskLevel;
import com.bronx.ai.tools.service.ToolRegistry;

/**
 * Failure-injection, resilience, audit logging, and tenant-isolation tests
 * for Project 02 (Tool Failure) using Testcontainers and an embedded HTTP server.
 */
@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class ToolFailureIntegrationTest {

    private static final KeyPair RSA_KEY_PAIR = generateKeyPair();
    private static HttpServer mockCrmServer;
    private static final AtomicReference<CrmStubResponse> NEXT_HANDLER = new AtomicReference<>();
    private static final AtomicInteger SERVER_HIT_COUNT = new AtomicInteger(0);
    private static final AtomicReference<String> LAST_AUTH_HEADER = new AtomicReference<>();
    private static final AtomicReference<String> LAST_IDEMPOTENCY_HEADER = new AtomicReference<>();

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(
            DockerImageName.parse("pgvector/pgvector:pg17").asCompatibleSubstituteFor("postgres")
    );

    @Container
    @ServiceConnection
    static final RedisContainer REDIS = new RedisContainer(
            DockerImageName.parse("redis:7.2-alpine")
    );

    @BeforeAll
    static void startMockCrmServer() throws IOException {
        mockCrmServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        mockCrmServer.createContext("/", exchange -> {
            SERVER_HIT_COUNT.incrementAndGet();
            LAST_AUTH_HEADER.set(exchange.getRequestHeaders().getFirst(HttpHeaders.AUTHORIZATION));
            LAST_IDEMPOTENCY_HEADER.set(exchange.getRequestHeaders().getFirst("Idempotency-Key"));

            CrmStubResponse stub = NEXT_HANDLER.get();
            if (stub.delayMs > 0) {
                try {
                    Thread.sleep(stub.delayMs);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            }
            int code = stub.statusCodeProvider != null
                    ? stub.statusCodeProvider.getAsInt()
                    : stub.statusCode;
            String body = code >= 500
                    ? "{\"success\":false,\"error\":\"Upstream unavailable\"}"
                    : stub.body;
            sendJson(exchange, code, body);
        });
        mockCrmServer.start();
    }

    @AfterAll
    static void stopMockCrmServer() {
        if (mockCrmServer != null) {
            mockCrmServer.stop(0);
        }
    }

    @DynamicPropertySource
    static void configureProps(DynamicPropertyRegistry registry) {
        String pubBase64 = Base64.getEncoder().encodeToString(RSA_KEY_PAIR.getPublic().getEncoded());
        registry.add("bronx.ai.security.jwt.rsa-public-key-base64", () -> pubBase64);
        registry.add("bronx.ai.security.jwt.issuer", () -> "bronx-crm");
        registry.add("bronx.ai.crm.base-url", () -> "http://127.0.0.1:" + mockCrmServer.getAddress().getPort() + "/api");
        registry.add("bronx.ai.crm.connect-timeout-ms", () -> "1000");
        registry.add("bronx.ai.crm.read-timeout-ms", () -> "1000");
        registry.add("bronx.ai.resilience.max-read-retries", () -> "1");
        registry.add("bronx.ai.resilience.initial-backoff-ms", () -> "20");
        registry.add("bronx.ai.resilience.max-backoff-ms", () -> "60");
        registry.add("bronx.ai.resilience.circuit-failure-threshold", () -> "2");
        registry.add("bronx.ai.resilience.circuit-open-duration-seconds", () -> "30");
    }

    @LocalServerPort
    private int port;

    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private ToolRegistry toolRegistry;
    @Autowired private CustomerTools customerTools;
    @Autowired private ProductTools productTools;
    @Autowired private OrderTools orderTools;
    @Autowired private InvoiceTools invoiceTools;
    @Autowired private PaymentTools paymentTools;
    @Autowired private AiToolExecutionRepository executionRepository;

    @BeforeEach
    void resetState() {
        jdbcTemplate.execute("DELETE FROM ai_tool_executions");
        jdbcTemplate.execute("DELETE FROM ai_agent_runs");
        SERVER_HIT_COUNT.set(0);
        LAST_AUTH_HEADER.set(null);
        LAST_IDEMPOTENCY_HEADER.set(null);
    }

    @AfterEach
    void clearHolders() {
        TenantContextHolder.clear();
        CallerTokenHolder.clear();
    }

    @Test
    void registersAllSixDomainToolSuitesAndExposesRegistryEndpoint() throws Exception {
        assertThat(toolRegistry.callbacks().length).isGreaterThanOrEqualTo(15);
        assertThat(toolRegistry.findDescriptor("createDraftOrder"))
                .isPresent()
                .get()
                .satisfies(d -> {
                    assertThat(d.riskLevel()).isEqualTo(ToolRiskLevel.HIGH_RISK_WRITE);
                    assertThat(d.requiresIdempotencyKey()).isTrue();
                });

        String jwt = issueAccessToken(101L, 1001L, List.of("ROLE_ADMIN"));
        RestClient client = RestClient.builder().baseUrl("http://localhost:" + port).build();
        String body = client.get()
                .uri("/api/v1/tools")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + jwt)
                .retrieve()
                .body(String.class);
        assertThat(body).contains("searchCustomers", "getAvailableStock", "createDraftOrder", "getInvoiceByNumber");
    }

    @Test
    void propagatesBearerTokenAndIdempotencyKeyAndAuditsExecution() {
        TenantContextHolder.set(new TenantContext(101L, 1001L, "ops@acme.test", Set.of("CUSTOMER:READ", "ORDER:CREATE")));
        CallerTokenHolder.set("caller-jwt-token");

        NEXT_HANDLER.set(new CrmStubResponse(200,
                "{\"success\":true,\"data\":{\"id\":10,\"name\":\"Acme Retail\"}}", 0, null));

        ToolResult<JsonNode> customerRes = customerTools.getCustomerById(10L);
        assertThat(customerRes).isInstanceOf(ToolResult.Success.class);
        ToolResult.Success<JsonNode> success = (ToolResult.Success<JsonNode>) customerRes;
        assertThat(success.data().path("name").asString()).isEqualTo("Acme Retail");
        assertThat(LAST_AUTH_HEADER.get()).isEqualTo("Bearer caller-jwt-token");

        // Write without idempotencyKey fails validation without calling CRM
        int hitsBefore = SERVER_HIT_COUNT.get();
        ToolResult<JsonNode> missingKeyRes = orderTools.createDraftOrder(
                new OrderTools.CreateOrderInput(10L, 1L, List.of(new OrderTools.OrderLineItemInput(5L, 2)), "urgent"),
                " "
        );
        assertThat(missingKeyRes).isInstanceOf(ToolResult.Error.class);
        assertThat(((ToolResult.Error<JsonNode>) missingKeyRes).code()).isEqualTo("MISSING_IDEMPOTENCY_KEY");
        assertThat(SERVER_HIT_COUNT.get()).isEqualTo(hitsBefore);

        // Write with explicit idempotencyKey succeeds and forwards Idempotency-Key header
        NEXT_HANDLER.set(new CrmStubResponse(201,
                "{\"success\":true,\"data\":{\"id\":99,\"status\":\"DRAFT\"}}", 0, null));
        ToolResult<JsonNode> createdOrder = orderTools.createDraftOrder(
                new OrderTools.CreateOrderInput(10L, 1L, List.of(new OrderTools.OrderLineItemInput(5L, 2)), "urgent"),
                "order-idem-001"
        );
        assertThat(createdOrder).isInstanceOf(ToolResult.Success.class);
        assertThat(LAST_IDEMPOTENCY_HEADER.get()).isEqualTo("order-idem-001");

        AiToolExecution saved = executionRepository.findByIdAndCompanyId(
                UUID.fromString(((ToolResult.Success<JsonNode>) createdOrder).executionId()), 101L).orElseThrow();
        assertThat(saved.getStatus()).isEqualTo(AiToolExecution.ExecutionStatus.SUCCESS);
        assertThat(saved.getVerificationStatus()).isEqualTo(AiToolExecution.VerificationStatus.PENDING);
        assertThat(saved.getRiskLevel()).isEqualTo(ToolRiskLevel.HIGH_RISK_WRITE);
    }

    @Test
    void retriesTransient503OnReadAndRecoversCleanly() {
        TenantContextHolder.set(new TenantContext(101L, 1001L, null, Set.of("PRODUCT:READ")));

        AtomicInteger attemptCounter = new AtomicInteger(0);
        NEXT_HANDLER.set(new CrmStubResponse(200,
                "{\"success\":true,\"data\":{\"id\":5,\"sku\":\"SKU-5\"}}", 0,
                () -> attemptCounter.getAndIncrement() == 0 ? 503 : 200));

        ToolResult<JsonNode> res = productTools.getProductById(5L);
        assertThat(res).isInstanceOf(ToolResult.Success.class);
        assertThat(SERVER_HIT_COUNT.get()).isEqualTo(2);

        AiToolExecution exec = executionRepository.findByIdAndCompanyId(
                UUID.fromString(((ToolResult.Success<JsonNode>) res).executionId()), 101L).orElseThrow();
        assertThat(exec.getRetryCount()).isEqualTo(1);
        assertThat(exec.getStatus()).isEqualTo(AiToolExecution.ExecutionStatus.SUCCESS);
    }

    @Test
    void handlesReadTimeoutAndTripsCircuitBreakerOnSustained503() {
        TenantContextHolder.set(new TenantContext(101L, 1001L, null, Set.of("INVOICE:READ", "PAYMENT:READ")));

        // 1. Timeout injection on payment domain (> 1000ms read timeout)
        NEXT_HANDLER.set(new CrmStubResponse(200, "{\"success\":true,\"data\":{}}", 1250, null));
        ToolResult<JsonNode> timeoutRes = paymentTools.getPaymentById(77L);
        assertThat(timeoutRes).isInstanceOf(ToolResult.RetryableError.class);
        ToolResult.RetryableError<JsonNode> retryErr = (ToolResult.RetryableError<JsonNode>) timeoutRes;
        assertThat(retryErr.code()).isEqualTo("CRM_TIMEOUT");

        AiToolExecution timeoutAudit = executionRepository.findByIdAndCompanyId(
                UUID.fromString(retryErr.executionId()), 101L).orElseThrow();
        assertThat(timeoutAudit.getStatus()).isEqualTo(AiToolExecution.ExecutionStatus.TIMEOUT);

        // 2. Sustained 503 on invoice domain opens circuit after 2 failures (1st call + 1 retry = 2 failures)
        SERVER_HIT_COUNT.set(0);
        NEXT_HANDLER.set(new CrmStubResponse(503, "", 0, null));
        ToolResult<JsonNode> outageCall = invoiceTools.getInvoiceById(12L);
        assertThat(outageCall).isInstanceOf(ToolResult.RetryableError.class);
        assertThat(SERVER_HIT_COUNT.get()).isEqualTo(2);

        // Next call on invoice fails fast WITHOUT hitting the socket
        ToolResult<JsonNode> circuitOpenCall = invoiceTools.getInvoiceById(13L);
        assertThat(circuitOpenCall).isInstanceOf(ToolResult.RetryableError.class);
        assertThat(((ToolResult.RetryableError<JsonNode>) circuitOpenCall).circuitOpen()).isTrue();
        assertThat(SERVER_HIT_COUNT.get()).isEqualTo(2);
    }

    @Test
    void handles403MalformedJsonInvalidArgsAndEnforcesExecutionHistoryTenantIsolation() throws Exception {
        TenantContextHolder.set(new TenantContext(101L, 1001L, null, Set.of("CUSTOMER:READ")));

        // 1. Validation error before HTTP call (negative ID & path-traversal string)
        ToolResult<JsonNode> invalidArgs = customerTools.getCustomerById(-5L);
        assertThat(invalidArgs).isInstanceOf(ToolResult.Error.class);
        assertThat(((ToolResult.Error<JsonNode>) invalidArgs).code()).isEqualTo("VALIDATION_ERROR");
        ToolResult<JsonNode> pathTraversal = orderTools.getOrderByNumber("../../admin/secret");
        assertThat(pathTraversal).isInstanceOf(ToolResult.Error.class);
        assertThat(((ToolResult.Error<JsonNode>) pathTraversal).code()).isEqualTo("VALIDATION_ERROR");
        assertThat(SERVER_HIT_COUNT.get()).isZero();

        // 2. CRM 403 -> Unauthorized & DENIED logged
        NEXT_HANDLER.set(new CrmStubResponse(403, "{\"success\":false,\"error\":\"Forbidden\"}", 0, null));
        ToolResult<JsonNode> denied = customerTools.getCustomerById(44L);
        assertThat(denied).isInstanceOf(ToolResult.Unauthorized.class);
        AiToolExecution deniedExec = executionRepository.findByIdAndCompanyId(
                UUID.fromString(((ToolResult.Unauthorized<JsonNode>) denied).executionId()), 101L).orElseThrow();
        assertThat(deniedExec.getStatus()).isEqualTo(AiToolExecution.ExecutionStatus.DENIED);

        // 3. Malformed JSON -> Error("CRM_MALFORMED_RESPONSE") & FAILED logged
        NEXT_HANDLER.set(new CrmStubResponse(200, "{broken-json", 0, null));
        ToolResult<JsonNode> malformed = customerTools.getCustomerById(45L);
        assertThat(malformed).isInstanceOf(ToolResult.Error.class);
        assertThat(((ToolResult.Error<JsonNode>) malformed).code()).isEqualTo("CRM_MALFORMED_RESPONSE");

        // 4. Tenant isolation on /api/v1/tools/executions: Company 202 sees 0 records from Company 101
        RestClient client = RestClient.builder().baseUrl("http://localhost:" + port).build();
        String company202Jwt = issueAccessToken(202L, 2002L, List.of("ROLE_ADMIN"));
        String company202Execs = client.get()
                .uri("/api/v1/tools/executions")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + company202Jwt)
                .retrieve()
                .body(String.class);
        assertThat(company202Execs).contains("\"totalElements\":0");
    }

    private record CrmStubResponse(
            int statusCode,
            String body,
            long delayMs,
            IntSupplier statusCodeProvider
    ) {}

    private static void sendJson(HttpExchange exchange, int statusCode, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(statusCode, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }

    private static String issueAccessToken(long companyId, long userId, List<String> authorities) throws Exception {
        SignedJWT jwt = new SignedJWT(
                new JWSHeader(JWSAlgorithm.RS512),
                new JWTClaimsSet.Builder()
                        .issuer("bronx-crm")
                        .subject(userId + ":USER")
                        .claim("companyId", companyId)
                        .claim("tokenUse", "access")
                        .claim("authorities", authorities)
                        .expirationTime(Date.from(Instant.now().plusSeconds(300)))
                        .build()
        );
        jwt.sign(new RSASSASigner((RSAPrivateKey) RSA_KEY_PAIR.getPrivate()));
        return jwt.serialize();
    }

    private static KeyPair generateKeyPair() {
        try {
            KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
            gen.initialize(2048);
            return gen.generateKeyPair();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
