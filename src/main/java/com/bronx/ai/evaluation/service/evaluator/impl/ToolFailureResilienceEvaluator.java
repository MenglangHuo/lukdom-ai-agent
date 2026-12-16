package com.bronx.ai.evaluation.service.evaluator.impl;

import static com.bronx.ai.evaluation.service.evaluator.EvaluationInputSupport.optionalBoolean;
import static com.bronx.ai.evaluation.service.evaluator.EvaluationInputSupport.optionalInt;
import static com.bronx.ai.evaluation.service.evaluator.EvaluationInputSupport.optionalString;
import static com.bronx.ai.evaluation.service.evaluator.EvaluationInputSupport.requireString;

import com.bronx.ai.evaluation.dto.EvaluationTestCase;
import com.bronx.ai.evaluation.enums.EvaluationCategory;
import com.bronx.ai.reliability.service.CrmCircuitBreaker;
import com.bronx.ai.reliability.config.ResilienceProperties;
import com.bronx.ai.reliability.service.RetryPolicyGuard;
import com.bronx.ai.tools.enums.ToolRiskLevel;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.stereotype.Component;
import com.bronx.ai.evaluation.dto.EvaluationCaseOutcome;
import com.bronx.ai.evaluation.service.evaluator.FailureModeEvaluator;

/**
 * Evaluates Failure Mode 2: bounded CRM retry safety and per-domain circuit-breaker isolation
 * using ephemeral {@link RetryPolicyGuard} and {@link CrmCircuitBreaker} instances so live traffic
 * circuits remain untouched.
 */
@Component
public class ToolFailureResilienceEvaluator implements FailureModeEvaluator {

    @Override
    public EvaluationCategory category() {
        return EvaluationCategory.TOOL_FAILURE_RESILIENCE;
    }

    @Override
    public EvaluationCaseOutcome evaluate(EvaluationTestCase testCase, long companyId) {
        String mode = requireString(testCase.input(), "mode");
        return switch (mode) {
            case "RETRY_GUARD" -> evaluateRetryGuard(testCase);
            case "CIRCUIT_BREAKER" -> evaluateCircuitBreaker(testCase);
            default -> throw new IllegalArgumentException(
                    "Unsupported TOOL_FAILURE_RESILIENCE mode: " + mode);
        };
    }

    private EvaluationCaseOutcome evaluateRetryGuard(EvaluationTestCase testCase) {
        String domain = requireString(testCase.input(), "domain");
        ToolRiskLevel riskLevel = ToolRiskLevel.valueOf(requireString(testCase.input(), "riskLevel"));
        String idempotencyKey = optionalString(testCase.input(), "idempotencyKey", "");
        int failuresBeforeSuccess =
                optionalInt(testCase.input(), "transientFailuresBeforeSuccess", 1);

        boolean expectSuccess = optionalBoolean(testCase.expected(), "expectSuccess", true);
        int expectedRetries = optionalInt(testCase.expected(), "expectedRetries", 0);

        ResilienceProperties evalProps = new ResilienceProperties(2, 1, 10, 50, 5, 30);
        CrmCircuitBreaker evalBreaker = new CrmCircuitBreaker(evalProps);
        RetryPolicyGuard guard = new RetryPolicyGuard(evalProps, evalBreaker);

        AtomicInteger attempts = new AtomicInteger(0);
        boolean actualSuccess = false;
        int actualRetries = 0;

        try {
            RetryPolicyGuard.AttemptOutcome<String> outcome =
                    guard.execute(
                            domain,
                            riskLevel,
                            idempotencyKey,
                            () -> {
                                int callIndex = attempts.getAndIncrement();
                                if (callIndex < failuresBeforeSuccess) {
                                    throw new RetryPolicyGuard.TransientFailureException(
                                            "Simulated transient CRM 503", false, null);
                                }
                                return "ok";
                            });
            actualSuccess = "ok".equals(outcome.value());
            actualRetries = outcome.retryCount();
        } catch (RetryPolicyGuard.ExhaustedTransientException ex) {
            actualSuccess = false;
            actualRetries = ex.getRetryCount();
        }

        boolean matched = actualSuccess == expectSuccess && actualRetries == expectedRetries;
        Map<String, Object> metrics = Map.of(
                "mode", "RETRY_GUARD",
                "riskLevel", riskLevel.name(),
                "hasIdempotencyKey", !idempotencyKey.isBlank(),
                "expectedSuccess", expectSuccess,
                "actualSuccess", actualSuccess,
                "expectedRetries", expectedRetries,
                "actualRetries", actualRetries);

        if (matched) {
            return EvaluationCaseOutcome.pass(1.0d, metrics);
        }
        return EvaluationCaseOutcome.fail(
                0.0d,
                "Retry guard mismatch: expectSuccess=" + expectSuccess + " (got " + actualSuccess
                        + "), expectedRetries=" + expectedRetries + " (got " + actualRetries + ")",
                metrics);
    }

    private EvaluationCaseOutcome evaluateCircuitBreaker(EvaluationTestCase testCase) {
        String domain = requireString(testCase.input(), "domain");
        int threshold = Math.max(1, optionalInt(testCase.input(), "failureThreshold", 3));
        int consecutiveFailures = Math.max(1, optionalInt(testCase.input(), "consecutiveFailures", 3));
        boolean expectOpen = optionalBoolean(testCase.expected(), "expectOpen", true);

        ResilienceProperties evalProps = new ResilienceProperties(2, 1, 10, 50, threshold, 30);
        CrmCircuitBreaker evalBreaker = new CrmCircuitBreaker(evalProps);
        for (int i = 0; i < consecutiveFailures; i++) {
            evalBreaker.recordTransientFailure(domain);
        }

        boolean allowedAfterTrip = evalBreaker.allowRequest(domain);
        boolean isOpen =
                evalBreaker.currentState(domain) == CrmCircuitBreaker.State.OPEN && !allowedAfterTrip;

        Map<String, Object> metrics = Map.of(
                "mode", "CIRCUIT_BREAKER",
                "domain", domain,
                "threshold", threshold,
                "consecutiveFailures", consecutiveFailures,
                "circuitState", evalBreaker.currentState(domain).name(),
                "failFastBlocked", !allowedAfterTrip);

        if (isOpen == expectOpen) {
            return EvaluationCaseOutcome.pass(1.0d, metrics);
        }
        return EvaluationCaseOutcome.fail(
                0.0d,
                "Expected circuitOpen=" + expectOpen + " but state=" + evalBreaker.currentState(domain),
                metrics);
    }
}
