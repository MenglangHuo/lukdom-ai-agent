package com.bronx.ai.agent.service.verification.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.bronx.ai.agent.dto.VerificationOutcome;
import com.bronx.ai.tools.enums.ToolRiskLevel;
import com.bronx.ai.tools.entity.AiToolExecution;
import com.bronx.ai.tools.client.BronxCrmClient;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class OrderWriteVerifierTest {

    private BronxCrmClient crmClient;
    private OrderWriteVerifier verifier;
    private JsonMapper jsonMapper;

    @BeforeEach
    void setUp() {
        crmClient = mock(BronxCrmClient.class);
        jsonMapper = JsonMapper.builder().build();
        verifier = new OrderWriteVerifier(crmClient, jsonMapper);
    }

    @Test
    void verifiesMatchingDraftOrderInCrm() throws Exception {
        AiToolExecution execution = sampleExecution(
                "{\"customerId\":42,\"items\":[{\"variantId\":7,\"quantity\":2}]}",
                "{\"orderId\":9001,\"status\":\"DRAFT\"}"
        );
        when(crmClient.get("/v1/orders/9001")).thenReturn(jsonMapper.readTree(
                "{\"id\":9001,\"companyId\":101,\"customerId\":42,\"status\":\"DRAFT\","
                        + "\"items\":[{\"variantId\":7,\"quantity\":2}]}"));

        VerificationOutcome outcome = verifier.verify(101L, execution);

        assertThat(outcome.verified()).isTrue();
        assertThat(outcome.verifiedResourceId()).isEqualTo("9001");
        assertThat(outcome.evidenceJson()).contains("\"orderId\":9001");
    }

    @Test
    void failsWhenCustomerIdDoesNotMatch() throws Exception {
        AiToolExecution execution = sampleExecution(
                "{\"customerId\":42,\"items\":[{\"variantId\":7,\"quantity\":2}]}",
                "{\"orderId\":9001,\"status\":\"DRAFT\"}"
        );
        when(crmClient.get("/v1/orders/9001")).thenReturn(jsonMapper.readTree(
                "{\"id\":9001,\"companyId\":101,\"customerId\":999,\"status\":\"DRAFT\","
                        + "\"items\":[{\"variantId\":7,\"quantity\":2}]}"));

        VerificationOutcome outcome = verifier.verify(101L, execution);

        assertThat(outcome.verified()).isFalse();
        assertThat(outcome.reason()).contains("Customer mismatch");
    }

    @Test
    void failsWhenLineItemQuantityDoesNotMatch() throws Exception {
        AiToolExecution execution = sampleExecution(
                "{\"customerId\":42,\"items\":[{\"variantId\":7,\"quantity\":2}]}",
                "{\"orderId\":9001,\"status\":\"DRAFT\"}"
        );
        when(crmClient.get("/v1/orders/9001")).thenReturn(jsonMapper.readTree(
                "{\"id\":9001,\"companyId\":101,\"customerId\":42,\"status\":\"DRAFT\","
                        + "\"items\":[{\"variantId\":7,\"quantity\":5}]}"));

        VerificationOutcome outcome = verifier.verify(101L, execution);

        assertThat(outcome.verified()).isFalse();
        assertThat(outcome.reason()).contains("Line item mismatch");
    }

    @Test
    void failsWhenCrmLookupThrows404OrError() {
        AiToolExecution execution = sampleExecution(
                "{\"customerId\":42,\"items\":[{\"variantId\":7,\"quantity\":2}]}",
                "{\"orderId\":9001,\"status\":\"DRAFT\"}"
        );
        when(crmClient.get("/v1/orders/9001")).thenThrow(
                new BronxCrmClient.CrmClientException("CRM_HTTP_404", "Order 9001 not found"));

        VerificationOutcome outcome = verifier.verify(101L, execution);

        assertThat(outcome.verified()).isFalse();
        assertThat(outcome.reason()).contains("CRM read-after-write GET failed");
    }

    @Test
    void failsWhenCompanyIdMismatchesOrOrderCancelled() throws Exception {
        AiToolExecution execution = sampleExecution(
                "{\"customerId\":42,\"items\":[{\"variantId\":7,\"quantity\":2}]}",
                "{\"orderId\":9001,\"status\":\"DRAFT\"}"
        );
        when(crmClient.get("/v1/orders/9001")).thenReturn(jsonMapper.readTree(
                "{\"id\":9001,\"companyId\":202,\"customerId\":42,\"status\":\"DRAFT\","
                        + "\"items\":[{\"variantId\":7,\"quantity\":2}]}"));
        assertThat(verifier.verify(101L, execution).verified()).isFalse();

        when(crmClient.get("/v1/orders/9001")).thenReturn(jsonMapper.readTree(
                "{\"id\":9001,\"companyId\":101,\"customerId\":42,\"status\":\"CANCELLED\","
                        + "\"items\":[{\"variantId\":7,\"quantity\":2}]}"));
        assertThat(verifier.verify(101L, execution).verified()).isFalse();
    }

    private static AiToolExecution sampleExecution(String requestJson, String responseJson) {
        AiToolExecution exec = new AiToolExecution(
                101L,
                UUID.randomUUID(),
                "createDraftOrder",
                ToolRiskLevel.HIGH_RISK_WRITE,
                AiToolExecution.ExecutionStatus.SUCCESS,
                "idem-order-1",
                requestJson,
                AiToolExecution.VerificationStatus.PENDING
        );
        exec.setResponsePayload(responseJson);
        return exec;
    }
}
