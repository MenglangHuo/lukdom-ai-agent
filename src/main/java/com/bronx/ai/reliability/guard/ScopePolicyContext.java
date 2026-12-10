package com.bronx.ai.reliability.guard;

import java.util.Set;
import java.util.UUID;

/**
 * Immutable run-scoped tool-allowlist context enforced at execution time against scope drift.
 */
public record ScopePolicyContext(
        UUID runId,
        long companyId,
        String intent,
        Set<String> allowedTools) {

    public ScopePolicyContext {
        allowedTools = allowedTools == null ? Set.of() : Set.copyOf(allowedTools);
    }

    public boolean isToolAllowed(String toolName) {
        return toolName != null && allowedTools.contains(toolName);
    }
}
