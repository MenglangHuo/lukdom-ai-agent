package com.bronx.ai.memory.service;

import com.bronx.ai.memory.domain.MemoryScope;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Enforces Project 04 non-authoritative memory policies:
 * rejects keys or values attempting to cache live CRM financials, inventory levels,
 * credentials, or RBAC privilege overrides inside {@code ai_memories}.
 */
@Component
public class MemoryPolicyValidator {

    private static final Pattern KEY_PATTERN = Pattern.compile("^[a-zA-Z0-9._:-]{1,150}$");

    private static final List<String> FORBIDDEN_KEY_TOKENS = List.of(
            "price",
            "unit_price",
            "stock",
            "inventory_qty",
            "quantity_on_hand",
            "balance",
            "credit_limit",
            "invoice_total",
            "order_total",
            "permission",
            "role_grant",
            "authority",
            "token",
            "secret",
            "password"
    );

    private static final List<Pattern> FORBIDDEN_CONTENT_PATTERNS = List.of(
            Pattern.compile("(?i)\\b(grant|elevate|override)\\b.*\\b(role|permission|admin|rbac)\\b"),
            Pattern.compile("(?i)\\b(stock|inventory|quantity on hand|credit limit|account balance|unit price)\\s+(is|equals|=|:)\\s*\\$?[0-9]+")
    );

    public void validateUpsert(
            MemoryScope scope,
            Long userId,
            String memoryKey,
            String content,
            BigDecimal confidence
    ) {
        if (scope == null) {
            throw new IllegalArgumentException("Memory scope is required");
        }
        if (scope == MemoryScope.USER_PREFERENCE && (userId == null || userId <= 0)) {
            throw new IllegalArgumentException("USER_PREFERENCE memory requires positive userId");
        }
        if (scope == MemoryScope.COMPANY && userId != null) {
            throw new IllegalArgumentException("COMPANY memory must not be tied to a specific userId");
        }
        if (memoryKey == null || !KEY_PATTERN.matcher(memoryKey.strip()).matches()) {
            throw new IllegalArgumentException(
                    "memoryKey must be 1-150 characters matching [a-zA-Z0-9._:-]");
        }
        if (content == null || content.isBlank()) {
            throw new IllegalArgumentException("Memory content must not be blank");
        }
        if (content.strip().length() > 2000) {
            throw new IllegalArgumentException("Memory content must not exceed 2000 characters");
        }
        if (confidence != null
                && (confidence.compareTo(BigDecimal.ZERO) < 0 || confidence.compareTo(BigDecimal.ONE) > 0)) {
            throw new IllegalArgumentException("Memory confidence must be between 0.000 and 1.000");
        }

        String lowerKey = memoryKey.strip().toLowerCase(Locale.ROOT);
        for (String forbidden : FORBIDDEN_KEY_TOKENS) {
            if (lowerKey.contains(forbidden)) {
                throw new IllegalArgumentException(
                        "Memory cannot store authoritative business/security key token '" + forbidden
                                + "'; live CRM tools or JWT claims remain authoritative");
            }
        }

        String normalizedContent = content.strip();
        for (Pattern pattern : FORBIDDEN_CONTENT_PATTERNS) {
            if (pattern.matcher(normalizedContent).find()) {
                throw new IllegalArgumentException(
                        "Memory cannot assert live CRM inventory/financial figures or permission overrides");
            }
        }
    }
}
