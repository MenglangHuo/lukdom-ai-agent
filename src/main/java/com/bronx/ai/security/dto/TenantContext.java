package com.bronx.ai.security.dto;

import java.util.Collections;
import java.util.Locale;
import java.util.Set;

/**
 * Immutable, authenticated caller context resolved from a verified RS256/RS512 JWT.
 *
 * <p>All tenant-scoped queries MUST derive {@code company_id} from this record
 * — never from user-supplied request parameters.</p>
 *
 * @param companyId   tenant identifier extracted from {@code companyId}/{@code company_id} JWT claim
 * @param userId      caller identifier extracted from JWT {@code sub} claim
 * @param email       caller email extracted from JWT {@code email} claim; may be null
 * @param permissions unmodifiable set of role/permission strings from JWT {@code authorities}/{@code permissions} claims
 */
public record TenantContext(
        long companyId,
        long userId,
        String email,
        Set<String> permissions,
        Integer tokenVersion,
        String clientIp
) {

    private static final Set<String> ADMIN_AUTHORITIES = Set.of(
            "ROLE_ADMIN",
            "ROLE_OWNER",
            "ROLE_COMPANY_ADMIN",
            "ROLE_SUPER_ADMIN",
            "ROLE_SYSTEM_ADMIN",
            "ADMIN",
            "OWNER",
            "COMPANY_ADMIN",
            "SUPER_ADMIN",
            "SYSTEM_ADMIN",
            "DOCUMENT:MANAGE"
    );

    private static final Set<String> COMPANY_ADMIN_ROLES = Set.of(
            "ROLE_ADMIN",
            "ROLE_OWNER",
            "ROLE_COMPANY_ADMIN",
            "ROLE_SUPER_ADMIN",
            "ROLE_SYSTEM_ADMIN",
            "ADMIN",
            "OWNER",
            "COMPANY_ADMIN",
            "SUPER_ADMIN",
            "SYSTEM_ADMIN"
    );

    public TenantContext {
        permissions = permissions == null
                ? Collections.emptySet()
                : Collections.unmodifiableSet(permissions);
    }

    public TenantContext(long companyId, long userId, String email, Set<String> permissions) {
        this(companyId, userId, email, permissions, null, null);
    }

    public boolean hasPermission(String permission) {
        return permissions.contains(permission);
    }

    public boolean isSystemAdmin() {
        return permissions.contains("ROLE_SYSTEM_ADMIN") || permissions.contains("SYSTEM_ADMIN");
    }

    public boolean isCompanyAdmin() {
        for (String authority : permissions) {
            if (authority != null && COMPANY_ADMIN_ROLES.contains(authority.toUpperCase(Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }

    public boolean isCompanyAdminOrHasPermission(String permission) {
        if (permission != null && permissions.contains(permission)) {
            return true;
        }
        for (String authority : permissions) {
            if (authority != null && ADMIN_AUTHORITIES.contains(authority.toUpperCase(Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }

    public boolean hasAllPermissionsOrAdmin(Set<String> requiredPermissions) {
        if (requiredPermissions == null || requiredPermissions.isEmpty()) {
            return isCompanyAdminOrHasPermission(null);
        }
        for (String required : requiredPermissions) {
            if (!isCompanyAdminOrHasPermission(required)) {
                return false;
            }
        }
        return true;
    }
}
