package com.bronx.ai.agent.dto;

import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * Optional caller UI location metadata passed by {@code crm-dashboard} as untrusted advisory context.
 * Never used to derive tenant identity, user identity, or RBAC permissions.
 */
public record UiContext(
        @Size(max = 200, message = "uiContext.route must not exceed 200 characters") String route,
        @Pattern(
                regexp = "^[A-Za-z0-9_-]{1,64}$",
                message = "uiContext.entityType contains invalid characters")
        String entityType,
        @Pattern(
                regexp = "^[A-Za-z0-9._:-]{1,64}$",
                message = "uiContext.entityId contains invalid characters")
        String entityId) {}
