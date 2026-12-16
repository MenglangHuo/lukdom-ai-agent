package com.bronx.ai.agent.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.bronx.ai.agent.dto.EntityReferenceDto;
import com.bronx.ai.tools.enums.ToolRiskLevel;
import com.bronx.ai.tools.entity.AiToolExecution;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/**
 * Unit tests verifying {@link EntityReferenceExtractor} deep-link extraction, deduplication, and
 * status filtering.
 */
class EntityReferenceExtractorTest {

    private final EntityReferenceExtractor extractor =
            new EntityReferenceExtractor(JsonMapper.builder().build());

    @Test
    void extractsDeduplicatedDashboardReferencesFromSuccessfulExecutions() {
        UUID runId = UUID.randomUUID();
        AiToolExecution orderLookup =
                new AiToolExecution(
                        101L,
                        runId,
                        "getOrderById",
                        ToolRiskLevel.READ_ONLY,
                        AiToolExecution.ExecutionStatus.SUCCESS,
                        null,
                        "{}",
                        AiToolExecution.VerificationStatus.NOT_REQUIRED);
        orderLookup.setResponsePayload(
                "{\"id\":5001,\"orderNumber\":\"ORD-2026-5001\",\"customerId\":42,\"customerName\":\"Acme Ltd\"}");

        AiToolExecution duplicateCustomer =
                new AiToolExecution(
                        101L,
                        runId,
                        "getCustomerById",
                        ToolRiskLevel.READ_ONLY,
                        AiToolExecution.ExecutionStatus.SUCCESS,
                        null,
                        "{}",
                        AiToolExecution.VerificationStatus.NOT_REQUIRED);
        duplicateCustomer.setResponsePayload("{\"id\":42,\"name\":\"Acme Ltd\"}");

        AiToolExecution failedInvoice =
                new AiToolExecution(
                        101L,
                        runId,
                        "getInvoiceById",
                        ToolRiskLevel.READ_ONLY,
                        AiToolExecution.ExecutionStatus.FAILED,
                        null,
                        "{}",
                        AiToolExecution.VerificationStatus.NOT_REQUIRED);
        failedInvoice.setResponsePayload("{\"id\":999,\"invoiceNumber\":\"INV-999\"}");

        List<EntityReferenceDto> refs =
                extractor.extract(List.of(orderLookup, duplicateCustomer, failedInvoice));

        assertThat(refs)
                .extracting(EntityReferenceDto::dashboardPath)
                .containsExactlyInAnyOrder("/orders/5001", "/customers/42")
                .doesNotContain("/invoices/999");

        assertThat(refs)
                .filteredOn(ref -> "order".equals(ref.entityType()))
                .singleElement()
                .satisfies(ref -> assertThat(ref.label()).isEqualTo("ORD-2026-5001"));
    }

    @Test
    void prioritizesInvoiceAndPaymentInferenceOverOrderSubstring() {
        UUID runId = UUID.randomUUID();
        AiToolExecution createdInvoice =
                new AiToolExecution(
                        101L,
                        runId,
                        "createInvoiceFromOrder",
                        ToolRiskLevel.FINANCIAL_MUTATION,
                        AiToolExecution.ExecutionStatus.SUCCESS,
                        "idem-inv",
                        "{}",
                        AiToolExecution.VerificationStatus.VERIFIED);
        createdInvoice.setResponsePayload("{\"id\":88,\"invoiceNumber\":\"INV-88\"}");

        AiToolExecution createdPayment =
                new AiToolExecution(
                        101L,
                        runId,
                        "createPayment",
                        ToolRiskLevel.FINANCIAL_MUTATION,
                        AiToolExecution.ExecutionStatus.SUCCESS,
                        "idem-pay",
                        "{}",
                        AiToolExecution.VerificationStatus.VERIFIED);
        createdPayment.setResponsePayload("{\"id\":701,\"paymentNumber\":\"PAY-701\"}");

        List<EntityReferenceDto> refs = extractor.extract(List.of(createdInvoice, createdPayment));

        assertThat(refs)
                .extracting(EntityReferenceDto::dashboardPath)
                .containsExactlyInAnyOrder("/invoices/88", "/payments/701");
        assertThat(refs)
                .filteredOn(ref -> "payment".equals(ref.entityType()))
                .singleElement()
                .satisfies(ref -> assertThat(ref.label()).isEqualTo("PAY-701"));
    }

    @Test
    void filtersToEntitiesMentionedInAnswerDeduplicatesLabelsAndSkipsDashboardReports() {
        UUID runId = UUID.randomUUID();
        AiToolExecution dashboard =
                new AiToolExecution(
                        101L,
                        runId,
                        "getDashboardSummary",
                        ToolRiskLevel.READ_ONLY,
                        AiToolExecution.ExecutionStatus.SUCCESS,
                        null,
                        "{}",
                        AiToolExecution.VerificationStatus.NOT_REQUIRED);
        dashboard.setResponsePayload(
                "{\"topProducts\":[{\"productId\":10,\"productName\":\"SKU-8685-330ML-276C\"}]}");

        AiToolExecution searchOrders =
                new AiToolExecution(
                        101L,
                        runId,
                        "searchOrders",
                        ToolRiskLevel.READ_ONLY,
                        AiToolExecution.ExecutionStatus.SUCCESS,
                        null,
                        "{}",
                        AiToolExecution.VerificationStatus.NOT_REQUIRED);
        searchOrders.setResponsePayload(
                "{\"content\":["
                        + "{\"id\":11,\"orderNumber\":\"ORD-202612-00011\",\"items\":[{\"productId\":10,\"productName\":\"SKU-8685-330ML-276C\"},{\"productId\":11,\"productName\":\"SKU-8685-330ML-276C\"}]},"
                        + "{\"id\":7,\"orderNumber\":\"ORD-202611-00007\"},"
                        + "{\"id\":6,\"orderNumber\":\"ORD-202611-00006\"}"
                        + "]}");

        List<EntityReferenceDto> refs =
                extractor.extract(
                        List.of(dashboard, searchOrders),
                        "Total Orders Today: 1 (Order #ORD-202612-00011).");

        assertThat(refs)
                .extracting(EntityReferenceDto::label)
                .containsExactly("ORD-202612-00011");

        // Without answer filtering, duplicate SKU labels are collapsed and report tools are skipped
        List<EntityReferenceDto> unfiltered = extractor.extract(List.of(dashboard, searchOrders));
        assertThat(unfiltered)
                .filteredOn(r -> "SKU-8685-330ML-276C".equals(r.label()))
                .hasSize(1);
    }
}
