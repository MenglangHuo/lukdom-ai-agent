package com.bronx.ai.approval.service;

import com.bronx.ai.agent.entity.AiAgentRun;
import com.bronx.ai.agent.enums.AgentRunState;
import com.bronx.ai.agent.enums.AgentVerificationStatus;
import com.bronx.ai.agent.service.AgentOrchestrator;
import com.bronx.ai.agent.service.AgentStateMachine;
import com.bronx.ai.approval.dto.ApprovalProposal;
import com.bronx.ai.approval.entity.AiApproval;
import com.bronx.ai.approval.repository.AiApprovalRepository;
import com.bronx.ai.approval.enums.ApprovalStatus;
import com.bronx.ai.audit.service.AuditLogService;
import com.bronx.ai.audit.enums.AuditOutcome;
import com.bronx.ai.common.exception.InvalidStateTransitionException;
import com.bronx.ai.common.exception.ResourceNotFoundException;
import com.bronx.ai.observability.dto.CorrelationContext;
import com.bronx.ai.observability.context.CorrelationContextHolder;
import com.bronx.ai.reliability.service.DistributedLockService;
import com.bronx.ai.reliability.dto.TenantLockKey;
import com.bronx.ai.security.dto.TenantContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Coordinates human-in-the-loop approval queue queries, authorization & separation-of-duties
 * enforcement (prohibiting self-approval), atomic approve/reject/cancel transitions under
 * distributed run locks, overdue expiry sweeping, and verified agent run resumption.
 */
@Service
public class ApprovalService {

    private static final Logger log = LoggerFactory.getLogger(ApprovalService.class);
    private static final String PERMISSION_APPROVAL_DECIDE = "APPROVAL:DECIDE";

    private final AiApprovalRepository approvalRepository;
    private final AgentStateMachine agentStateMachine;
    private final AgentOrchestrator agentOrchestrator;
    private final AuditLogService auditLogService;
    private final TransactionTemplate transactionTemplate;
    private final JsonMapper jsonMapper;
    private final DistributedLockService distributedLockService;

    public ApprovalService(
            AiApprovalRepository approvalRepository,
            AgentStateMachine agentStateMachine,
            AgentOrchestrator agentOrchestrator,
            AuditLogService auditLogService,
            TransactionTemplate transactionTemplate,
            JsonMapper jsonMapper
    ) {
        this(
                approvalRepository,
                agentStateMachine,
                agentOrchestrator,
                auditLogService,
                transactionTemplate,
                jsonMapper,
                null);
    }

    @Autowired
    public ApprovalService(
            AiApprovalRepository approvalRepository,
            AgentStateMachine agentStateMachine,
            AgentOrchestrator agentOrchestrator,
            AuditLogService auditLogService,
            TransactionTemplate transactionTemplate,
            JsonMapper jsonMapper,
            ObjectProvider<DistributedLockService> distributedLockServiceProvider
    ) {
        this.approvalRepository = Objects.requireNonNull(approvalRepository, "approvalRepository");
        this.agentStateMachine = Objects.requireNonNull(agentStateMachine, "agentStateMachine");
        this.agentOrchestrator = Objects.requireNonNull(agentOrchestrator, "agentOrchestrator");
        this.auditLogService = Objects.requireNonNull(auditLogService, "auditLogService");
        this.transactionTemplate = Objects.requireNonNull(transactionTemplate, "transactionTemplate");
        this.jsonMapper = Objects.requireNonNull(jsonMapper, "jsonMapper");
        this.distributedLockService = distributedLockServiceProvider != null
                ? distributedLockServiceProvider.getIfAvailable()
                : null;
    }

    public record ApprovalDecisionResult(AiApproval approval, AiAgentRun run) {}

    @Transactional(readOnly = true)
    public Page<AiApproval> listApprovals(long companyId, ApprovalStatus statusFilter, Pageable pageable) {
        if (statusFilter != null) {
            return approvalRepository.findByCompanyIdAndStatusOrderByCreatedAtDesc(
                    companyId, statusFilter, pageable);
        }
        return approvalRepository.findByCompanyIdOrderByCreatedAtDesc(companyId, pageable);
    }

    @Transactional(readOnly = true)
    public AiApproval getApproval(UUID approvalId, long companyId) {
        return approvalRepository.findByIdAndCompanyId(approvalId, companyId)
                .orElseThrow(() -> new ResourceNotFoundException("Approval request not found: " + approvalId));
    }

    public ApprovalDecisionResult approve(UUID approvalId, TenantContext caller, String reason) {
        long companyId = caller.companyId();
        AiApproval preflight = getApproval(approvalId, companyId);
        // Enforce RBAC + separation of duties (requester cannot approve their own action).
        enforceApproverAuthorityAndSeparationOfDuties(preflight, caller, "approve");

        Instant now = Instant.now();
        String cleanReason = normalizeReason(reason, "Approved by human reviewer");

        CorrelationContext previousCorrelation = CorrelationContextHolder.bindRun(
                companyId, caller.userId(), preflight.getRunId(), null);
        // Serialize concurrent /approve, /reject, or /cancel calls on the same runId.
        try (DistributedLockService.LockLease ignoredLock = acquireRunLockIfAvailable(
                companyId,
                preflight.getRunId(),
                "Approval decision is already in progress for run " + preflight.getRunId())) {

            // Commit the approval + state transition in a short DB transaction BEFORE calling
            // resumeApprovedRun (which invokes CRM/LLM HTTP calls outside any open transaction).
            AiApproval approved = transactionTemplate.execute(tx -> {
                AiApproval target = approvalRepository.findByIdAndCompanyId(approvalId, companyId)
                        .orElseThrow(() -> new ResourceNotFoundException(
                                "Approval request not found: " + approvalId));
                ensurePendingAndUnexpiredOrExpire(target, caller, now);

                target.approve(caller.userId(), cleanReason, now);
                AiApproval saved = approvalRepository.saveAndFlush(target);

                agentStateMachine.transitionExpected(
                        saved.getRunId(),
                        companyId,
                        AgentRunState.WAITING_APPROVAL,
                        AgentRunState.EXECUTING,
                        null,
                        null,
                        null,
                        null);
                return saved;
            });

            if (approved == null) {
                throw new IllegalStateException("Failed to commit approval decision");
            }

            auditLogService.recordEvent(
                    companyId,
                    caller.userId(),
                    approved.getRunId(),
                    "APPROVAL_APPROVED",
                    "ai_approval",
                    approved.getId().toString(),
                    AuditOutcome.SUCCESS,
                    caller.clientIp(),
                    Map.of(
                            "actionType", approved.getActionType(),
                            "requestedBy", approved.getRequestedBy(),
                            "decidedBy", caller.userId()));

            ApprovalProposal proposal = parseProposal(approved.getProposedPayload());
            String methodPayloadJson = proposal.methodCallPayload() != null
                    ? proposal.methodCallPayload().toString()
                    : "{}";

            AiAgentRun resumedRun = agentOrchestrator.resumeApprovedRun(
                    approved.getRunId(),
                    companyId,
                    approved.getId(),
                    proposal.toolName(),
                    methodPayloadJson);

            return new ApprovalDecisionResult(approved, resumedRun);
        } finally {
            CorrelationContextHolder.restore(previousCorrelation);
        }
    }

    public ApprovalDecisionResult reject(UUID approvalId, TenantContext caller, String reason) {
        long companyId = caller.companyId();
        AiApproval preflight = getApproval(approvalId, companyId);
        enforceApproverAuthorityAndSeparationOfDuties(preflight, caller, "reject");

        Instant now = Instant.now();
        String cleanReason = normalizeReason(reason, "Rejected by human reviewer");

        CorrelationContext previousCorrelation = CorrelationContextHolder.bindRun(
                companyId, caller.userId(), preflight.getRunId(), null);
        try (DistributedLockService.LockLease ignoredLock = acquireRunLockIfAvailable(
                companyId,
                preflight.getRunId(),
                "Approval decision is already in progress for run " + preflight.getRunId())) {

            ApprovalDecisionResult result = transactionTemplate.execute(tx -> {
                AiApproval target = approvalRepository.findByIdAndCompanyId(approvalId, companyId)
                        .orElseThrow(() -> new ResourceNotFoundException(
                                "Approval request not found: " + approvalId));
                ensurePendingAndUnexpiredOrExpire(target, caller, now);

                target.reject(caller.userId(), cleanReason, now);
                AiApproval saved = approvalRepository.saveAndFlush(target);

                AiAgentRun failedRun = agentStateMachine.transitionExpected(
                        saved.getRunId(),
                        companyId,
                        AgentRunState.WAITING_APPROVAL,
                        AgentRunState.FAILED,
                        null,
                        AgentVerificationStatus.FAILED,
                        null,
                        "Escalated action rejected by human reviewer: " + cleanReason);
                return new ApprovalDecisionResult(saved, failedRun);
            });

            if (result == null) {
                throw new IllegalStateException("Failed to persist rejection");
            }

            auditLogService.recordEvent(
                    companyId,
                    caller.userId(),
                    result.approval().getRunId(),
                    "APPROVAL_REJECTED",
                    "ai_approval",
                    result.approval().getId().toString(),
                    AuditOutcome.DENIED,
                    caller.clientIp(),
                    Map.of(
                            "actionType", result.approval().getActionType(),
                            "requestedBy", result.approval().getRequestedBy(),
                            "decidedBy", caller.userId()));

            return result;
        } finally {
            CorrelationContextHolder.restore(previousCorrelation);
        }
    }

    public ApprovalDecisionResult cancel(UUID approvalId, TenantContext caller, String reason) {
        long companyId = caller.companyId();
        AiApproval preflight = getApproval(approvalId, companyId);
        boolean isRequester = caller.userId() == preflight.getRequestedBy();
        boolean isApprover = caller.isCompanyAdminOrHasPermission(PERMISSION_APPROVAL_DECIDE);
        if (!isRequester && !isApprover) {
            auditLogService.recordEvent(
                    companyId,
                    caller.userId(),
                    preflight.getRunId(),
                    "APPROVAL_DECISION_DENIED",
                    "ai_approval",
                    approvalId.toString(),
                    AuditOutcome.DENIED,
                    caller.clientIp(),
                    Map.of("action", "cancel"));
            throw new AccessDeniedException(
                    "Only the requester or an authorized approver may cancel approval " + approvalId);
        }

        Instant now = Instant.now();
        String cleanReason = normalizeReason(reason, "Cancelled prior to approval");

        CorrelationContext previousCorrelation = CorrelationContextHolder.bindRun(
                companyId, caller.userId(), preflight.getRunId(), null);
        try (DistributedLockService.LockLease ignoredLock = acquireRunLockIfAvailable(
                companyId,
                preflight.getRunId(),
                "Approval decision is already in progress for run " + preflight.getRunId())) {

            ApprovalDecisionResult result = transactionTemplate.execute(tx -> {
                AiApproval target = approvalRepository.findByIdAndCompanyId(approvalId, companyId)
                        .orElseThrow(() -> new ResourceNotFoundException(
                                "Approval request not found: " + approvalId));
                ensurePendingAndUnexpiredOrExpire(target, caller, now);

                target.cancel(caller.userId(), cleanReason, now);
                AiApproval saved = approvalRepository.saveAndFlush(target);

                AiAgentRun cancelledRun = agentStateMachine.transitionExpected(
                        saved.getRunId(),
                        companyId,
                        AgentRunState.WAITING_APPROVAL,
                        AgentRunState.FAILED,
                        null,
                        AgentVerificationStatus.NOT_REQUIRED,
                        null,
                        "Escalated action cancelled: " + cleanReason);
                return new ApprovalDecisionResult(saved, cancelledRun);
            });

            if (result == null) {
                throw new IllegalStateException("Failed to persist cancellation");
            }

            auditLogService.recordEvent(
                    companyId,
                    caller.userId(),
                    result.approval().getRunId(),
                    "APPROVAL_CANCELLED",
                    "ai_approval",
                    result.approval().getId().toString(),
                    AuditOutcome.DENIED,
                    caller.clientIp(),
                    Map.of("actionType", result.approval().getActionType()));

            return result;
        } finally {
            CorrelationContextHolder.restore(previousCorrelation);
        }
    }

    private DistributedLockService.LockLease acquireRunLockIfAvailable(
            long companyId, UUID runId, String conflictMessage) {
        if (distributedLockService == null) {
            return null;
        }
        return distributedLockService.acquireOrThrow(
                TenantLockKey.runLock(companyId, runId),
                distributedLockService.properties().runLockTtlMs(),
                conflictMessage);
    }

    public int expireOverdueApprovals() {
        Instant now = Instant.now();
        List<AiApproval> overdue =
                approvalRepository.findByStatusAndExpiresAtLessThanEqual(ApprovalStatus.PENDING, now);
        int expiredCount = 0;
        for (AiApproval candidate : overdue) {
            if (expireSingle(candidate.getId(), candidate.getCompanyId(), now)) {
                expiredCount++;
            }
        }
        if (expiredCount > 0) {
            log.atInfo()
                    .addKeyValue("expiredCount", expiredCount)
                    .log("Expired overdue pending human approval requests");
        }
        return expiredCount;
    }

    private boolean expireSingle(UUID approvalId, long companyId, Instant now) {
        AiApproval expired = transactionTemplate.execute(tx -> {
            AiApproval target = approvalRepository.findByIdAndCompanyId(approvalId, companyId)
                    .orElse(null);
            if (target == null || !target.getStatus().isPending() || target.getExpiresAt().isAfter(now)) {
                return null;
            }
            target.expire("Approval request expired before human decision", now);
            AiApproval saved = approvalRepository.saveAndFlush(target);
            AiAgentRun run = agentStateMachine.getRunForCompany(saved.getRunId(), companyId);
            if (run.getState() == AgentRunState.WAITING_APPROVAL) {
                agentStateMachine.transition(
                        saved.getRunId(),
                        companyId,
                        AgentRunState.FAILED,
                        null,
                        AgentVerificationStatus.FAILED,
                        null,
                        "Approval request expired before decision");
            }
            return saved;
        });

        if (expired != null) {
            auditLogService.recordEvent(
                    companyId,
                    null,
                    expired.getRunId(),
                    "APPROVAL_EXPIRED",
                    "ai_approval",
                    expired.getId().toString(),
                    AuditOutcome.FAILED,
                    null,
                    Map.of("actionType", expired.getActionType()));
            return true;
        }
        return false;
    }

    private void enforceApproverAuthorityAndSeparationOfDuties(
            AiApproval approval, TenantContext caller, String verb) {
        if (caller.userId() == approval.getRequestedBy()) {
            auditLogService.recordEvent(
                    caller.companyId(),
                    caller.userId(),
                    approval.getRunId(),
                    "APPROVAL_SELF_DECISION_DENIED",
                    "ai_approval",
                    approval.getId().toString(),
                    AuditOutcome.DENIED,
                    caller.clientIp(),
                    Map.of("attemptedAction", verb, "actionType", approval.getActionType()));
            throw new AccessDeniedException(
                    "Separation of duties violation: requester cannot "
                            + verb
                            + " their own escalated action");
        }

        if (!caller.isCompanyAdminOrHasPermission(PERMISSION_APPROVAL_DECIDE)) {
            auditLogService.recordEvent(
                    caller.companyId(),
                    caller.userId(),
                    approval.getRunId(),
                    "APPROVAL_DECISION_DENIED",
                    "ai_approval",
                    approval.getId().toString(),
                    AuditOutcome.DENIED,
                    caller.clientIp(),
                    Map.of("attemptedAction", verb, "requiredPermission", PERMISSION_APPROVAL_DECIDE));
            throw new AccessDeniedException(
                    "Caller lacks Company Admin role or " + PERMISSION_APPROVAL_DECIDE + " permission");
        }
    }

    private void ensurePendingAndUnexpiredOrExpire(
            AiApproval target, TenantContext caller, Instant now) {
        if (!target.getStatus().isPending()) {
            throw new InvalidStateTransitionException(
                    "Approval request " + target.getId() + " is already in status " + target.getStatus());
        }
        if (!target.getExpiresAt().isAfter(now)) {
            target.expire("Approval request expired before human decision", now);
            approvalRepository.saveAndFlush(target);
            AiAgentRun run = agentStateMachine.getRunForCompany(target.getRunId(), target.getCompanyId());
            if (run.getState() == AgentRunState.WAITING_APPROVAL) {
                agentStateMachine.transition(
                        target.getRunId(),
                        target.getCompanyId(),
                        AgentRunState.FAILED,
                        null,
                        AgentVerificationStatus.FAILED,
                        null,
                        "Approval request expired before decision");
            }
            auditLogService.recordEvent(
                    target.getCompanyId(),
                    caller.userId(),
                    target.getRunId(),
                    "APPROVAL_EXPIRED",
                    "ai_approval",
                    target.getId().toString(),
                    AuditOutcome.FAILED,
                    caller.clientIp(),
                    Map.of("actionType", target.getActionType()));
            throw new InvalidStateTransitionException(
                    "Approval request " + target.getId() + " has expired");
        }
    }

    private ApprovalProposal parseProposal(String payloadJson) {
        try {
            return jsonMapper.readValue(payloadJson, ApprovalProposal.class);
        } catch (Exception ex) {
            throw new IllegalStateException("Corrupt approval proposal payload", ex);
        }
    }

    private static String normalizeReason(String reason, String defaultReason) {
        if (reason == null || reason.isBlank()) {
            return defaultReason;
        }
        return reason.strip();
    }
}
