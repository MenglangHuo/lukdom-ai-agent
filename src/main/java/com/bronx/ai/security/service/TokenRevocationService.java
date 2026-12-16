package com.bronx.ai.security.service;

import java.time.Duration;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import com.bronx.ai.security.config.JwtProperties;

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
        return isVersionRevoked(jwtTokenVersion, resolveCurrentTokenVersion(companyId, userId));
    }

    public boolean isTokenRevokedForSystemAdmin(long userId, Integer jwtTokenVersion) {
        return isVersionRevoked(jwtTokenVersion, resolveSystemAdminTokenVersion(userId));
    }

    private boolean isVersionRevoked(Integer jwtTokenVersion, Integer currentVersion) {
        if (jwtTokenVersion == null) {
            return jwtProperties.enforceTokenVersion();
        }
        if (currentVersion == null) {
            return jwtProperties.enforceTokenVersion();
        }
        return jwtTokenVersion < currentVersion;
    }

    public void cacheCurrentTokenVersion(long companyId, long userId, int tokenVersion) {
        cacheVersion(redisKey(companyId, userId), companyId, userId, tokenVersion);
    }

    private void cacheVersion(String key, long companyId, long userId, int tokenVersion) {
        if (redisTemplate == null) {
            return;
        }
        try {
            redisTemplate
                    .opsForValue()
                    .set(
                            key,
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
        Integer cached = readCachedVersion(redisKey(companyId, userId), companyId, userId);
        if (cached != null) {
            return cached;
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
            log.atDebug()
                    .addKeyValue("companyId", companyId)
                    .addKeyValue("userId", userId)
                    .addKeyValue("error", ex.getMessage())
                    .log("CRM users.token_version lookup unavailable");
            return null;
        }
    }

    private Integer resolveSystemAdminTokenVersion(long userId) {
        String key = systemAdminRedisKey(userId);
        Integer cached = readCachedVersion(key, 0L, userId);
        if (cached != null) {
            return cached;
        }
        if (jdbcClient == null) {
            return null;
        }
        try {
            Integer dbVersion =
                    jdbcClient
                            .sql("SELECT token_version FROM system_admins WHERE id = :userId")
                            .param("userId", userId)
                            .query(Integer.class)
                            .optional()
                            .orElse(null);
            if (dbVersion != null) {
                cacheVersion(key, 0L, userId, dbVersion);
            }
            return dbVersion;
        } catch (DataAccessException ex) {
            log.atDebug()
                    .addKeyValue("userId", userId)
                    .addKeyValue("error", ex.getMessage())
                    .log("CRM system_admins.token_version lookup unavailable");
            return null;
        }
    }

    private Integer readCachedVersion(String key, long companyId, long userId) {
        if (redisTemplate == null) {
            return null;
        }
        try {
            String cached = redisTemplate.opsForValue().get(key);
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
        return null;
    }

    public static String redisKey(long companyId, long userId) {
        return "ai:" + companyId + ":auth:token-version:" + userId;
    }

    public static String systemAdminRedisKey(long userId) {
        return "ai:platform:auth:token-version:" + userId;
    }
}
