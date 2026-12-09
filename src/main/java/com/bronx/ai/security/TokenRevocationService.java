package com.bronx.ai.security;

import java.time.Duration;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * Verifies Bronx CRM {@code token_version} (security stamp) revocation using Redis tenant-scoped
 * cache keys ({@code ai:{companyId}:auth:token-version:{userId}}) with PostgreSQL fallback.
 */
@Service
public class TokenRevocationService {

    private static final Logger log = LoggerFactory.getLogger(TokenRevocationService.class);

    private final JwtProperties jwtProperties;
    private final StringRedisTemplate redisTemplate;
    private final JdbcClient jdbcClient;

    public TokenRevocationService(
            JwtProperties jwtProperties,
            ObjectProvider<StringRedisTemplate> redisTemplateProvider,
            ObjectProvider<JdbcClient> jdbcClientProvider) {
        this.jwtProperties = Objects.requireNonNull(jwtProperties, "jwtProperties");
        this.redisTemplate = redisTemplateProvider.getIfAvailable();
        this.jdbcClient = jdbcClientProvider.getIfAvailable();
    }

    public boolean isTokenRevoked(long companyId, long userId, Integer jwtTokenVersion) {
        if (jwtTokenVersion == null) {
            return jwtProperties.enforceTokenVersion();
        }
        Integer currentVersion = resolveCurrentTokenVersion(companyId, userId);
        if (currentVersion == null) {
            return jwtProperties.enforceTokenVersion();
        }
        return jwtTokenVersion < currentVersion;
    }

    public void cacheCurrentTokenVersion(long companyId, long userId, int tokenVersion) {
        if (redisTemplate == null) {
            return;
        }
        try {
            redisTemplate
                    .opsForValue()
                    .set(
                            redisKey(companyId, userId),
                            String.valueOf(tokenVersion),
                            Duration.ofSeconds(jwtProperties.tokenVersionCacheSeconds()));
        } catch (RuntimeException ex) {
            log.atWarn()
                    .addKeyValue("companyId", companyId)
                    .addKeyValue("userId", userId)
                    .addKeyValue("error", ex.getMessage())
                    .log("Unable to cache token_version in Redis");
        }
    }

    private Integer resolveCurrentTokenVersion(long companyId, long userId) {
        if (redisTemplate != null) {
            try {
                String cached = redisTemplate.opsForValue().get(redisKey(companyId, userId));
                if (cached != null && !cached.isBlank()) {
                    return Integer.parseInt(cached.strip());
                }
            } catch (RuntimeException ex) {
                log.atWarn()
                        .addKeyValue("companyId", companyId)
                        .addKeyValue("userId", userId)
                        .addKeyValue("error", ex.getMessage())
                        .log("Redis token_version lookup failed; falling back to PostgreSQL");
            }
        }

        if (jdbcClient == null) {
            return null;
        }
        try {
            Integer dbVersion =
                    jdbcClient
                            .sql("SELECT token_version FROM users WHERE id = :userId AND company_id = :companyId")
                            .param("userId", userId)
                            .param("companyId", companyId)
                            .query(Integer.class)
                            .optional()
                            .orElse(null);
            if (dbVersion != null) {
                cacheCurrentTokenVersion(companyId, userId, dbVersion);
            }
            return dbVersion;
        } catch (DataAccessException ex) {
            // In isolated AI-only test DBs where cloned CRM `users` table is not loaded, skip DB fallback
            // unless strict enforceTokenVersion is enabled.
            log.atDebug()
                    .addKeyValue("companyId", companyId)
                    .addKeyValue("userId", userId)
                    .addKeyValue("error", ex.getMessage())
                    .log("CRM users.token_version lookup unavailable");
            return null;
        }
    }

    static String redisKey(long companyId, long userId) {
        return "ai:" + companyId + ":auth:token-version:" + userId;
    }
}
