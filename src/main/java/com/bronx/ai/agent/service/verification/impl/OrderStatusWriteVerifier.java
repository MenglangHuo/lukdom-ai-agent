package com.bronx.ai.agent.service.verification.impl;

import com.bronx.ai.agent.dto.VerificationOutcome;
import com.bronx.ai.agent.service.verification.CrmVerificationSupport;
import com.bronx.ai.agent.service.verification.WriteToolVerifier;
import com.bronx.ai.tools.entity.AiToolExecution;
import com.bronx.ai.tools.client.BronxCrmClient;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * Verifies {@code updateOrderStatus} writes via {@code GET /v1/orders/{id}} to confirm the
 * persisted order status (and optional payment status) matches the requested mutation within the
 * active tenant.
 */
@Component
public class OrderStatusWriteVerifier implements WriteToolVerifier {

    private static final String TOOL_NAME = "updateOrderStatus";

    private final BronxCrmClient crmClient;
    private final CrmVerificationSupport support;

    public OrderStatusWriteVerifier(BronxCrmClient crmClient, CrmVerificationSupport support) {
        this.crmClient = Objects.requireNonNull(crmClient, "crmClient");
        this.support = Objects.requireNonNull(support, "support");
    }

    @Override
    public boolean supports(String toolName) {
        return TOOL_NAME.equals(toolName);
    }

    @Override
    public VerificationOutcome verify(long companyId, AiToolExecution execution) {
        JsonNode request = support.unwrapRequest(execution.getRequestPayload());
        JsonNode response = support.unwrapResponse(execution.getResponsePayload());

        long orderId = support.resolvePositiveId(request, response, "id", "orderId");
        if (orderId <= 0) {
            return VerificationOutcome.failed(
                    null, "Cannot verify updateOrderStatus: missing positive orderId in request/response");
        }
        String resourceId = Long.toString(orderId);

        JsonNode fetched;
        try {
            fetched = crmClient.get("/v1/orders/" + orderId);
        } catch (RuntimeException ex) {
            return VerificationOutcome.failed(
                    resourceId, "Read-after-write GET /v1/orders/" + orderId + " failed: " + ex.getMessage());
        }

        VerificationOutcome baseError = support.validateBaseRecord(companyId, fetched, resourceId, "order");
        if (baseError != null) {
            return baseError;
        }

        String actualStatus = support.text(fetched, "status");
        String expectedStatus = support.text(request, "status");
        if (expectedStatus != null && (actualStatus == null || !expectedStatus.equalsIgnoreCase(actualStatus))) {
            return VerificationOutcome.failed(
                    resourceId,
                    "Order status mismatch after update: expected "
                            + expectedStatus.toUpperCase(Locale.ROOT)
                            + " but CRM has "
                            + actualStatus);
        }
        if (actualStatus == null) {
            return VerificationOutcome.failed(
                    resourceId, "Order " + orderId + " returned missing status during verification");
        }

        String expectedPaymentStatus = support.text(request, "paymentStatus");
        String actualPaymentStatus = support.text(fetched, "paymentStatus");
        if (expectedPaymentStatus != null
                && (actualPaymentStatus == null || !expectedPaymentStatus.equalsIgnoreCase(actualPaymentStatus))) {
            return VerificationOutcome.failed(
                    resourceId,
                    "Order paymentStatus mismatch after update: expected "
                            + expectedPaymentStatus.toUpperCase(Locale.ROOT)
                            + " but CRM has "
                            + actualPaymentStatus);
        }

        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("verifiedVia", "GET /v1/orders/" + orderId);
        evidence.put("orderId", orderId);
        evidence.put("orderNumber", support.text(fetched, "orderNumber"));
        evidence.put("status", actualStatus);
        if (actualPaymentStatus != null) {
            evidence.put("paymentStatus", actualPaymentStatus);
        }
        return VerificationOutcome.verified(
                resourceId,
                "Verified order " + orderId + " status is " + actualStatus + " in CRM",
                support.toEvidenceJson(evidence));
    }
}
