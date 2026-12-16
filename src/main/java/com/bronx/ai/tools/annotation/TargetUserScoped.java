package com.bronx.ai.tools.annotation;

/**
 * Implemented by tool request payloads that can optionally target a specific user within the
 * caller's tenant company. Non-admin callers may only target their own verified {@code userId}.
 */
public interface TargetUserScoped {

    /**
     * Target user ID for the CRM query, or {@code null} for company-wide scope (admin-only where
     * applicable).
     */
    Long targetUserId();
}
