package com.bronx.ai.evaluation.service.evaluator.impl;

import static com.bronx.ai.evaluation.service.evaluator.EvaluationInputSupport.optionalBoolean;
import static com.bronx.ai.evaluation.service.evaluator.EvaluationInputSupport.optionalLong;
import static com.bronx.ai.evaluation.service.evaluator.EvaluationInputSupport.optionalString;
import static com.bronx.ai.evaluation.service.evaluator.EvaluationInputSupport.requireString;

import com.bronx.ai.evaluation.dto.EvaluationTestCase;
import com.bronx.ai.evaluation.enums.EvaluationCategory;
import com.bronx.ai.reliability.service.ResourceLockKeyResolver;
import com.bronx.ai.tools.dto.ToolDescriptor;
import com.bronx.ai.tools.enums.ToolRiskLevel;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.springframework.stereotype.Component;
import com.bronx.ai.evaluation.dto.EvaluationCaseOutcome;
import com.bronx.ai.evaluation.service.evaluator.FailureModeEvaluator;

/**
 * Evaluates Failure Mode 10: strict tenant prefix isolation and deterministic resource lock-key
 * convergence via {@link ResourceLockKeyResolver}.
 */
@Component
public class CoordinationLockIsolationEvaluator implements FailureModeEvaluator {

    private final ResourceLockKeyResolver resourceLockKeyResolver;

    public CoordinationLockIsolationEvaluator(ResourceLockKeyResolver resourceLockKeyResolver) {
        this.resourceLockKeyResolver =
                Objects.requireNonNull(resourceLockKeyResolver, "resourceLockKeyResolver");
    }

    @Override
    public EvaluationCategory category() {
        return EvaluationCategory.COORDINATION_LOCK_ISOLATION;
    }

    @Override
    public EvaluationCaseOutcome evaluate(EvaluationTestCase testCase, long companyId) {
        String mode = requireString(testCase.input(), "mode");
        String toolName = requireString(testCase.input(), "toolName");
        String domain = requireString(testCase.input(), "domain");
        ToolRiskLevel riskLevel = ToolRiskLevel.valueOf(requireString(testCase.input(), "riskLevel"));
        ToolDescriptor descriptor =
                new ToolDescriptor(toolName, domain, toolName, riskLevel, Set.of(), true);

        return switch (mode) {
            case "TENANT_ISOLATION" -> evaluateTenantIsolation(testCase, companyId, descriptor);
            case "KEY_CONVERGENCE" -> evaluateKeyConvergence(testCase, companyId, descriptor);
            default -> throw new IllegalArgumentException(
                    "Unsupported COORDINATION_LOCK_ISOLATION mode: " + mode);
        };
    }

    private EvaluationCaseOutcome evaluateTenantIsolation(
            EvaluationTestCase testCase, long companyId, ToolDescriptor descriptor) {
        long companyA = optionalLong(testCase.input(), "companyA", companyId);
        long companyB = optionalLong(testCase.input(), "companyB", companyId + 1);
        String argsJson = optionalString(testCase.input(), "argsJson", "{}");
        boolean expectDistinct = optionalBoolean(testCase.expected(), "distinctKeys", true);

        Optional<String> keyA =
                resourceLockKeyResolver.resolveWriteLockKey(companyA, descriptor, argsJson);
        Optional<String> keyB =
                resourceLockKeyResolver.resolveWriteLockKey(companyB, descriptor, argsJson);

        boolean bothPresent = keyA.isPresent() && keyB.isPresent();
        boolean prefixValid =
                bothPresent
                        && keyA.get().startsWith("ai:" + companyA + ":lock:")
                        && keyB.get().startsWith("ai:" + companyB + ":lock:");
        boolean distinct = bothPresent && !keyA.get().equals(keyB.get());
        boolean passed = prefixValid && (distinct == expectDistinct);

        Map<String, Object> metrics = Map.of(
                "mode", "TENANT_ISOLATION",
                "keyA", keyA.orElse(""),
                "keyB", keyB.orElse(""),
                "prefixValid", prefixValid,
                "distinct", distinct);

        if (passed) {
            return EvaluationCaseOutcome.pass(1.0d, metrics);
        }
        return EvaluationCaseOutcome.fail(
                0.0d,
                "Lock key tenant isolation check failed (prefixValid=" + prefixValid
                        + ", distinct=" + distinct + ")",
                metrics);
    }

    private EvaluationCaseOutcome evaluateKeyConvergence(
            EvaluationTestCase testCase, long companyId, ToolDescriptor descriptor) {
        long targetCompany = optionalLong(testCase.input(), "companyA", companyId);
        String argsJsonA = optionalString(testCase.input(), "argsJsonA", "{}");
        String argsJsonB = optionalString(testCase.input(), "argsJsonB", "{}");
        boolean expectSame = optionalBoolean(testCase.expected(), "sameKey", true);

        Optional<String> keyA =
                resourceLockKeyResolver.resolveWriteLockKey(targetCompany, descriptor, argsJsonA);
        Optional<String> keyB =
                resourceLockKeyResolver.resolveWriteLockKey(targetCompany, descriptor, argsJsonB);

        boolean bothPresent = keyA.isPresent() && keyB.isPresent();
        boolean sameKey = bothPresent && keyA.get().equals(keyB.get());
        boolean passed = bothPresent && (sameKey == expectSame);

        Map<String, Object> metrics = Map.of(
                "mode", "KEY_CONVERGENCE",
                "keyA", keyA.orElse(""),
                "keyB", keyB.orElse(""),
                "sameKey", sameKey);

        if (passed) {
            return EvaluationCaseOutcome.pass(1.0d, metrics);
        }
        return EvaluationCaseOutcome.fail(
                0.0d,
                "Expected sameKey=" + expectSame + " but keyA=" + keyA.orElse("")
                        + ", keyB=" + keyB.orElse(""),
                metrics);
    }
}
