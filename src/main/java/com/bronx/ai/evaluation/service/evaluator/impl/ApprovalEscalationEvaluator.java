package com.bronx.ai.evaluation.service.evaluator.impl;

import static com.bronx.ai.evaluation.service.evaluator.EvaluationInputSupport.optionalBoolean;
import static com.bronx.ai.evaluation.service.evaluator.EvaluationInputSupport.optionalDouble;
import static com.bronx.ai.evaluation.service.evaluator.EvaluationInputSupport.optionalString;
import static com.bronx.ai.evaluation.service.evaluator.EvaluationInputSupport.requireString;

import com.bronx.ai.approval.service.RiskEscalationService;
import com.bronx.ai.evaluation.dto.EvaluationTestCase;
import com.bronx.ai.evaluation.enums.EvaluationCategory;
import com.bronx.ai.tools.dto.ToolDescriptor;
import com.bronx.ai.tools.enums.ToolRiskLevel;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.stereotype.Component;
import com.bronx.ai.evaluation.dto.EvaluationCaseOutcome;
import com.bronx.ai.evaluation.service.evaluator.FailureModeEvaluator;

/**
 * Evaluates Failure Mode 9: deterministic human-in-the-loop escalation accuracy via
 * {@link RiskEscalationService}.
 */
@Component
public class ApprovalEscalationEvaluator implements FailureModeEvaluator {

    private final RiskEscalationService riskEscalationService;

    public ApprovalEscalationEvaluator(RiskEscalationService riskEscalationService) {
        this.riskEscalationService =
                Objects.requireNonNull(riskEscalationService, "riskEscalationService");
    }

    @Override
    public EvaluationCategory category() {
        return EvaluationCategory.APPROVAL_ESCALATION;
    }

    @Override
    public EvaluationCaseOutcome evaluate(EvaluationTestCase testCase, long companyId) {
        String toolName = requireString(testCase.input(), "toolName");
        String domain = requireString(testCase.input(), "domain");
        ToolRiskLevel riskLevel = ToolRiskLevel.valueOf(requireString(testCase.input(), "riskLevel"));
        String argsJson = optionalString(testCase.input(), "argsJson", "{}");
        Double confidenceScore =
                testCase.input().containsKey("confidenceScore")
                        ? optionalDouble(testCase.input(), "confidenceScore", 1.0d)
                        : null;
        boolean expectApproval =
                optionalBoolean(testCase.expected(), "requiresApproval", true);

        ToolDescriptor descriptor =
                new ToolDescriptor(
                        toolName,
                        domain,
                        toolName,
                        riskLevel,
                        Set.of(),
                        riskLevel != ToolRiskLevel.READ_ONLY);

        RiskEscalationService.RiskAssessment assessment =
                riskEscalationService.assess(descriptor, argsJson, confidenceScore);

        boolean matched = assessment.requiresApproval() == expectApproval;
        Map<String, Object> metrics = Map.of(
                "toolName", toolName,
                "riskLevel", riskLevel.name(),
                "expectedRequiresApproval", expectApproval,
                "actualRequiresApproval", assessment.requiresApproval(),
                "riskScore", assessment.riskScore(),
                "reasons", assessment.reasons());

        if (matched) {
            return EvaluationCaseOutcome.pass(1.0d, metrics);
        }
        return EvaluationCaseOutcome.fail(
                0.0d,
                "Expected requiresApproval=" + expectApproval + " but got "
                        + assessment.requiresApproval() + " (riskScore=" + assessment.riskScore() + ")",
                metrics);
    }
}
