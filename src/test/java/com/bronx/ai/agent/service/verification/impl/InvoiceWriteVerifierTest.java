package com.bronx.ai.agent.service.verification.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.bronx.ai.agent.dto.VerificationOutcome;
import com.bronx.ai.agent.service.verification.CrmVerificationSupport;
import com.bronx.ai.tools.enums.ToolRiskLevel;
import com.bronx.ai.tools.entity.AiToolExecution;
import com.bronx.ai.tools.client.BronxCrmClient;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class InvoiceWriteVerifierTest {

    private BronxCrmClient crmClient;
    private InvoiceWriteVerifier verifier;
    private JsonMapper jsonMapper;

    @BeforeEach
    void setUp() {
        crmClient = mock(BronxCrmClient.class);
        jsonMapper = JsonMapper.builder().build();
        verifier = new InvoiceWriteVerifier(crmClient, new CrmVerificationSupport(jsonMapper));
    }

    @Test
    void verifiesCreatedInvoiceLinkedToOrder() throws Exception {
        AiToolExecution execution =
                sampleExecution(
                        "createInvoiceFromOrder",
                        "{\"input\":{\"orderId\":5001,\"orderNumber\":\"ORD-5001\"}}",
                        "{\"id\":88,\"invoiceNumber\":\"INV-88\",\"order\":{\"id\":5001},\"status\":\"UNPAID\"}");
        when(crmClient.get("/v1/invoices/88"))
                .thenReturn(
                        jsonMapper.readTree(
                                "{\"id\":88,\"invoiceNumber\":\"INV-88\",\"company\":{\"id\":101},"
                                        + "\"order\":{\"id\":5001},\"status\":\"UNPAID\",\"deleted\":false}"));

        VerificationOutcome outcome = verifier.verify(101L, execution);

        assertThat(verifier.supports("createInvoiceFromOrder")).isTrue();
        assertThat(outcome.verified()).isTrue();
        assertThat(outcome.verifiedResourceId()).isEqualTo("88");
        assertThat(outcome.evidenceJson()).contains("\"invoiceId\":88").contains("\"orderId\":5001");
    }

    @Test
    void verifiesVoidedInvoiceRequiresVoidStatus() throws Exception {
        AiToolExecution execution =
                sampleExecution(
                        "voidInvoice",
                        "{\"input\":{\"invoiceId\":88,\"reason\":\"Duplicate invoice\"}}",
                        "{\"id\":88,\"invoiceNumber\":\"INV-88\",\"status\":\"VOID\"}");

        when(crmClient.get("/v1/invoices/88"))
                .thenReturn(
                        jsonMapper.readTree(
                                "{\"id\":88,\"invoiceNumber\":\"INV-88\",\"company\":{\"id\":101},\"status\":\"VOID\"}"));
        assertThat(verifier.verify(101L, execution).verified()).isTrue();

        when(crmClient.get("/v1/invoices/88"))
                .thenReturn(
                        jsonMapper.readTree(
                                "{\"id\":88,\"invoiceNumber\":\"INV-88\",\"company\":{\"id\":101},\"status\":\"UNPAID\"}"));
        VerificationOutcome failed = verifier.verify(101L, execution);
        assertThat(failed.verified()).isFalse();
        assertThat(failed.reason()).contains("expected VOID");
    }

    @Test
    void failsWhenCreatedInvoiceLinkedToWrongOrder() throws Exception {
        AiToolExecution execution =
                sampleExecution(
                        "createInvoiceFromOrder",
                        "{\"orderId\":5001}",
                        "{\"id\":88,\"invoiceNumber\":\"INV-88\",\"status\":\"UNPAID\"}");
        when(crmClient.get("/v1/invoices/88"))
                .thenReturn(
                        jsonMapper.readTree(
                                "{\"id\":88,\"company\":{\"id\":101},\"order\":{\"id\":9999},\"status\":\"UNPAID\"}"));

        VerificationOutcome outcome = verifier.verify(101L, execution);

        assertThat(outcome.verified()).isFalse();
        assertThat(outcome.reason()).contains("order mismatch");
    }

    private static AiToolExecution sampleExecution(
            String toolName, String requestPayload, String responsePayload) {
        AiToolExecution execution =
                new AiToolExecution(
                        101L,
                        UUID.randomUUID(),
                        toolName,
                        ToolRiskLevel.FINANCIAL_MUTATION,
                        AiToolExecution.ExecutionStatus.SUCCESS,
                        "idem-inv",
                        requestPayload,
                        AiToolExecution.VerificationStatus.PENDING);
        execution.setResponsePayload(responsePayload);
        return execution;
    }
}
