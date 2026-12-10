package com.bronx.ai.tools.audit;

import com.bronx.ai.audit.AuditLogService;
import com.bronx.ai.audit.AuditOutcome;
import com.bronx.ai.common.exception.ConcurrentCoordinationException;
import com.bronx.ai.reliability.RetryPolicyGuard;
import com.bronx.ai.reliability.RetryPolicyGuard.CircuitOpenException;
import com.bronx.ai.reliability.RetryPolicyGuard.ExhaustedTransientException;
import com.bronx.ai.reliability.guard.ExecutionLoopGuard;
import com.bronx.ai.reliability.guard.LoopGuardException;
import com.bronx.ai.reliability.guard.ScopePolicyGuard;
import com.bronx.ai.reliability.lock.DistributedLockService;
import com.bronx.ai.reliability.lock.ResourceLockKeyResolver;
import com.bronx.ai.security.TenantContext;
import com.bronx.ai.security.TenantContextHolder;
import com.bronx.ai.security.ToolAuthorizationService;
import com.bronx.ai.tools.ToolDescriptor;
import com.bronx.ai.tools.ToolResult;
import com.bronx.ai.tools.ToolRiskLevel;
import com.bronx.ai.tools.client.BronxCrmClient.CrmClientException;
import com.bronx.ai.tools.client.BronxCrmClient.CrmUnauthorizedException;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * Executes CRM tool invocations inside {@link RetryPolicyGuard} after enforcing server-side
 * {@link ToolAuthorizationService} checks, {@link ScopePolicyGuard}, {@link ExecutionLoopGuard}
 * budgets, HITL approvals, and tenant-scoped {@link DistributedLockService} write locks,
 * persisting full tenant-scoped audit trails to {@code ai_tool_executions}.
 */
@Service
public class ToolExecutionService {

    private static final Logger log = LoggerFactory.getLogger(ToolExecutionService.class);

    private final AiAgentRunStubRepository runStubRepository;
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
            AiAgentRunStubRepository runStubRepository,
            AiToolExecutionRepository executionRepository,
            RetryPolicyGuard retryPolicyGuard,
            ToolAuthorizationService toolAuthorizationService,
            ScopePolicyGuard scopePolicyGuard,
            ExecutionLoopGuard executionLoopGuard,
            Validator validator,
            TransactionTemplate transactionTemplate,
            JsonMapper jsonMapper,
            ObjectProvider<ToolExecutionHook> toolExecutionHookProvider,
            ObjectProvider<ApprovalExecutionHook> approvalExecutionHookProvider
    ) {
        this(
                runStubRepository,
                executionRepository,
                retryPolicyGuard,
                toolAuthorizationService,
                scopePolicyGuard,
                executionLoopGuard,
                validator,
                transactionTemplate,
                jsonMapper,
                toolExecutionHookProvider,
                approvalExecutionHookProvider,
                null,
                null,
                null);
    }

    @Autowired
    public ToolExecutionService(
            AiAgentRunStubRepository runStubRepository,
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
        this.runStubRepository = runStubRepository;
        this.executionRepository = executionRepository;
        this.retryPolicyGuard = retryPolicyGuard;
        this.toolAuthorizationService = toolAuthorizationService;
        this.scopePolicyGuard = scopePolicyGuard;
        this.executionLoopGuard = executionLoopGuard;
        this.validator = validator;
        this.transactionTemplate = transactionTemplate;
        this.jsonMapper = jsonMapper;
        this.toolExecutionHook = toolExecutionHookProvider.getIfAvailable();
        this.approvalExecutionHookProvider = approvalExecutionHookProvider;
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
        Optional<ToolExecutionHook.ToolRunBinding> activeBinding = resolveActiveBinding(companyId);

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
            ExecutionIds deniedIds = registerPendingExecution(
                    activeBinding.orElse(null),
                    companyId,
                    userId,
                    descriptor,
                    idempotencyKey,
                    sanitizedRequestJson,
                    AiToolExecution.VerificationStatus.NOT_REQUIRED
            );
            finalizeExecution(
                    deniedIds,
                    companyId,
                    descriptor.toolName(),
                    AiToolExecution.ExecutionStatus.DENIED,
                    0,
                    0,
                    null,
                    authDecision.reason(),
                    "FAILED"
            );
            return new ToolResult.Unauthorized<>(authDecision.reason(), deniedIds.executionId().toString());
        }

        ScopePolicyGuard.ScopeDecision scopeDecision =
                scopePolicyGuard.checkScope(tenant, descriptor.toolName(), descriptor.riskLevel().name());
        if (!scopeDecision.allowed()) {
            ExecutionIds blockedIds = registerPendingExecution(
                    activeBinding.orElse(null),
                    companyId,
                    userId,
                    descriptor,
                    idempotencyKey,
                    sanitizedRequestJson,
                    AiToolExecution.VerificationStatus.NOT_REQUIRED
            );
            finalizeExecution(
                    blockedIds,
                    companyId,
                    descriptor.toolName(),
                    AiToolExecution.ExecutionStatus.DENIED,
                    0,
                    0,
                    null,
                    scopeDecision.reason(),
                    "FAILED"
            );
            return new ToolResult.Error<>(
                    "SCOPE_DRIFT_BLOCKED",
                    scopeDecision.reason(),
                    blockedIds.executionId().toString()
            );
        }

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

        try {
            executionLoopGuard.beforeToolCall(descriptor.toolName(), sanitizedRequestJson);
        } catch (LoopGuardException loopEx) {
            ExecutionIds cancelledIds = registerPendingExecution(
                    activeBinding.orElse(null),
                    companyId,
                    userId,
                    descriptor,
                    idempotencyKey,
                    sanitizedRequestJson,
                    AiToolExecution.VerificationStatus.NOT_REQUIRED
            );
            finalizeExecution(
                    cancelledIds,
                    companyId,
                    descriptor.toolName(),
                    AiToolExecution.ExecutionStatus.CANCELLED,
                    0,
                    0,
                    null,
                    loopEx.getMessage(),
                    "FAILED"
            );
            throw loopEx;
        }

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
                    ExecutionIds conflictIds = registerPendingExecution(
                            activeBinding.orElse(null),
                            companyId,
                            userId,
                            descriptor,
                            idempotencyKey,
                            sanitizedRequestJson,
                            AiToolExecution.VerificationStatus.FAILED
                    );
                    finalizeExecution(
                            conflictIds,
                            companyId,
                            descriptor.toolName(),
                            AiToolExecution.ExecutionStatus.DENIED,
                            0,
                            0,
                            null,
                            conflictMsg,
                            "FAILED"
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

        // Short TX 1: bind/start run step + persist PENDING execution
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
                    outcome.retryCount(), latencyMs, toSafeJson(outcome.value()), null, "COMPLETED");
            return new ToolResult.Success<>(outcome.value(), execIdStr);

        } catch (CrmUnauthorizedException ex) {
            int latencyMs = elapsedMs(startNanos);
            finalizeExecution(
                    ids, companyId, descriptor.toolName(), AiToolExecution.ExecutionStatus.DENIED,
                    0, latencyMs, null, ex.getMessage(), "FAILED");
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
                    0, latencyMs, null, ex.getMessage(), "FAILED");
            return new ToolResult.RetryableError<>("CIRCUIT_OPEN", ex.getMessage(), true, execIdStr);

        } catch (ExhaustedTransientException ex) {
            int latencyMs = elapsedMs(startNanos);
            AiToolExecution.ExecutionStatus status = ex.isTimeout()
                    ? AiToolExecution.ExecutionStatus.TIMEOUT
                    : AiToolExecution.ExecutionStatus.FAILED;
            finalizeExecution(
                    ids, companyId, descriptor.toolName(), status,
                    ex.getRetryCount(), latencyMs, null, ex.getMessage(), "FAILED");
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
                    0, latencyMs, null, ex.getMessage(), "FAILED");
            return new ToolResult.Error<>(ex.getCode(), ex.getMessage(), execIdStr);

        } catch (RuntimeException ex) {
            int latencyMs = elapsedMs(startNanos);
            finalizeExecution(
                    ids, companyId, descriptor.toolName(), AiToolExecution.ExecutionStatus.FAILED,
                    0, latencyMs, null, "Unexpected tool failure", "FAILED");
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
        if (activeBinding != null && toolExecutionHook != null) {
            UUID stepId = toolExecutionHook.startToolStep(
                    activeBinding.runId(), companyId, descriptor.toolName(), sanitizedRequestJson);
            UUID executionId = transactionTemplate.execute(status -> {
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
                return executionRepository.save(exec).getId();
            });
            if (executionId == null) {
                throw new IllegalStateException("Failed to create tool execution record");
            }
            return new ExecutionIds(activeBinding.runId(), stepId, executionId, false);
        }

        ExecutionIds ids = transactionTemplate.execute(status -> {
            AiAgentRunStub runStub = runStubRepository.save(
                    new AiAgentRunStub(companyId, userId, "EXECUTING", descriptor.toolName()));
            AiToolExecution exec = executionRepository.save(new AiToolExecution(
                    companyId,
                    runStub.getId(),
                    descriptor.toolName(),
                    descriptor.riskLevel(),
                    AiToolExecution.ExecutionStatus.PENDING,
                    idempotencyKey,
                    sanitizedRequestJson,
                    initialVerification
            ));
            return new ExecutionIds(runStub.getId(), null, exec.getId(), true);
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
            String errorMessage,
            String standaloneRunState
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
            if (ids.standaloneStub()) {
                runStubRepository.findById(ids.runId()).ifPresent(run -> {
                    run.setState(standaloneRunState);
                    run.setCompletedAt(Instant.now());
                    runStubRepository.save(run);
                });
            }
        });

        if (!ids.standaloneStub() && toolExecutionHook != null && ids.stepId() != null) {
            toolExecutionHook.finishToolStep(
                    ids.runId(), ids.stepId(), companyId, toolName,
                    status, responseJson, errorMessage, latencyMs);
        }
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

    private record ExecutionIds(UUID runId, UUID stepId, UUID executionId, boolean standaloneStub) {}
}
