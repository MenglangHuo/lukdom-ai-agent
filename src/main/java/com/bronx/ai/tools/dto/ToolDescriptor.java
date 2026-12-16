package com.bronx.ai.tools.dto;

import java.util.Set;
import com.bronx.ai.tools.enums.ToolRiskLevel;

/**
 * Immutable metadata describing a registered CRM tool's domain, risk level,
 * required CRM permissions, and idempotency contract.
 */
public record ToolDescriptor(
        String toolName,
        String domain,
        String description,
        ToolRiskLevel riskLevel,
        Set<String> requiredPermissions,
        boolean requiresIdempotencyKey
) {
    public ToolDescriptor {
        requiredPermissions = requiredPermissions == null ? Set.of() : Set.copyOf(requiredPermissions);
    }
}
