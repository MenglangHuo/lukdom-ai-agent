package com.bronx.ai.approval.service;

import com.bronx.ai.agent.entity.AiAgentRun;
import com.bronx.ai.agent.enums.AgentRunState;
import com.bronx.ai.agent.enums.AgentVerificationStatus;
import com.bronx.ai.agent.service.AgentOrchestrator;
import com.bronx.ai.agent.service.AgentStateMachine;
import com.bronx.ai.approval.entity.AiApproval;
import com.bronx.ai.approval.repository.AiApprovalRepository;
import com.bronx.ai.approval.enums.ApprovalStatus;
import com.bronx.ai.audit.service.AuditLogService;
import com.bronx.ai.audit.enums.AuditOutcome;
import com.bronx.ai.common.exception.InvalidStateTransitionException;
import com.bronx.ai.common.exception.ResourceNotFoundException;
import com.bronx.ai.security.dto.TenantContext;
import com.bronx.ai.tools.enums.ToolRiskLevel;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Unit tests enforcing separation of duties (prohibiting self-approval), RBAC,
 * tenant isolation, expiration checks, and requester cancellation on {@link ApprovalService}.
 */
class ApprovalServiceTest {

    private AiApprovalRepository approvalRepository;
    private AgentStateMachine agentStateMachine;
    private AgentOrchestrator agentOrchestrator;
    private AuditLogService auditLogService;
    private ApprovalService approvalService;

    @BeforeEach
    void setUp() {
        approvalRepository = mock(AiApprovalRepository.class);
        agentStateMachine = mock(AgentStateMachine.class);
        agentOrchestrator = mock(AgentOrchestrator.class);
        auditLogService = mock(AuditLogService.class);

        TransactionTemplate immediateTx = mock(TransactionTemplate.class);
        when(immediateTx.execute(any())).thenAnswer(inv -> {
            @SuppressWarnings("unchecked")
            TransactionCallback<Object> callback = inv.getArgument(0);
            return callback.doInTransaction(mock(TransactionStatus.class));
        });

        approvalService = new ApprovalService(
                approvalRepository,
                agentStateMachine,
                agentOrchestrator,
                auditLogService,
                immediateTx,
                JsonMapper.builder().build());
    }

    @Test
    void blocksSelfApprovalEvenWhenRequesterIsCompanyAdmin() {
        UUID approvalId = UUID.randomUUID();
        UUID runId = UUID.randomUUID();
        AiApproval pending = pendingApproval(approvalId, 101L, runId, 1001L, Instant.now().plusSeconds(300));
        when(approvalRepository.findByIdAndCompanyId(approvalId, 101L)).thenReturn(Optional.of(pending));

        TenantContext selfCaller =
                new TenantContext(101L, 1001L, "admin@co.test", Set.of("ROLE_ADMIN"), 1, "127.0.0.1");

        assertThatThrownBy(() -> approvalService.approve(approvalId, selfCaller, "Self approve attempt"))
                .isInstanceOf(AccessDeniedException.class)
                .hasMessageContaining("Separation of duties violation");

        verify(auditLogService).recordEvent(
                eq(101L),
                eq(1001L),
                eq(runId),
                eq("APPROVAL_SELF_DECISION_DENIED"),
                eq("ai_approval"),
                eq(approvalId.toString()),
                eq(AuditOutcome.DENIED),
                eq("127.0.0.1"),
                anyMap());
        verifyNoInteractions(agentOrchestrator);
    }

    @Test
    void blocksNonApproverWithoutAdminOrApprovalPermission() {
        UUID approvalId = UUID.randomUUID();
        UUID runId = UUID.randomUUID();
        AiApproval pending = pendingApproval(approvalId, 101L, runId, 1001L, Instant.now().plusSeconds(300));
        when(approvalRepository.findByIdAndCompanyId(approvalId, 101L)).thenReturn(Optional.of(pending));

        TenantContext employee =
                new TenantContext(101L, 1002L, "emp@co.test", Set.of("ORDER:READ"), 1, "127.0.0.1");

        assertThatThrownBy(() -> approvalService.approve(approvalId, employee, "Attempt"))
                .isInstanceOf(AccessDeniedException.class)
                .hasMessageContaining("APPROVAL:DECIDE");

        verify(auditLogService).recordEvent(
                eq(101L),
                eq(1002L),
                eq(runId),
                eq("APPROVAL_DECISION_DENIED"),
                eq("ai_approval"),
                eq(approvalId.toString()),
                eq(AuditOutcome.DENIED),
                eq("127.0.0.1"),
                anyMap());
        verifyNoInteractions(agentOrchestrator);
    }

    @Test
    void isolatesTenantsWithNotFoundError() {
        UUID approvalId = UUID.randomUUID();
        when(approvalRepository.findByIdAndCompanyId(approvalId, 202L)).thenReturn(Optional.empty());

        TenantContext tenantB =
                new TenantContext(202L, 2001L, "admin@other.test", Set.of("ROLE_ADMIN"), 1, "127.0.0.1");

        assertThatThrownBy(() -> approvalService.approve(approvalId, tenantB, "Cross tenant"))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void rejectsExpiredPendingApprovalAndMarksRunFailed() {
        UUID approvalId = UUID.randomUUID();
        UUID runId = UUID.randomUUID();
        AiApproval expiredPending = pendingApproval(approvalId, 101L, runId, 1001L, Instant.now().minusSeconds(60));
        AiAgentRun waitingRun = new AiAgentRun(101L, 1001L, null, "idem-1", "{}");
        waitingRun.setState(AgentRunState.WAITING_APPROVAL);

        when(approvalRepository.findByIdAndCompanyId(approvalId, 101L))
                .thenReturn(Optional.of(expiredPending));
        when(approvalRepository.saveAndFlush(any(AiApproval.class))).thenAnswer(inv -> inv.getArgument(0));
        when(agentStateMachine.getRunForCompany(runId, 101L)).thenReturn(waitingRun);

        TenantContext approver =
                new TenantContext(101L, 1002L, "mgr@co.test", Set.of("APPROVAL:DECIDE"), 1, "127.0.0.1");

        assertThatThrownBy(() -> approvalService.approve(approvalId, approver, "Too late"))
                .isInstanceOf(InvalidStateTransitionException.class)
                .hasMessageContaining("expired");

        assertThat(expiredPending.getStatus()).isEqualTo(ApprovalStatus.EXPIRED);
        verify(agentStateMachine).transition(
                eq(runId),
                eq(101L),
                eq(AgentRunState.FAILED),
                eq(null),
                eq(AgentVerificationStatus.FAILED),
                eq(null),
                eq("Approval request expired before decision"));
        verifyNoInteractions(agentOrchestrator);
    }

    @Test
    void allowsRequesterToCancelOwnPendingApproval() {
        UUID approvalId = UUID.randomUUID();
        UUID runId = UUID.randomUUID();
        AiApproval pending = pendingApproval(approvalId, 101L, runId, 1001L, Instant.now().plusSeconds(300));
        AiAgentRun failedRun = new AiAgentRun(101L, 1001L, null, "idem-1", "{}");
        failedRun.setState(AgentRunState.FAILED);

        when(approvalRepository.findByIdAndCompanyId(approvalId, 101L)).thenReturn(Optional.of(pending));
        when(approvalRepository.saveAndFlush(any(AiApproval.class))).thenAnswer(inv -> inv.getArgument(0));
        when(agentStateMachine.transitionExpected(
                eq(runId),
                eq(101L),
                eq(AgentRunState.WAITING_APPROVAL),
                eq(AgentRunState.FAILED),
                eq(null),
                eq(AgentVerificationStatus.NOT_REQUIRED),
                eq(null),
                any())).thenReturn(failedRun);

        TenantContext requester =
                new TenantContext(101L, 1001L, "emp@co.test", Set.of("ORDER:CREATE"), 1, "127.0.0.1");

        ApprovalService.ApprovalDecisionResult res =
                approvalService.cancel(approvalId, requester, "Changed my mind");

        assertThat(res.approval().getStatus()).isEqualTo(ApprovalStatus.CANCELLED);
        assertThat(res.run().getState()).isEqualTo(AgentRunState.FAILED);
    }

    private static AiApproval pendingApproval(
            UUID id, long companyId, UUID runId, long requestedBy, Instant expiresAt) {
        AiApproval approval = new AiApproval(
                companyId,
                runId,
                requestedBy,
                "createDraftOrder",
                ToolRiskLevel.HIGH_RISK_WRITE,
                "{\"toolName\":\"createDraftOrder\"}",
                expiresAt);
        org.springframework.test.util.ReflectionTestUtils.setField(approval, "id", id);
        return approval;
    }
}
