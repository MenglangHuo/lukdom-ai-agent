package com.bronx.ai.agent.verification;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Validates final assistant answers and structured JSON outputs against Bean Validation rules.
 */
@Component
public class StructuredOutputValidator {

    private final JsonMapper jsonMapper;
    private final Validator validator;

    public StructuredOutputValidator(JsonMapper jsonMapper, Validator validator) {
        this.jsonMapper = Objects.requireNonNull(jsonMapper, "jsonMapper");
        this.validator = Objects.requireNonNull(validator, "validator");
    }

    public ValidationResult validateAnswer(String answer) {
        if (answer == null || answer.isBlank()) {
            return ValidationResult.invalid("Final assistant answer must not be blank");
        }
        return ValidationResult.ok();
    }

    public <T> TypedValidationResult<T> validateJson(String json, Class<T> targetType) {
        Objects.requireNonNull(targetType, "targetType");
        if (json == null || json.isBlank()) {
            return TypedValidationResult.invalid("Structured JSON payload must not be blank");
        }
        final T parsed;
        try {
            parsed = jsonMapper.readValue(json, targetType);
        } catch (JacksonException ex) {
            return TypedValidationResult.invalid(
                    "Invalid JSON for " + targetType.getSimpleName() + ": " + ex.getMessage());
        }
        if (parsed == null) {
            return TypedValidationResult.invalid(
                    "Parsed JSON object was null for " + targetType.getSimpleName());
        }
        Set<ConstraintViolation<T>> violations = validator.validate(parsed);
        if (!violations.isEmpty()) {
            String detail = violations.stream()
                    .map(v -> v.getPropertyPath() + " " + v.getMessage())
                    .sorted()
                    .collect(Collectors.joining("; "));
            return TypedValidationResult.invalid("Bean validation failed: " + detail);
        }
        return TypedValidationResult.ok(parsed);
    }

    public record ValidationResult(boolean valid, String reason) {
        public static ValidationResult ok() {
            return new ValidationResult(true, null);
        }

        public static ValidationResult invalid(String reason) {
            return new ValidationResult(false, reason);
        }
    }

    public record TypedValidationResult<T>(boolean valid, T value, String reason) {
        public static <T> TypedValidationResult<T> ok(T value) {
            return new TypedValidationResult<>(true, value, null);
        }

        public static <T> TypedValidationResult<T> invalid(String reason) {
            return new TypedValidationResult<>(false, null, reason);
        }
    }
}
