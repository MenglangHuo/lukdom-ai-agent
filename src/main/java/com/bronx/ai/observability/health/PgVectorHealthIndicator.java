package com.bronx.ai.observability.health;

import java.util.List;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Verifies that the PostgreSQL {@code vector} (pgvector) extension is installed
 * and queryable in the AI platform database.
 */
@Component("pgvector")
public class PgVectorHealthIndicator implements HealthIndicator {

    private static final String EXTENSION_VERSION_SQL =
            "SELECT extversion FROM pg_extension WHERE extname = 'vector'";

    private final JdbcTemplate jdbcTemplate;

    public PgVectorHealthIndicator(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public Health health() {
        try {
            List<String> versions = jdbcTemplate.query(
                    EXTENSION_VERSION_SQL,
                    (rs, rowNum) -> rs.getString("extversion")
            );
            if (versions.isEmpty()) {
                return Health.down()
                        .withDetail("extension", "vector")
                        .withDetail("reason", "pgvector extension is not installed")
                        .build();
            }
            return Health.up()
                    .withDetail("extension", "vector")
                    .withDetail("version", versions.getFirst())
                    .build();
        } catch (Exception ex) {
            return Health.down(ex)
                    .withDetail("extension", "vector")
                    .build();
        }
    }
}
