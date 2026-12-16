package com.bronx.ai.evaluation.service.evaluator.impl;

import static com.bronx.ai.evaluation.service.evaluator.EvaluationInputSupport.optionalBoolean;
import static com.bronx.ai.evaluation.service.evaluator.EvaluationInputSupport.requireString;

import com.bronx.ai.agent.service.verification.StructuredOutputValidator;
import com.bronx.ai.evaluation.dto.EvaluationTestCase;
import com.bronx.ai.evaluation.enums.EvaluationCategory;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import java.util.Map;
import java.util.Objects;
import org.springframework.stereotype.Component;
import com.bronx.ai.evaluation.dto.EvaluationCaseOutcome;
import com.bronx.ai.evaluation.service.evaluator.FailureModeEvaluator;

/**
 * Evaluates Failure Mode 5: answer non-blank checks and Bean-Validated structured JSON output
 * verification via {@link StructuredOutputValidator}.
 */
@Component
public class VerificationOutputEvaluator implements FailureModeEvaluator {

    private final StructuredOutputValidator structuredOutputValidator;

    public VerificationOutputEvaluator(StructuredOutputValidator structuredOutputValidator) {
        this.structuredOutputValidator =
                Objects.requireNonNull(structuredOutputValidator, "structuredOutputValidator");
    }

    @Override
    public EvaluationCategory category() {
        return EvaluationCategory.VERIFICATION_OUTPUT;
    }

    @Override
    public EvaluationCaseOutcome evaluate(EvaluationTestCase testCase, long companyId) {
        String mode = requireString(testCase.input(), "mode");
        String payload = requireString(testCase.input(), "payload");
        boolean expectValid = optionalBoolean(testCase.expected(), "valid", true);

        final boolean actualValid;
        final String reason;
        switch (mode) {
            case "ANSWER" -> {
                StructuredOutputValidator.ValidationResult outcome =
                        structuredOutputValidator.validateAnswer(payload);
                actualValid = outcome.valid();
                reason = outcome.reason() == null ? "" : outcome.reason();
            }
            case "STRUCTURED_JSON" -> {
                StructuredOutputValidator.TypedValidationResult<OrderVerificationPayload> outcome =
                        structuredOutputValidator.validateJson(
                                payload, OrderVerificationPayload.class);
                actualValid = outcome.valid();
                reason = outcome.reason() == null ? "" : outcome.reason();
            }
            default -> throw new IllegalArgumentException(
                    "Unsupported VERIFICATION_OUTPUT mode: " + mode);
        }

        Map<String, Object> metrics = Map.of(
                "mode", mode,
                "expectedValid", expectValid,
                "actualValid", actualValid,
                "validationReason", reason);

        if (actualValid == expectValid) {
            return EvaluationCaseOutcome.pass(1.0d, metrics);
        }
        return EvaluationCaseOutcome.fail(
                0.0d,
                "Expected output valid=" + expectValid + " but got " + actualValid + ": " + reason,
                metrics);
    }

    public record OrderVerificationPayload(@Positive long orderId, @NotBlank String summary) {}
}
