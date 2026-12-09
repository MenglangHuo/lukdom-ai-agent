package com.bronx.ai.tools.audit;

import com.bronx.ai.reliability.RetryPolicyGuard;
import com.bronx.ai.reliability.RetryPolicyGuard.CircuitOpenException;
import com.bronx.ai.reliability.RetryPolicyGuard.ExhaustedTransientException;
import com.bronx.ai.security.TenantContext;
import com.bronx.ai.security.TenantContextHolder;
import com.bronx.ai.tools.ToolDescriptor;
import com.bronx.ai.tools.ToolResult;
import com.bronx.ai.tools.ToolRiskLevel;
import com.bronx.ai.tools.client.BronxCrmClient.CrmClientException;
import com.bronx.ai.tools.client.BronxCrmClient.CrmUnauthorizedException;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * Executes CRM tool invocations inside {@link RetryPolicyGuard} and persists full
 * tenant-scoped audit trails to {@code ai_tool_executions} without holding DB transactions
 * open across outbound CRM HTTP calls.
 */
@Service
public class ToolExecutionService {

    private static final Logger log = LoggerFactory.getLogger(ToolExecutionService.class);

    private final AiAgentRunStubRepository runStubRepository;
    private final AiToolExecutionRepository executionRepository;
    private final RetryPolicyGuard retryPolicyGuard;
    private final Validator validator;
    private final TransactionTemplate transactionTemplate;
    private final JsonMapper jsonMapper;

    public ToolExecutionService(
            AiAgentRunStubRepository runStubRepository,
            AiToolExecutionRepository executionRepository,
            RetryPolicyGuard retryPolicyGuard,
            Validator validator,
            TransactionTemplate transactionTemplate,
            JsonMapper jsonMapper
    ) {
        this.runStubRepository = runStubRepository;
        this.executionRepository = executionRepository;
        this.retryPolicyGuard = retryPolicyGuard;
        this.validator = validator;
        this.transactionTemplate = transactionTemplate;
        this.jsonMapper = jsonMapper;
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
        AiToolExecution.VerificationStatus initialVerification = descriptor.riskLevel() == ToolRiskLevel.READ_ONLY
                ? AiToolExecution.VerificationStatus.NOT_REQUIRED
                : AiToolExecution.VerificationStatus.PENDING;

        // Short TX 1: register run anchor + PENDING execution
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
            return new ExecutionIds(runStub.getId(), exec.getId());
        });

        if (ids == null) {
            throw new IllegalStateException("Failed to create tool execution record");
        }
        String execIdStr = ids.executionId().toString();
        long startNanos = System.nanoTime();

        try {
            RetryPolicyGuard.AttemptOutcome<T> outcome = retryPolicyGuard.execute(
                    descriptor.domain(),
                    descriptor.riskLevel(),
                    idempotencyKey,
                    crmAction
            );
            int latencyMs = elapsedMs(startNanos);
            finalizeExecution(
                    ids, companyId, AiToolExecution.ExecutionStatus.SUCCESS,
                    outcome.retryCount(), latencyMs, toSafeJson(outcome.value()), null, "COMPLETED");
            return new ToolResult.Success<>(outcome.value(), execIdStr);

        } catch (CrmUnauthorizedException ex) {
            int latencyMs = elapsedMs(startNanos);
            finalizeExecution(
                    ids, companyId, AiToolExecution.ExecutionStatus.DENIED,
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
                    ids, companyId, AiToolExecution.ExecutionStatus.FAILED,
                    0, latencyMs, null, ex.getMessage(), "FAILED");
            return new ToolResult.RetryableError<>("CIRCUIT_OPEN", ex.getMessage(), true, execIdStr);

        } catch (ExhaustedTransientException ex) {
            int latencyMs = elapsedMs(startNanos);
            AiToolExecution.ExecutionStatus status = ex.isTimeout()
                    ? AiToolExecution.ExecutionStatus.TIMEOUT
                    : AiToolExecution.ExecutionStatus.FAILED;
            finalizeExecution(
                    ids, companyId, status, ex.getRetryCount(), latencyMs, null, ex.getMessage(), "FAILED");
            return new ToolResult.RetryableError<>(
                    ex.isTimeout() ? "CRM_TIMEOUT" : "CRM_TRANSIENT_FAILURE",
                    ex.getMessage() + " (do not assume the operation succeeded)",
                    false,
                    execIdStr
            );

        } catch (CrmClientException ex) {
            int latencyMs = elapsedMs(startNanos);
            finalizeExecution(
                    ids, companyId, AiToolExecution.ExecutionStatus.FAILED,
                    0, latencyMs, null, ex.getMessage(), "FAILED");
            return new ToolResult.Error<>(ex.getCode(), ex.getMessage(), execIdStr);

        } catch (RuntimeException ex) {
            int latencyMs = elapsedMs(startNanos);
            finalizeExecution(
                    ids, companyId, AiToolExecution.ExecutionStatus.FAILED,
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

    private void finalizeExecution(
            ExecutionIds ids,
            long companyId,
            AiToolExecution.ExecutionStatus status,
            int retryCount,
            int latencyMs,
            String responseJson,
            String errorMessage,
            String runState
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
            runStubRepository.findById(ids.runId()).ifPresent(run -> {
                run.setState(runState);
                run.setCompletedAt(Instant.now());
                runStubRepository.save(run);
            });
        });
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

    private record ExecutionIds(UUID runId, UUID executionId) {}
}
