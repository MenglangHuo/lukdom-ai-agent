package com.bronx.ai.tools.service;

import com.bronx.ai.audit.service.AuditLogService;
import com.bronx.ai.audit.enums.AuditOutcome;
import com.bronx.ai.common.exception.ConcurrentCoordinationException;
import com.bronx.ai.reliability.service.RetryPolicyGuard;
import com.bronx.ai.reliability.service.RetryPolicyGuard.CircuitOpenException;
import com.bronx.ai.reliability.service.RetryPolicyGuard.ExhaustedTransientException;
import com.bronx.ai.reliability.service.ExecutionLoopGuard;
import com.bronx.ai.reliability.exception.LoopGuardException;
import com.bronx.ai.reliability.service.ScopePolicyGuard;
import com.bronx.ai.reliability.service.DistributedLockService;
import com.bronx.ai.reliability.service.ResourceLockKeyResolver;
import com.bronx.ai.security.dto.TenantContext;
import com.bronx.ai.security.context.TenantContextHolder;
import com.bronx.ai.security.service.ToolAuthorizationService;
import com.bronx.ai.tools.dto.ToolDescriptor;
import com.bronx.ai.tools.dto.ToolResult;
import com.bronx.ai.tools.enums.ToolRiskLevel;
import com.bronx.ai.tools.client.BronxCrmClient.CrmClientException;
import com.bronx.ai.tools.client.BronxCrmClient.CrmUnauthorizedException;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import com.bronx.ai.tools.entity.AiToolExecution;
import com.bronx.ai.tools.repository.AiToolExecutionRepository;

/**
 * Executes CRM tool invocations inside {@link RetryPolicyGuard} after enforcing server-side
 * {@link ToolAuthorizationService} checks, {@link ScopePolicyGuard}, {@link ExecutionLoopGuard}
 * budgets, HITL approvals, and tenant-scoped {@link DistributedLockService} write locks,
 * persisting full tenant-scoped audit trails to {@code ai_tool_executions}.
 */
@Service
public class ToolExecutionService {

    private static final Logger log = LoggerFactory.getLogger(ToolExecutionService.class);

    private final AiToolExecutionRepository executionRepository;
    private final RetryPolicyGuard retryPolicyGuard;
    private final ToolAuthorizationService toolAuthorizationService;
    private final ScopePolicyGuard scopePolicyGuard;
    private final ExecutionLoopGuard executionLoopGuard;
    private final Validator validator;
    private final TransactionTemplate transactionTemplate;
    private final JsonMapper jsonMapper;
    private final ToolExecutionHook toolExecutionHook;
    private final ObjectProvider<ApprovalExecutionHook> approvalExecutionHookProvider;
    private final DistributedLockService distributedLockService;
    private final ResourceLockKeyResolver resourceLockKeyResolver;
    private final AuditLogService auditLogService;

    public ToolExecutionService(
            AiToolExecutionRepository executionRepository,
            RetryPolicyGuard retryPolicyGuard,
            ToolAuthorizationService toolAuthorizationService,
            ScopePolicyGuard scopePolicyGuard,
            ExecutionLoopGuard executionLoopGuard,
            Validator validator,
            TransactionTemplate transactionTemplate,
            JsonMapper jsonMapper,
            ObjectProvider<ToolExecutionHook> toolExecutionHookProvider,
            ObjectProvider<ApprovalExecutionHook> approvalExecutionHookProvider,
            ObjectProvider<DistributedLockService> distributedLockServiceProvider,
            ObjectProvider<ResourceLockKeyResolver> resourceLockKeyResolverProvider,
            ObjectProvider<AuditLogService> auditLogServiceProvider
    ) {
        this.executionRepository = Objects.requireNonNull(executionRepository, "executionRepository");
        this.retryPolicyGuard = Objects.requireNonNull(retryPolicyGuard, "retryPolicyGuard");
        this.toolAuthorizationService = Objects.requireNonNull(toolAuthorizationService, "toolAuthorizationService");
        this.scopePolicyGuard = Objects.requireNonNull(scopePolicyGuard, "scopePolicyGuard");
        this.executionLoopGuard = Objects.requireNonNull(executionLoopGuard, "executionLoopGuard");
        this.validator = Objects.requireNonNull(validator, "validator");
        this.transactionTemplate = Objects.requireNonNull(transactionTemplate, "transactionTemplate");
        this.jsonMapper = Objects.requireNonNull(jsonMapper, "jsonMapper");
        this.toolExecutionHook = toolExecutionHookProvider != null ? toolExecutionHookProvider.getIfAvailable() : null;
        this.approvalExecutionHookProvider = Objects.requireNonNull(
                approvalExecutionHookProvider, "approvalExecutionHookProvider");
        this.distributedLockService = distributedLockServiceProvider != null
                ? distributedLockServiceProvider.getIfAvailable()
                : null;
        this.resourceLockKeyResolver = resourceLockKeyResolverProvider != null
                ? resourceLockKeyResolverProvider.getIfAvailable()
                : null;
        this.auditLogService = auditLogServiceProvider != null
                ? auditLogServiceProvider.getIfAvailable()
                : null;
    }

    public <R, T> ToolResult<T> execute(
            ToolDescriptor descriptor,
            R requestArgs,
            String idempotencyKey,
            Supplier<T> crmAction
    ) {
        TenantContext tenant = TenantContextHolder.get();
        long companyId = tenant.companyId();
        long userId = tenant.userId();

        if (requestArgs != null) {
            Set<ConstraintViolation<R>> violations = validator.validate(requestArgs);
            if (!violations.isEmpty()) {
                String summary = violations.stream()
                        .map(v -> v.getPropertyPath() + ": " + v.getMessage())
                        .collect(Collectors.joining("; "));
                return new ToolResult.Error<>("VALIDATION_ERROR", summary, null);
            }
        }

        if (descriptor.requiresIdempotencyKey() && (idempotencyKey == null || idempotencyKey.isBlank())) {
            return new ToolResult.Error<>(
                    "MISSING_IDEMPOTENCY_KEY",
                    "Tool '" + descriptor.toolName() + "' requires an explicit idempotencyKey",
                    null
            );
        }

        String sanitizedRequestJson = toSafeJson(requestArgs);
        // Resolve the active AgentOrchestrator run (if called inside an agent run rather than standalone).
        Optional<ToolExecutionHook.ToolRunBinding> activeBinding = resolveActiveBinding(companyId);

        // 1. Server-side RBAC check: never trust the LLM to respect permissions on its own.
        UUID activeRunId = activeBinding.map(ToolExecutionHook.ToolRunBinding::runId).orElse(null);
        ToolAuthorizationService.AuthorizationDecision authDecision =
                toolAuthorizationService.authorizeTool(
                        tenant,
                        descriptor.toolName(),
                        descriptor.domain(),
                        descriptor.riskLevel().name(),
                        descriptor.requiredPermissions(),
                        activeRunId);
        if (!authDecision.allowed()) {
            String execId = recordDeniedExecution(
                    activeBinding.orElse(null),
                    companyId,
                    userId,
                    descriptor,
                    idempotencyKey,
                    sanitizedRequestJson,
                    authDecision.reason());
            return new ToolResult.Unauthorized<>(authDecision.reason(), execId);
        }

        // 2. Cross-user guard: non-admins can only query/act on their own verified userId.
        if (requestArgs instanceof com.bronx.ai.tools.annotation.TargetUserScoped scoped) {
            ToolAuthorizationService.AuthorizationDecision targetUserDecision =
                    toolAuthorizationService.authorizeTargetUserAccess(
                            tenant,
                            descriptor.toolName(),
                            descriptor.domain(),
                            descriptor.riskLevel().name(),
                            scoped.targetUserId(),
                            activeRunId);
            if (!targetUserDecision.allowed()) {
                String execId = recordDeniedExecution(
                        activeBinding.orElse(null),
                        companyId,
                        userId,
                        descriptor,
                        idempotencyKey,
                        sanitizedRequestJson,
                        targetUserDecision.reason());
                return new ToolResult.Unauthorized<>(targetUserDecision.reason(), execId);
            }
        }

        // 3. Runtime scope guard: ensure the tool is in the planner's allowedTools set for this intent.
        ScopePolicyGuard.ScopeDecision scopeDecision =
                scopePolicyGuard.checkScope(tenant, descriptor.toolName(), descriptor.riskLevel().name());
        if (!scopeDecision.allowed()) {
            String execId = recordDeniedExecution(
                    activeBinding.orElse(null),
                    companyId,
                    userId,
                    descriptor,
                    idempotencyKey,
                    sanitizedRequestJson,
                    scopeDecision.reason());
            return new ToolResult.Error<>(
                    "SCOPE_DRIFT_BLOCKED",
                    scopeDecision.reason(),
                    execId
            );
        }

        // 4. Deterministic replay (checked BEFORE loop guard): if resuming after approval/crash,
        // return the already-committed CRM output without re-hitting CRM or consuming loop budget.
        if (activeBinding.isPresent() && toolExecutionHook != null) {
            ToolExecutionHook.ToolRunBinding binding = activeBinding.get();
            Optional<ToolExecutionHook.ReplayedToolSuccess> replayed = toolExecutionHook.findReplayedSuccess(
                    binding.runId(), companyId, descriptor.toolName(), sanitizedRequestJson);
            if (replayed.isPresent()) {
                ToolResult<T> replayedResult = restoreReplayedSuccess(replayed.get());
                if (replayedResult != null) {
                    log.atInfo()
                            .addKeyValue("companyId", companyId)
                            .addKeyValue("runId", binding.runId())
                            .addKeyValue("toolName", descriptor.toolName())
                            .addKeyValue("replayedExecutionId", replayed.get().executionId())
                            .log("Replayed previously committed CRM tool output without re-invoking CRM");
                    return replayedResult;
                }
            }
        }

        // 5. Loop/budget guard: trips on excessive calls or repeated identical tool+args loops.
        try {
            executionLoopGuard.beforeToolCall(descriptor.toolName(), sanitizedRequestJson);
        } catch (LoopGuardException loopEx) {
            recordImmediateTerminalExecution(
                    activeBinding.orElse(null),
                    companyId,
                    userId,
                    descriptor,
                    idempotencyKey,
                    sanitizedRequestJson,
                    AiToolExecution.ExecutionStatus.CANCELLED,
                    AiToolExecution.VerificationStatus.NOT_REQUIRED,
                    loopEx.getMessage()
            );
            throw loopEx;
        }

        // 6. HITL approval gate (via lazy ObjectProvider to avoid circular Spring bean DI):
        // throws ApprovalRequiredException before any write lock or CRM mutation if unapproved.
        ApprovalExecutionHook approvalExecutionHook = approvalExecutionHookProvider.getIfAvailable();
        if (approvalExecutionHook != null) {
            approvalExecutionHook.evaluateBeforeExecute(
                    activeBinding,
                    companyId,
                    userId,
                    descriptor,
                    sanitizedRequestJson,
                    idempotencyKey
            );
        }

        // 7. Per-entity distributed write lock to serialize overlapping mutations on the same CRM record.
        DistributedLockService.LockLease resourceLease = null;
        if (descriptor.riskLevel() != ToolRiskLevel.READ_ONLY
                && distributedLockService != null
                && resourceLockKeyResolver != null) {
            Optional<String> resourceLockKey = resourceLockKeyResolver.resolveWriteLockKey(
                    companyId, descriptor, sanitizedRequestJson);
            if (resourceLockKey.isPresent()) {
                Optional<DistributedLockService.LockLease> acquired = distributedLockService.acquire(
                        resourceLockKey.get(),
                        distributedLockService.properties().resourceLockTtlMs());
                if (acquired.isEmpty()) {
                    String conflictMsg = "Concurrent write coordination conflict on CRM resource for tool '"
                            + descriptor.toolName() + "'";
                    recordImmediateTerminalExecution(
                            activeBinding.orElse(null),
                            companyId,
                            userId,
                            descriptor,
                            idempotencyKey,
                            sanitizedRequestJson,
                            AiToolExecution.ExecutionStatus.DENIED,
                            AiToolExecution.VerificationStatus.FAILED,
                            conflictMsg
                    );
                    if (auditLogService != null) {
                        auditLogService.recordEvent(
                                companyId,
                                userId,
                                activeRunId,
                                "COORDINATION_LOCK_CONFLICT",
                                "crm_lock",
                                resourceLockKey.get(),
                                AuditOutcome.DENIED,
                                tenant.clientIp(),
                                Map.of("toolName", descriptor.toolName(), "domain", descriptor.domain()));
                    }
                    throw new ConcurrentCoordinationException(conflictMsg);
                }
                resourceLease = acquired.get();
            }
        }

        AiToolExecution.VerificationStatus initialVerification = descriptor.riskLevel() == ToolRiskLevel.READ_ONLY
                ? AiToolExecution.VerificationStatus.NOT_REQUIRED
                : AiToolExecution.VerificationStatus.PENDING;

        // Short TX 1: bind/start run step (or standalone anchor run) + persist PENDING execution atomically
        ExecutionIds ids = registerPendingExecution(
                activeBinding.orElse(null),
                companyId,
                userId,
                descriptor,
                idempotencyKey,
                sanitizedRequestJson,
                initialVerification
        );

        String execIdStr = ids.executionId().toString();
        long startNanos = System.nanoTime();

        try (DistributedLockService.LockLease ignoredLease = resourceLease) {
            RetryPolicyGuard.AttemptOutcome<T> outcome = retryPolicyGuard.execute(
                    descriptor.domain(),
                    descriptor.riskLevel(),
                    idempotencyKey,
                    crmAction
            );
            int latencyMs = elapsedMs(startNanos);
            finalizeExecution(
                    ids, companyId, descriptor.toolName(), AiToolExecution.ExecutionStatus.SUCCESS,
                    outcome.retryCount(), latencyMs, toSafeJson(outcome.value()), null);
            return new ToolResult.Success<>(outcome.value(), execIdStr);

        } catch (CrmUnauthorizedException ex) {
            int latencyMs = elapsedMs(startNanos);
            finalizeExecution(
                    ids, companyId, descriptor.toolName(), AiToolExecution.ExecutionStatus.DENIED,
                    0, latencyMs, null, ex.getMessage());
            log.atWarn()
                    .addKeyValue("companyId", companyId)
                    .addKeyValue("toolName", descriptor.toolName())
                    .addKeyValue("executionId", execIdStr)
                    .log("CRM rejected tool call with authorization failure");
            return new ToolResult.Unauthorized<>(ex.getMessage(), execIdStr);

        } catch (CircuitOpenException ex) {
            int latencyMs = elapsedMs(startNanos);
            finalizeExecution(
                    ids, companyId, descriptor.toolName(), AiToolExecution.ExecutionStatus.FAILED,
                    0, latencyMs, null, ex.getMessage());
            return new ToolResult.RetryableError<>("CIRCUIT_OPEN", ex.getMessage(), true, execIdStr);

        } catch (ExhaustedTransientException ex) {
            int latencyMs = elapsedMs(startNanos);
            AiToolExecution.ExecutionStatus status = ex.isTimeout()
                    ? AiToolExecution.ExecutionStatus.TIMEOUT
                    : AiToolExecution.ExecutionStatus.FAILED;
            finalizeExecution(
                    ids, companyId, descriptor.toolName(), status,
                    ex.getRetryCount(), latencyMs, null, ex.getMessage());
            return new ToolResult.RetryableError<>(
                    ex.isTimeout() ? "CRM_TIMEOUT" : "CRM_TRANSIENT_FAILURE",
                    ex.getMessage() + " (do not assume the operation succeeded)",
                    false,
                    execIdStr
            );

        } catch (CrmClientException ex) {
            int latencyMs = elapsedMs(startNanos);
            finalizeExecution(
                    ids, companyId, descriptor.toolName(), AiToolExecution.ExecutionStatus.FAILED,
                    0, latencyMs, null, ex.getMessage());
            return new ToolResult.Error<>(ex.getCode(), ex.getMessage(), execIdStr);

        } catch (RuntimeException ex) {
            int latencyMs = elapsedMs(startNanos);
            finalizeExecution(
                    ids, companyId, descriptor.toolName(), AiToolExecution.ExecutionStatus.FAILED,
                    0, latencyMs, null, "Unexpected tool failure");
            log.atError()
                    .addKeyValue("companyId", companyId)
                    .addKeyValue("toolName", descriptor.toolName())
                    .addKeyValue("executionId", execIdStr)
                    .setCause(ex)
                    .log("Unexpected error executing CRM tool");
            return new ToolResult.Error<>("TOOL_INTERNAL_ERROR", "Tool execution failed unexpectedly", execIdStr);
        }
    }

    @Transactional(readOnly = true)
    public Page<AiToolExecution> listExecutionsForCurrentCompany(Pageable pageable) {
        long companyId = TenantContextHolder.get().companyId();
        return executionRepository.findByCompanyIdOrderByCreatedAtDesc(companyId, pageable);
    }

    private Optional<ToolExecutionHook.ToolRunBinding> resolveActiveBinding(long companyId) {
        if (toolExecutionHook == null) {
            return Optional.empty();
        }
        return toolExecutionHook.currentBinding()
                .filter(binding -> binding.companyId() == companyId);
    }

    private ExecutionIds registerPendingExecution(
            ToolExecutionHook.ToolRunBinding activeBinding,
            long companyId,
            long userId,
            ToolDescriptor descriptor,
            String idempotencyKey,
            String sanitizedRequestJson,
            AiToolExecution.VerificationStatus initialVerification
    ) {
        ToolExecutionHook hook = requireToolExecutionHook();
        ExecutionIds ids = transactionTemplate.execute(tx -> {
            if (activeBinding != null) {
                UUID stepId = hook.startToolStep(
                        activeBinding.runId(), companyId, descriptor.toolName(), sanitizedRequestJson);
                AiToolExecution exec = new AiToolExecution(
                        companyId,
                        activeBinding.runId(),
                        descriptor.toolName(),
                        descriptor.riskLevel(),
                        AiToolExecution.ExecutionStatus.PENDING,
                        idempotencyKey,
                        sanitizedRequestJson,
                        initialVerification
                );
                exec.setStepId(stepId);
                UUID execId = executionRepository.save(exec).getId();
                return new ExecutionIds(activeBinding.runId(), stepId, execId, false);
            }

            UUID standaloneRunId = hook.startStandaloneRun(
                    companyId, userId, descriptor.toolName(), sanitizedRequestJson);
            AiToolExecution exec = executionRepository.save(new AiToolExecution(
                    companyId,
                    standaloneRunId,
                    descriptor.toolName(),
                    descriptor.riskLevel(),
                    AiToolExecution.ExecutionStatus.PENDING,
                    idempotencyKey,
                    sanitizedRequestJson,
                    initialVerification
            ));
            return new ExecutionIds(standaloneRunId, null, exec.getId(), true);
        });
        if (ids == null) {
            throw new IllegalStateException("Failed to create tool execution record");
        }
        return ids;
    }

    private void finalizeExecution(
            ExecutionIds ids,
            long companyId,
            String toolName,
            AiToolExecution.ExecutionStatus status,
            int retryCount,
            int latencyMs,
            String responseJson,
            String errorMessage
    ) {
        transactionTemplate.executeWithoutResult(tx -> {
            executionRepository.findByIdAndCompanyId(ids.executionId(), companyId).ifPresent(exec -> {
                exec.setStatus(status);
                exec.setRetryCount(retryCount);
                exec.setLatencyMs(latencyMs);
                exec.setResponsePayload(responseJson);
                exec.setErrorMessage(errorMessage);
                executionRepository.save(exec);
            });
            if (toolExecutionHook != null) {
                if (ids.standaloneRun()) {
                    toolExecutionHook.finishStandaloneRun(
                            ids.runId(), companyId, status, responseJson, errorMessage);
                } else if (ids.stepId() != null) {
                    toolExecutionHook.finishToolStep(
                            ids.runId(), ids.stepId(), companyId, toolName,
                            status, responseJson, errorMessage, latencyMs);
                }
            }
        });
    }

    private String recordDeniedExecution(
            ToolExecutionHook.ToolRunBinding activeBinding,
            long companyId,
            long userId,
            ToolDescriptor descriptor,
            String idempotencyKey,
            String sanitizedRequestJson,
            String reason) {
        UUID execId = recordImmediateTerminalExecution(
                activeBinding,
                companyId,
                userId,
                descriptor,
                idempotencyKey,
                sanitizedRequestJson,
                AiToolExecution.ExecutionStatus.DENIED,
                AiToolExecution.VerificationStatus.NOT_REQUIRED,
                reason
        );
        return execId.toString();
    }

    private UUID recordImmediateTerminalExecution(
            ToolExecutionHook.ToolRunBinding activeBinding,
            long companyId,
            long userId,
            ToolDescriptor descriptor,
            String idempotencyKey,
            String sanitizedRequestJson,
            AiToolExecution.ExecutionStatus terminalStatus,
            AiToolExecution.VerificationStatus verificationStatus,
            String errorMessage
    ) {
        ToolExecutionHook hook = requireToolExecutionHook();
        UUID executionId = transactionTemplate.execute(tx -> {
            UUID runId;
            UUID stepId = null;
            if (activeBinding != null) {
                runId = activeBinding.runId();
                stepId = hook.recordFailedToolStep(
                        runId, companyId, descriptor.toolName(), sanitizedRequestJson, errorMessage);
            } else {
                runId = hook.recordTerminalStandaloneRun(
                        companyId, userId, descriptor.toolName(), sanitizedRequestJson, errorMessage);
            }
            AiToolExecution exec = new AiToolExecution(
                    companyId,
                    runId,
                    descriptor.toolName(),
                    descriptor.riskLevel(),
                    terminalStatus,
                    idempotencyKey,
                    sanitizedRequestJson,
                    verificationStatus
            );
            exec.setStepId(stepId);
            exec.setRetryCount(0);
            exec.setLatencyMs(0);
            exec.setErrorMessage(errorMessage);
            return executionRepository.save(exec).getId();
        });
        if (executionId == null) {
            throw new IllegalStateException("Failed to record terminal tool execution");
        }
        return executionId;
    }

    private ToolExecutionHook requireToolExecutionHook() {
        if (toolExecutionHook == null) {
            throw new IllegalStateException(
                    "ToolExecutionHook bean is required to anchor tool executions in ai_agent_runs");
        }
        return toolExecutionHook;
    }

    @SuppressWarnings("unchecked")
    private <T> ToolResult<T> restoreReplayedSuccess(ToolExecutionHook.ReplayedToolSuccess replayed) {
        try {
            JsonNode payload = replayed.responsePayloadJson() == null
                    ? jsonMapper.nullNode()
                    : jsonMapper.readTree(replayed.responsePayloadJson());
            return (ToolResult<T>) new ToolResult.Success<>(payload, replayed.executionId().toString());
        } catch (Exception ex) {
            log.atWarn()
                    .addKeyValue("executionId", replayed.executionId())
                    .setCause(ex)
                    .log("Unable to deserialize replayed tool payload; executing fresh call");
            return null;
        }
    }

    private String toSafeJson(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return jsonMapper.writeValueAsString(value);
        } catch (Exception ex) {
            return "{\"serializationError\":true}";
        }
    }

    private static int elapsedMs(long startNanos) {
        return (int) Math.min(Integer.MAX_VALUE, (System.nanoTime() - startNanos) / 1_000_000L);
    }

    private record ExecutionIds(UUID runId, UUID stepId, UUID executionId, boolean standaloneRun) {}
}
