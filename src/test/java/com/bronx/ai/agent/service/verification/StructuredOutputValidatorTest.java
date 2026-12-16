package com.bronx.ai.agent.service.verification;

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

    @Test
    void formatsMultiDocCitationClustersLatexAndWrapperFencesCleanly() {
        java.util.UUID docId = java.util.UUID.fromString("307a50c1-8ade-4271-ba51-207b9c5b37bb");
        com.bronx.ai.context.service.ContextBuilder.Citation citation =
                new com.bronx.ai.context.service.ContextBuilder.Citation(
                        docId,
                        java.util.UUID.randomUUID(),
                        "00-CRM-Master-Company-Policy-Playbook.pdf",
                        21,
                        0.92);

        String raw =
                """
                ```markdown
                No, a DRAFT order cannot be returned [doc:307a50c1-8ade-4271-ba51-207b9c5b37bb#chunkIndex=21, doc:307a50c1-8ade-4271-ba51-207b9c5b37bb#chunkIndex=22].
                Reserve rule [doc:307a50c1-8ade-4271-ba51-207b9c5b37bb#chunkIndex=8, #chunkIndex=21].
                Check: $$\\text{Available} = \\text{Physical} - \\text{Reserved}$$
                ```
                """;

        String formatted = validator.formatFinalAnswer(raw, java.util.List.of(citation));

        assertThat(formatted)
                .doesNotContain("307a50c1")
                .doesNotContain("chunkIndex=")
                .doesNotContain("```markdown")
                .doesNotContain("$$")
                .contains("*(CRM Master Company Policy Playbook §22–23)*.")
                .contains("*(CRM Master Company Policy Playbook §9, §22)*.")
                .contains("`Available = Physical - Reserved`");
    }

    @Test
    void preservesKhmerPunctuationAndUntranslatedEnglishTermsInCitations() {
        java.util.UUID docId = java.util.UUID.fromString("307a50c1-8ade-4271-ba51-207b9c5b37bb");
        com.bronx.ai.context.service.ContextBuilder.Citation citation =
                new com.bronx.ai.context.service.ContextBuilder.Citation(
                        docId,
                        java.util.UUID.randomUUID(),
                        "01-គោលការណ៍-Credit-Limit.docx",
                        0,
                        0.89);

        String raw =
                "អតិថិជនអាចប្រើ `SKU-100` ជាមួយ status `PENDING` ។ [doc:307a50c1-8ade-4271-ba51-207b9c5b37bb#chunkIndex=0]";
        String formatted = validator.formatFinalAnswer(raw, java.util.List.of(citation));

        assertThat(formatted)
                .contains("`SKU-100`")
                .contains("`PENDING`")
                .contains("។")
                .contains("*(គោលការណ៍ Credit Limit §1)*");
    }

    record SampleOrderSummary(@Min(1) long orderId, @NotBlank String status) {}
}
