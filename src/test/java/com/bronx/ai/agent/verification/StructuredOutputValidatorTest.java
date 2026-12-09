package com.bronx.ai.agent.verification;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class StructuredOutputValidatorTest {

    private StructuredOutputValidator validator;

    @BeforeEach
    void setUp() {
        Validator jakartaValidator = Validation.buildDefaultValidatorFactory().getValidator();
        validator = new StructuredOutputValidator(JsonMapper.builder().build(), jakartaValidator);
    }

    @Test
    void rejectsNullOrBlankAssistantAnswer() {
        assertThat(validator.validateAnswer(null).valid()).isFalse();
        assertThat(validator.validateAnswer("   \n  ").valid()).isFalse();
    }

    @Test
    void acceptsValidAssistantAnswer() {
        assertThat(validator.validateAnswer("Order #9001 was created as DRAFT.").valid()).isTrue();
    }

    @Test
    void validatesAndDeserializesTypedJson() {
        StructuredOutputValidator.TypedValidationResult<SampleOrderSummary> result =
                validator.validateJson(
                        "{\"orderId\":9001,\"status\":\"DRAFT\"}", SampleOrderSummary.class);

        assertThat(result.valid()).isTrue();
        assertThat(result.value()).isEqualTo(new SampleOrderSummary(9001L, "DRAFT"));
    }

    @Test
    void rejectsMalformedJsonAndBeanValidationViolations() {
        StructuredOutputValidator.TypedValidationResult<SampleOrderSummary> malformed =
                validator.validateJson("{bad json", SampleOrderSummary.class);
        assertThat(malformed.valid()).isFalse();
        assertThat(malformed.reason()).contains("Invalid JSON");

        StructuredOutputValidator.TypedValidationResult<SampleOrderSummary> invalid =
                validator.validateJson(
                        "{\"orderId\":0,\"status\":\"\"}", SampleOrderSummary.class);
        assertThat(invalid.valid()).isFalse();
        assertThat(invalid.reason()).contains("Bean validation failed");
    }

    record SampleOrderSummary(@Min(1) long orderId, @NotBlank String status) {}
}
