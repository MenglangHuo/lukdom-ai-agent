package com.bronx.ai.reliability.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.bronx.ai.audit.service.AuditLogService;
import com.bronx.ai.audit.enums.AuditOutcome;
import com.bronx.ai.security.dto.TenantContext;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import com.bronx.ai.reliability.dto.ScopePolicyContext;
import com.bronx.ai.reliability.context.ScopeContextHolder;

/**
 * Unit tests verifying runtime {@link ScopePolicyGuard} enforcement and audit logging.
 */
class ScopePolicyGuardTest {

    @AfterEach
    void clearHolders() {
        ScopeContextHolder.clear();
    }

    @Test
    void allowsToolInActiveScopeWithoutAuditingDenial() {
        AuditLogService auditLogService = mock(AuditLogService.class);
        ScopePolicyGuard guard = new ScopePolicyGuard(auditLogService);

        UUID runId = UUID.randomUUID();
        TenantContext tenant =
                new TenantContext(101L, 1001L, "tok-1", Set.of("ROLE_ADMIN"), 1, "127.0.0.1");
        ScopeContextHolder.set(
                new ScopePolicyContext(
                        runId, 101L, "ANALYTICS_REPORTING", Set.of("getCustomerById", "listOverdueInvoices")));

        ScopePolicyGuard.ScopeDecision decision =
                guard.checkScope(tenant, "listOverdueInvoices", "READ_ONLY");

        assertThat(decision.allowed()).isTrue();
        assertThat(decision.reason()).isNull();
        verifyNoInteractions(auditLogService);
    }

    @Test
    void blocksOutOfScopeToolAndRecordsScopeDriftAuditEvent() {
        AuditLogService auditLogService = mock(AuditLogService.class);
        ScopePolicyGuard guard = new ScopePolicyGuard(auditLogService);

        UUID runId = UUID.randomUUID();
        TenantContext tenant =
                new TenantContext(101L, 1001L, "tok-1", Set.of("ROLE_ADMIN"), 1, "127.0.0.1");
        ScopeContextHolder.set(
                new ScopePolicyContext(runId, 101L, "ANALYTICS_REPORTING", Set.of("listOverdueInvoices")));

        ScopePolicyGuard.ScopeDecision decision =
                guard.checkScope(tenant, "createDraftOrder", "HIGH_RISK_WRITE");

        assertThat(decision.allowed()).isFalse();
        assertThat(decision.reason()).contains("Scope drift blocked").contains("createDraftOrder");

        verify(auditLogService)
                .recordEvent(
                        eq(101L),
                        eq(1001L),
                        eq(runId),
                        eq("SCOPE_DRIFT_BLOCKED"),
                        eq("crm_tool"),
                        eq("createDraftOrder"),
                        eq(AuditOutcome.DENIED),
                        eq("127.0.0.1"),
                        anyMap());
    }
}
