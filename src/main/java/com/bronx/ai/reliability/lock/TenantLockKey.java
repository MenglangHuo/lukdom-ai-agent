package com.bronx.ai.reliability.lock;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.UUID;

/**
 * Builds strict multi-tenant Redis lock keys prefixed with {@code ai:{companyId}:lock:...}.
 */
public final class TenantLockKey {

    private TenantLockKey() {}

    public static String runLock(long companyId, UUID runId) {
        validateCompanyId(companyId);
        if (runId == null) {
            throw new IllegalArgumentException("runId must not be null");
        }
        return "ai:" + companyId + ":lock:run:" + runId;
    }

    public static String idempotencyLock(long companyId, String idempotencyKey) {
        validateCompanyId(companyId);
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new IllegalArgumentException("idempotencyKey must not be blank");
        }
        return "ai:" + companyId + ":lock:idempotency:" + sha256Hex(idempotencyKey.strip());
    }

    public static String resourceLock(long companyId, String resourceType, String resourceId) {
        validateCompanyId(companyId);
        if (resourceType == null || resourceType.isBlank()) {
            throw new IllegalArgumentException("resourceType must not be blank");
        }
        if (resourceId == null || resourceId.isBlank()) {
            throw new IllegalArgumentException("resourceId must not be blank");
        }
        return "ai:"
                + companyId
                + ":lock:resource:"
                + sanitizeSegment(resourceType)
                + ":"
                + sanitizeSegment(resourceId);
    }

    private static void validateCompanyId(long companyId) {
        if (companyId <= 0) {
            throw new IllegalArgumentException("companyId must be positive");
        }
    }

    private static String sanitizeSegment(String value) {
        String cleaned =
                value.strip().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9:_-]", "_");
        return cleaned.length() <= 80 ? cleaned : sha256Hex(cleaned);
    }

    public static String sha256Hex(String input) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of()
                    .formatHex(digest.digest(input.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }
}
