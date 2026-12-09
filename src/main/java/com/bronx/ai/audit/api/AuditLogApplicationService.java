package com.bronx.ai.audit.api;

import com.bronx.ai.audit.AuditLogService;
import com.bronx.ai.audit.AuditOutcome;
import com.bronx.ai.audit.api.dto.AuditLogDto;
import com.bronx.ai.security.TenantContext;
import com.bronx.ai.security.TenantContextHolder;
import java.util.Map;
import java.util.Objects;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;

/**
 * Application facade enforcing admin/AUDIT:READ authorization before returning tenant audit logs.
 */
@Service
public class AuditLogApplicationService {

    private static final String REQUIRED_PERMISSION = "AUDIT:READ";

    private final AuditLogService auditLogService;

    public AuditLogApplicationService(AuditLogService auditLogService) {
        this.auditLogService = Objects.requireNonNull(auditLogService, "auditLogService");
    }

    public Page<AuditLogDto> listAuditLogs(String eventType, Pageable pageable) {
        TenantContext tenant = TenantContextHolder.get();
        if (!tenant.isCompanyAdminOrHasPermission(REQUIRED_PERMISSION)) {
            auditLogService.recordEvent(
                    tenant.companyId(),
                    tenant.userId(),
                    null,
                    "AUDIT_LOG_ACCESS_DENIED",
                    "ai_audit_logs",
                    null,
                    AuditOutcome.DENIED,
                    tenant.clientIp(),
                    Map.of("requiredPermission", REQUIRED_PERMISSION));
            throw new AccessDeniedException(
                    "Admin role or AUDIT:READ permission required to view audit logs");
        }
        return auditLogService
                .listForCompany(tenant.companyId(), eventType, pageable)
                .map(AuditLogDto::fromEntity);
    }
}
