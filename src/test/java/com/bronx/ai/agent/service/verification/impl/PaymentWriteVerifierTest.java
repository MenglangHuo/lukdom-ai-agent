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

class PaymentWriteVerifierTest {

    private BronxCrmClient crmClient;
    private PaymentWriteVerifier verifier;
    private JsonMapper jsonMapper;

    @BeforeEach
    void setUp() {
        crmClient = mock(BronxCrmClient.class);
        jsonMapper = JsonMapper.builder().build();
        verifier = new PaymentWriteVerifier(crmClient, new CrmVerificationSupport(jsonMapper));
    }

    @Test
    void verifiesCreatedPaymentAmountAndInvoice() throws Exception {
        AiToolExecution execution =
                sampleExecution(
                        "{\"input\":{\"invoiceId\":88,\"amount\":250.00,\"paymentMethod\":\"BANK_TRANSFER\"}}",
                        "{\"id\":701,\"paymentNumber\":\"PAY-701\",\"amount\":250,\"status\":\"COMPLETED\"}");
        when(crmClient.get("/v1/payments/701"))
                .thenReturn(
                        jsonMapper.readTree(
                                "{\"id\":701,\"paymentNumber\":\"PAY-701\",\"company\":{\"id\":101},"
                                        + "\"invoice\":{\"id\":88},\"amount\":250.0,\"status\":\"COMPLETED\"}"));

        VerificationOutcome outcome = verifier.verify(101L, execution);

        assertThat(verifier.supports("createPayment")).isTrue();
        assertThat(outcome.verified()).isTrue();
        assertThat(outcome.verifiedResourceId()).isEqualTo("701");
        assertThat(outcome.evidenceJson()).contains("\"paymentId\":701").contains("\"invoiceId\":88");
    }

    @Test
    void failsWhenAmountOrInvoiceMismatchesOrPaymentFailed() throws Exception {
        AiToolExecution execution =
                sampleExecution(
                        "{\"invoiceId\":88,\"amount\":250.00}",
                        "{\"id\":701,\"status\":\"COMPLETED\"}");

        when(crmClient.get("/v1/payments/701"))
                .thenReturn(
                        jsonMapper.readTree(
                                "{\"id\":701,\"company\":{\"id\":101},\"invoice\":{\"id\":88},"
                                        + "\"amount\":100.00,\"status\":\"COMPLETED\"}"));
        VerificationOutcome amountMismatch = verifier.verify(101L, execution);
        assertThat(amountMismatch.verified()).isFalse();
        assertThat(amountMismatch.reason()).contains("amount mismatch");

        when(crmClient.get("/v1/payments/701"))
                .thenReturn(
                        jsonMapper.readTree(
                                "{\"id\":701,\"company\":{\"id\":101},\"invoice\":{\"id\":99},"
                                        + "\"amount\":250.00,\"status\":\"COMPLETED\"}"));
        VerificationOutcome invoiceMismatch = verifier.verify(101L, execution);
        assertThat(invoiceMismatch.verified()).isFalse();
        assertThat(invoiceMismatch.reason()).contains("invoice mismatch");

        when(crmClient.get("/v1/payments/701"))
                .thenReturn(
                        jsonMapper.readTree(
                                "{\"id\":701,\"company\":{\"id\":101},\"invoice\":{\"id\":88},"
                                        + "\"amount\":250.00,\"status\":\"FAILED\"}"));
        VerificationOutcome failedStatus = verifier.verify(101L, execution);
        assertThat(failedStatus.verified()).isFalse();
        assertThat(failedStatus.reason()).contains("non-active status");
    }

    private static AiToolExecution sampleExecution(String requestPayload, String responsePayload) {
        AiToolExecution execution =
                new AiToolExecution(
                        101L,
                        UUID.randomUUID(),
                        "createPayment",
                        ToolRiskLevel.FINANCIAL_MUTATION,
                        AiToolExecution.ExecutionStatus.SUCCESS,
                        "idem-pay",
                        requestPayload,
                        AiToolExecution.VerificationStatus.PENDING);
        execution.setResponsePayload(responsePayload);
        return execution;
    }
}
