package com.bronx.ai.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.when;

import com.bronx.ai.agent.api.dto.AgentRunResponse;
import com.bronx.ai.agent.api.dto.SubmitAgentRunRequest;
import com.bronx.ai.agent.domain.AgentRunState;
import com.bronx.ai.agent.domain.AgentVerificationStatus;
import com.bronx.ai.tools.audit.AiToolExecution;
import com.bronx.ai.tools.audit.AiToolExecutionRepository;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.redis.testcontainers.RedisContainer;
import com.sun.net.httpserver.HttpServer;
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
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.client.RestClient;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * End-to-end Testcontainers integration tests for Project 05 (Verification Failure):
 * read-after-write CRM GET verification for write tools, fail-loud on mismatched CRM state
 * or 404 ghost writes, and zero unverified success persistence.
 */
@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class VerificationIntegrationTest {

    private static final int DIMENSIONS = 768;
    private static final KeyPair RSA_KEY_PAIR = generateKeyPair();
    private static HttpServer mockCrmServer;
    private static final AtomicReference<String> NEXT_POST_BODY = new AtomicReference<>();
    private static final AtomicInteger NEXT_GET_STATUS = new AtomicInteger(200);
    private static final AtomicReference<String> NEXT_GET_BODY = new AtomicReference<>();

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES =
            new PostgreSQLContainer(
                    DockerImageName.parse("pgvector/pgvector:pg17")
                            .asCompatibleSubstituteFor("postgres"));

    @Container
    @ServiceConnection
    static final RedisContainer REDIS =
            new RedisContainer(DockerImageName.parse("redis:7.2-alpine"));

    @BeforeAll
    static void startMockCrmServer() throws IOException {
        mockCrmServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        mockCrmServer.createContext(
                "/api/",
                exchange -> {
                    int status;
                    String body;
                    if ("POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                        status = 200;
                        body = NEXT_POST_BODY.get();
                    } else {
                        status = NEXT_GET_STATUS.get();
                        body = NEXT_GET_BODY.get();
                    }
                    byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(status, bytes.length);
                    try (OutputStream os = exchange.getResponseBody()) {
                        os.write(bytes);
                    }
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
    static void registerDynamicProps(DynamicPropertyRegistry registry) {
        String pubBase64 = Base64.getEncoder().encodeToString(RSA_KEY_PAIR.getPublic().getEncoded());
        registry.add("bronx.ai.security.jwt.rsa-public-key-base64", () -> pubBase64);
        registry.add("bronx.ai.security.jwt.issuer", () -> "bronx-crm");
        registry.add(
                "bronx.ai.crm.base-url",
                () -> "http://127.0.0.1:" + mockCrmServer.getAddress().getPort() + "/api");
    }

    @LocalServerPort private int port;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private AiToolExecutionRepository toolExecutionRepository;
    @MockitoBean private EmbeddingModel embeddingModel;
    @MockitoBean private ChatModel chatModel;

    @BeforeEach
    void resetState() {
        jdbcTemplate.execute("DELETE FROM ai_messages");
        jdbcTemplate.execute("DELETE FROM ai_conversations");
        jdbcTemplate.execute("DELETE FROM ai_tool_executions");
        jdbcTemplate.execute("DELETE FROM ai_agent_steps");
        jdbcTemplate.execute("DELETE FROM ai_agent_runs");

        NEXT_POST_BODY.set("{\"success\":true,\"data\":{\"orderId\":5001,\"status\":\"DRAFT\"}}");
        NEXT_GET_STATUS.set(200);
        NEXT_GET_BODY.set(
                "{\"success\":true,\"data\":{\"id\":5001,\"companyId\":101,\"customerId\":42,"
                        + "\"status\":\"DRAFT\",\"items\":[{\"variantId\":7,\"quantity\":2}]}}");

        reset(chatModel, embeddingModel);
        when(chatModel.getOptions())
                .thenReturn(org.springframework.ai.model.tool.ToolCallingChatOptions.builder().build());
        when(embeddingModel.embed(anyString())).thenReturn(unitVector(0));
        when(embeddingModel.embed(anyList()))
                .thenAnswer(
                        inv -> {
                            List<String> inputs = inv.getArgument(0);
                            return inputs.stream().map(ignored -> unitVector(0)).toList();
                        });
    }

    @Test
    void completesAndMarksVerifiedWhenCrmReadAfterWriteMatches() throws Exception {
        String jwt101 = issueAccessToken(101L, 1001L, List.of("ROLE_ADMIN"));
        mockCreateOrderConversation("verify-pass-1", "Draft order #5001 created for customer 42.");

        ResponseEntity<AgentRunResponse> response =
                submitRun(
                        jwt101,
                        new SubmitAgentRunRequest(
                                "Create draft order", null, "idem-verify-pass", false, null, true));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        AgentRunResponse body = response.getBody();
        assertThat(body).isNotNull();
        assertThat(body.state()).isEqualTo(AgentRunState.COMPLETED);
        assertThat(body.verificationStatus()).isEqualTo(AgentVerificationStatus.VERIFIED);
        assertThat(body.answer()).contains("5001");

        List<AiToolExecution> executions =
                toolExecutionRepository.findByCompanyIdAndRunIdOrderByCreatedAtAsc(101L, body.id());
        assertThat(executions).hasSize(1);
        assertThat(executions.getFirst().getVerificationStatus())
                .isEqualTo(AiToolExecution.VerificationStatus.VERIFIED);

        Integer messageCount =
                jdbcTemplate.queryForObject("SELECT COUNT(*) FROM ai_messages", Integer.class);
        assertThat(messageCount).isEqualTo(2);
    }

    @Test
    void failsRunAndBlocksSuccessWhenCrmOrderHasCustomerMismatch() throws Exception {
        String jwt101 = issueAccessToken(101L, 1001L, List.of("ROLE_ADMIN"));
        NEXT_GET_BODY.set(
                "{\"success\":true,\"data\":{\"id\":5001,\"companyId\":101,\"customerId\":999,"
                        + "\"status\":\"DRAFT\",\"items\":[{\"variantId\":7,\"quantity\":2}]}}");
        mockCreateOrderConversation("verify-mismatch-1", "Claimed draft order #5001 created.");

        ResponseEntity<AgentRunResponse> response =
                submitRun(
                        jwt101,
                        new SubmitAgentRunRequest(
                                "Create draft order",
                                null,
                                "idem-verify-mismatch",
                                false,
                                null,
                                true));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        AgentRunResponse body = response.getBody();
        assertThat(body).isNotNull();
        assertThat(body.state()).isEqualTo(AgentRunState.FAILED);
        assertThat(body.verificationStatus()).isEqualTo(AgentVerificationStatus.FAILED);
        assertThat(body.errorMessage()).contains("Customer mismatch");

        List<AiToolExecution> executions =
                toolExecutionRepository.findByCompanyIdAndRunIdOrderByCreatedAtAsc(101L, body.id());
        assertThat(executions).hasSize(1);
        assertThat(executions.getFirst().getVerificationStatus())
                .isEqualTo(AiToolExecution.VerificationStatus.FAILED);

        Integer messageCount =
                jdbcTemplate.queryForObject("SELECT COUNT(*) FROM ai_messages", Integer.class);
        assertThat(messageCount).isZero();
    }

    @Test
    void failsRunWhenCrmReadAfterWriteReturns404GhostWrite() throws Exception {
        String jwt101 = issueAccessToken(101L, 1001L, List.of("ROLE_ADMIN"));
        NEXT_GET_STATUS.set(404);
        NEXT_GET_BODY.set("{\"success\":false,\"message\":\"Order 5001 not found\"}");
        mockCreateOrderConversation("verify-ghost-1", "Claimed draft order #5001 created.");

        ResponseEntity<AgentRunResponse> response =
                submitRun(
                        jwt101,
                        new SubmitAgentRunRequest(
                                "Create draft order",
                                null,
                                "idem-verify-ghost",
                                false,
                                null,
                                true));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        AgentRunResponse body = response.getBody();
        assertThat(body).isNotNull();
        assertThat(body.state()).isEqualTo(AgentRunState.FAILED);
        assertThat(body.verificationStatus()).isEqualTo(AgentVerificationStatus.FAILED);
        assertThat(body.errorMessage()).contains("CRM read-after-write GET failed");

        List<AiToolExecution> executions =
                toolExecutionRepository.findByCompanyIdAndRunIdOrderByCreatedAtAsc(101L, body.id());
        assertThat(executions).hasSize(1);
        assertThat(executions.getFirst().getVerificationStatus())
                .isEqualTo(AiToolExecution.VerificationStatus.FAILED);
    }

    private void mockCreateOrderConversation(String toolIdemKey, String finalAnswer) {
        AssistantMessage.ToolCall orderCall =
                new AssistantMessage.ToolCall(
                        "call-order-1",
                        "function",
                        "createDraftOrder",
                        "{\"input\":{\"customerId\":42,\"items\":[{\"variantId\":7,\"quantity\":2}]},\"idempotencyKey\":\""
                                + toolIdemKey
                                + "\"}");
        ChatResponse turn1 =
                new ChatResponse(
                        List.of(
                                new Generation(
                                        AssistantMessage.builder()
                                                .content("")
                                                .toolCalls(List.of(orderCall))
                                                .build())));
        ChatResponse turn2 =
                new ChatResponse(List.of(new Generation(new AssistantMessage(finalAnswer))));
        when(chatModel.call(any(Prompt.class))).thenReturn(turn1, turn2);
    }

    private ResponseEntity<AgentRunResponse> submitRun(
            String jwt, SubmitAgentRunRequest request) {
        return restClient()
                .post()
                .uri("/api/v1/agent/runs")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + jwt)
                .contentType(MediaType.APPLICATION_JSON)
                .body(request)
                .retrieve()
                .toEntity(AgentRunResponse.class);
    }

    private RestClient restClient() {
        return RestClient.builder().baseUrl("http://localhost:" + port).build();
    }

    private static float[] unitVector(int hotIndex) {
        float[] vec = new float[DIMENSIONS];
        vec[hotIndex] = 1.0f;
        return vec;
    }

    private static String issueAccessToken(long companyId, long userId, List<String> authorities)
            throws Exception {
        Instant now = Instant.now();
        JWTClaimsSet claims =
                new JWTClaimsSet.Builder()
                        .issuer("bronx-crm")
                        .subject(userId + ":EMPLOYEE")
                        .claim("companyId", companyId)
                        .claim("authorities", authorities)
                        .claim("tokenUse", "access")
                        .issueTime(Date.from(now))
                        .expirationTime(Date.from(now.plusSeconds(3600)))
                        .build();
        SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.RS512), claims);
        jwt.sign(new RSASSASigner((RSAPrivateKey) RSA_KEY_PAIR.getPrivate()));
        return jwt.serialize();
    }

    private static KeyPair generateKeyPair() {
        try {
            KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
            gen.initialize(2048);
            return gen.generateKeyPair();
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }
}
