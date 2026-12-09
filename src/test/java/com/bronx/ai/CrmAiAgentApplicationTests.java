package com.bronx.ai;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.DocumentContext;
import com.jayway.jsonpath.JsonPath;
import com.redis.testcontainers.RedisContainer;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.web.client.RestClient;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class CrmAiAgentApplicationTests {

    private static final List<String> EXPECTED_AI_TABLES = List.of(
            "ai_model_configs",
            "ai_conversations",
            "ai_messages",
            "ai_agent_runs",
            "ai_agent_steps",
            "ai_tool_executions",
            "ai_documents",
            "ai_document_chunks",
            "ai_memories",
            "ai_approvals",
            "ai_audit_logs",
            "ai_usage_records",
            "ai_evaluations"
    );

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

    @LocalServerPort
    private int port;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private StringRedisTemplate redisTemplate;

    @Test
    void flywayMigratesAllBaselineTablesAndPgVectorWorks() {
        List<String> existingTables = jdbcTemplate.queryForList(
                """
                SELECT table_name
                FROM information_schema.tables
                WHERE table_schema = 'public'
                  AND table_name LIKE 'ai_%'
                """,
                String.class
        );

        assertThat(existingTables).containsAll(EXPECTED_AI_TABLES);

        String extensionVersion = jdbcTemplate.queryForObject(
                "SELECT extversion FROM pg_extension WHERE extname = 'vector'",
                String.class
        );
        assertThat(extensionVersion).isNotBlank();

        Integer vectorDims = jdbcTemplate.queryForObject(
                "SELECT vector_dims('[1,2,3]'::vector)",
                Integer.class
        );
        assertThat(vectorDims).isEqualTo(3);

        Integer unmanagedVectorStore = jdbcTemplate.queryForObject(
                """
                SELECT COUNT(*)
                FROM information_schema.tables
                WHERE table_schema = 'public'
                  AND table_name = 'vector_store'
                """,
                Integer.class
        );
        assertThat(unmanagedVectorStore).isZero();
    }

    @Test
    void redisConnectionReadWriteWorks() {
        String key = "ai:test:foundation:ping";
        redisTemplate.opsForValue().set(key, "pong");
        assertThat(redisTemplate.opsForValue().get(key)).isEqualTo("pong");
        redisTemplate.delete(key);
    }

    @Test
    void healthEndpointReportsUpWithDbRedisAndPgVector() {
        RestClient client = RestClient.builder()
                .baseUrl("http://localhost:" + port)
                .build();

        ResponseEntity<String> response = client.get()
                .uri("/actuator/health")
                .retrieve()
                .toEntity(String.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        DocumentContext json = JsonPath.parse(response.getBody());
        assertThat(json.read("$.status", String.class)).isEqualTo("UP");
        assertThat(json.read("$.components.db.status", String.class)).isEqualTo("UP");
        assertThat(json.read("$.components.redis.status", String.class)).isEqualTo("UP");
        assertThat(json.read("$.components.pgvector.status", String.class)).isEqualTo("UP");
        assertThat(json.read("$.components.pgvector.details.extension", String.class)).isEqualTo("vector");
    }

    @Test
    void protectedEndpointsFailClosedWhenUnauthenticated() {
        RestClient client = RestClient.builder()
                .baseUrl("http://localhost:" + port)
                .build();

        Integer statusCode = client.get()
                .uri("/api/v1/protected-probe")
                .exchange((request, response) -> response.getStatusCode().value());

        assertThat(statusCode).isIn(401, 403);
    }
}
