package com.bronx.ai.reliability.service;

import com.bronx.ai.audit.service.AuditLogService;
import com.bronx.ai.audit.enums.AuditOutcome;
import com.bronx.ai.security.dto.TenantContext;
import java.util.Map;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import com.bronx.ai.reliability.dto.ScopePolicyContext;
import com.bronx.ai.reliability.context.ScopeContextHolder;

/**
 * Runtime defense against scope drift: verifies that any invoked tool belongs to the run's
 * planned {@link ScopePolicyContext#allowedTools()} allowlist, blocking and auditing violations.
 */
@Service
public class ScopePolicyGuard {

    private static final Logger log = LoggerFactory.getLogger(ScopePolicyGuard.class);

    private final AuditLogService auditLogService;

    public ScopePolicyGuard(AuditLogService auditLogService) {
        this.auditLogService = Objects.requireNonNull(auditLogService, "auditLogService");
    }

    public ScopeDecision checkScope(TenantContext tenant, String toolName, String riskLevel) {
        ScopePolicyContext scope = ScopeContextHolder.getOrNull();
        if (scope == null || tenant == null || scope.companyId() != tenant.companyId()) {
            return new ScopeDecision(true, null);
        }
        if (scope.isToolAllowed(toolName)) {
            return new ScopeDecision(true, null);
        }

        String reason =
                "Scope drift blocked: tool '"
                        + toolName
                        + "' ("
                        + riskLevel
                        + ") is outside the allowed scope for intent '"
                        + scope.intent()
                        + "'";
        log.atWarn()
                .addKeyValue("companyId", tenant.companyId())
                .addKeyValue("userId", tenant.userId())
                .addKeyValue("runId", scope.runId())
                .addKeyValue("intent", scope.intent())
                .addKeyValue("toolName", toolName)
                .log("Tool blocked by ScopePolicyGuard");
        auditLogService.recordEvent(
                tenant.companyId(),
                tenant.userId(),
                scope.runId(),
                "SCOPE_DRIFT_BLOCKED",
                "crm_tool",
                toolName,
                AuditOutcome.DENIED,
                tenant.clientIp(),
                Map.of(
                        "intent", scope.intent(),
                        "riskLevel", riskLevel != null ? riskLevel : "unknown"));
        return new ScopeDecision(false, reason);
    }

    public record ScopeDecision(boolean allowed, String reason) {}
}
