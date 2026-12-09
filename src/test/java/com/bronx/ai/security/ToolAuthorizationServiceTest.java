package com.bronx.ai.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.bronx.ai.audit.AuditLogService;
import com.bronx.ai.audit.AuditOutcome;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ToolAuthorizationServiceTest {

    private AuditLogService auditLogService;
    private ToolAuthorizationService authorizationService;

    @BeforeEach
    void setUp() {
        auditLogService = mock(AuditLogService.class);
        authorizationService = new ToolAuthorizationService(auditLogService);
    }

    @Test
    void allowsAuthorizedReadWithoutSpammingAuditLogsAndLogsWriteAuthorization() {
        TenantContext reader =
                new TenantContext(101L, 42L, "ops@acme.test", Set.of("ORDER:READ"), 1, "10.0.0.1");
        UUID runId = UUID.randomUUID();

        ToolAuthorizationService.AuthorizationDecision readDecision =
                authorizationService.authorizeTool(
                        reader, "searchOrders", "order", "READ_ONLY", Set.of("ORDER:READ"), runId);
        assertThat(readDecision.allowed()).isTrue();
        verify(auditLogService, never()).recordEvent(any(Long.class), any(), any(), any(), any(), any(), any(), any(), anyMap());

        TenantContext writer =
                new TenantContext(101L, 42L, "ops@acme.test", Set.of("ORDER:CREATE"), 1, "10.0.0.1");
        ToolAuthorizationService.AuthorizationDecision writeDecision =
                authorizationService.authorizeTool(
                        writer, "createDraftOrder", "order", "HIGH_RISK_WRITE", Set.of("ORDER:CREATE"), runId);
        assertThat(writeDecision.allowed()).isTrue();
        verify(auditLogService)
                .recordEvent(
                        eq(101L),
                        eq(42L),
                        eq(runId),
                        eq("TOOL_WRITE_AUTHORIZED"),
                        eq("crm_tool"),
                        eq("createDraftOrder"),
                        eq(AuditOutcome.ALLOWED),
                        eq("10.0.0.1"),
                        anyMap());
    }

    @Test
    void blocksMissingPermissionAndRecordsDeniedAuditLog() {
        TenantContext readOnlyUser =
                new TenantContext(101L, 42L, "sales@acme.test", Set.of("ORDER:READ"), 1, "127.0.0.1");
        UUID runId = UUID.randomUUID();

        ToolAuthorizationService.AuthorizationDecision decision =
                authorizationService.authorizeTool(
                        readOnlyUser,
                        "createDraftOrder",
                        "order",
                        "HIGH_RISK_WRITE",
                        Set.of("ORDER:CREATE"),
                        runId);

        assertThat(decision.allowed()).isFalse();
        assertThat(decision.reason()).contains("ORDER:CREATE");
        verify(auditLogService)
                .recordEvent(
                        eq(101L),
                        eq(42L),
                        eq(runId),
                        eq("TOOL_EXECUTION_DENIED"),
                        eq("crm_tool"),
                        eq("createDraftOrder"),
                        eq(AuditOutcome.DENIED),
                        eq("127.0.0.1"),
                        anyMap());
    }

    @Test
    void grantsCompanyAdminAndFailsClosedOnMissingContextOrEmptyPermissions() {
        TenantContext admin =
                new TenantContext(101L, 1L, "admin@acme.test", Set.of("ROLE_ADMIN"), 1, null);
        assertThat(
                        authorizationService
                                .authorizeTool(
                                        admin,
                                        "createDraftOrder",
                                        "order",
                                        "HIGH_RISK_WRITE",
                                        Set.of("ORDER:CREATE"),
                                        null)
                                .allowed())
                .isTrue();

        TenantContext regularUser =
                new TenantContext(101L, 2L, "user@acme.test", Set.of("ROLE_USER"), 1, null);
        assertThat(
                        authorizationService
                                .authorizeTool(
                                        regularUser,
                                        "customTool",
                                        "misc",
                                        "READ_ONLY",
                                        Set.of(),
                                        null)
                                .allowed())
                .isFalse();

        assertThat(
                        authorizationService
                                .authorizeTool(null, "searchOrders", "order", "READ_ONLY", Set.of("ORDER:READ"), null)
                                .allowed())
                .isFalse();
    }
}
