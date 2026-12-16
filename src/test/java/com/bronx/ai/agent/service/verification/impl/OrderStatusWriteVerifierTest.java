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

class OrderStatusWriteVerifierTest {

    private BronxCrmClient crmClient;
    private OrderStatusWriteVerifier verifier;
    private JsonMapper jsonMapper;

    @BeforeEach
    void setUp() {
        crmClient = mock(BronxCrmClient.class);
        jsonMapper = JsonMapper.builder().build();
        verifier = new OrderStatusWriteVerifier(crmClient, new CrmVerificationSupport(jsonMapper));
    }

    @Test
    void verifiesUpdatedOrderStatusFromNestedApprovalPayload() throws Exception {
        AiToolExecution execution =
                sampleExecution(
                        "{\"input\":{\"orderId\":5001,\"status\":\"POSTED\",\"paymentStatus\":\"PAID\"}}",
                        "{\"id\":5001,\"orderNumber\":\"ORD-5001\",\"status\":\"POSTED\",\"paymentStatus\":\"PAID\"}");
        when(crmClient.get("/v1/orders/5001"))
                .thenReturn(
                        jsonMapper.readTree(
                                "{\"id\":5001,\"orderNumber\":\"ORD-5001\",\"companyId\":101,"
                                        + "\"status\":\"POSTED\",\"paymentStatus\":\"PAID\",\"deleted\":false}"));

        VerificationOutcome outcome = verifier.verify(101L, execution);

        assertThat(verifier.supports("updateOrderStatus")).isTrue();
        assertThat(outcome.verified()).isTrue();
        assertThat(outcome.verifiedResourceId()).isEqualTo("5001");
        assertThat(outcome.evidenceJson()).contains("\"status\":\"POSTED\"").contains("\"paymentStatus\":\"PAID\"");
    }

    @Test
    void failsWhenPersistedStatusDoesNotMatchRequestedStatus() throws Exception {
        AiToolExecution execution =
                sampleExecution(
                        "{\"orderId\":5001,\"status\":\"POSTED\"}",
                        "{\"id\":5001,\"status\":\"POSTED\"}");
        when(crmClient.get("/v1/orders/5001"))
                .thenReturn(
                        jsonMapper.readTree(
                                "{\"id\":5001,\"companyId\":101,\"status\":\"DRAFT\",\"deleted\":false}"));

        VerificationOutcome outcome = verifier.verify(101L, execution);

        assertThat(outcome.verified()).isFalse();
        assertThat(outcome.reason()).contains("status mismatch");
    }

    @Test
    void failsOnTenantMismatchOrCrmLookupError() throws Exception {
        AiToolExecution execution =
                sampleExecution("{\"orderId\":5001,\"status\":\"VOID\"}", "{\"id\":5001,\"status\":\"VOID\"}");
        when(crmClient.get("/v1/orders/5001"))
                .thenReturn(jsonMapper.readTree("{\"id\":5001,\"company\":{\"id\":202},\"status\":\"VOID\"}"));

        VerificationOutcome tenantMismatch = verifier.verify(101L, execution);
        assertThat(tenantMismatch.verified()).isFalse();
        assertThat(tenantMismatch.reason()).contains("tenant mismatch");

        when(crmClient.get("/v1/orders/5001"))
                .thenThrow(new BronxCrmClient.CrmClientException("CRM_HTTP_404", "Order not found"));
        VerificationOutcome lookupError = verifier.verify(101L, execution);
        assertThat(lookupError.verified()).isFalse();
        assertThat(lookupError.reason()).contains("GET /v1/orders/5001 failed");
    }

    private static AiToolExecution sampleExecution(String requestPayload, String responsePayload) {
        AiToolExecution execution =
                new AiToolExecution(
                        101L,
                        UUID.randomUUID(),
                        "updateOrderStatus",
                        ToolRiskLevel.HIGH_RISK_WRITE,
                        AiToolExecution.ExecutionStatus.SUCCESS,
                        "idem-order-status",
                        requestPayload,
                        AiToolExecution.VerificationStatus.PENDING);
        execution.setResponsePayload(responsePayload);
        return execution;
    }
}
