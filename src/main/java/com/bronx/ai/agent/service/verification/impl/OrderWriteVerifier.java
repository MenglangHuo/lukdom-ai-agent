package com.bronx.ai.agent.service.verification.impl;

import com.bronx.ai.agent.dto.VerificationOutcome;
import com.bronx.ai.agent.service.verification.CrmVerificationSupport;
import com.bronx.ai.agent.service.verification.WriteToolVerifier;
import com.bronx.ai.tools.entity.AiToolExecution;
import com.bronx.ai.tools.client.BronxCrmClient;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Verifies {@code createDraftOrder} write executions via read-after-write lookup in Bronx CRM.
 */
@Component
public class OrderWriteVerifier implements WriteToolVerifier {

    private static final Logger log = LoggerFactory.getLogger(OrderWriteVerifier.class);
    private static final String TOOL_NAME = "createDraftOrder";

    private final BronxCrmClient crmClient;
    private final CrmVerificationSupport support;

    public OrderWriteVerifier(BronxCrmClient crmClient, JsonMapper jsonMapper) {
        this(crmClient, new CrmVerificationSupport(Objects.requireNonNull(jsonMapper, "jsonMapper")));
    }

    @Autowired
    public OrderWriteVerifier(BronxCrmClient crmClient, CrmVerificationSupport support) {
        this.crmClient = Objects.requireNonNull(crmClient, "crmClient");
        this.support = Objects.requireNonNull(support, "support");
    }

    @Override
    public boolean supports(String toolName) {
        return TOOL_NAME.equals(toolName);
    }

    @Override
    public VerificationOutcome verify(long companyId, AiToolExecution execution) {
        JsonNode responseNode = support.unwrapResponse(execution.getResponsePayload());
        if (responseNode == null) {
            return VerificationOutcome.failed(
                    null, "Cannot parse createDraftOrder response payload for verification");
        }

        long orderId = support.resolvePositiveId(null, responseNode, "id", "orderId");
        if (orderId <= 0) {
            return VerificationOutcome.failed(
                    null, "Missing created orderId in createDraftOrder response payload");
        }
        String orderIdText = String.valueOf(orderId);

        JsonNode requestNode = support.unwrapRequest(execution.getRequestPayload());
        if (requestNode == null) {
            return VerificationOutcome.failed(
                    orderIdText, "Cannot parse createDraftOrder request payload for verification");
        }

        final JsonNode crmOrder;
        try {
            crmOrder = crmClient.get("/v1/orders/" + orderId);
        } catch (RuntimeException ex) {
            log.atWarn()
                    .addKeyValue("companyId", companyId)
                    .addKeyValue("orderId", orderId)
                    .addKeyValue("error", ex.getMessage())
                    .log("Order read-after-write verification lookup failed");
            return VerificationOutcome.failed(
                    orderIdText,
                    "CRM read-after-write GET failed for order "
                            + orderId
                            + ": "
                            + ex.getMessage());
        }

        VerificationOutcome baseError = support.validateBaseRecord(companyId, crmOrder, orderIdText, "order");
        if (baseError != null) {
            return baseError;
        }

        String status = support.text(crmOrder, "status");
        if ("CANCELLED".equalsIgnoreCase(status) || "DELETED".equalsIgnoreCase(status)) {
            return VerificationOutcome.failed(
                    orderIdText, "Verified order " + orderId + " has invalid status: " + status);
        }

        long expectedCustomerId = support.positiveLong(requestNode, "customerId");
        if (expectedCustomerId > 0) {
            long actualCustomerId = support.resolveNestedPositiveId(crmOrder, "customer", "customerId");
            if (actualCustomerId != expectedCustomerId) {
                return VerificationOutcome.failed(
                        orderIdText,
                        "Customer mismatch on order "
                                + orderId
                                + ": expected customerId="
                                + expectedCustomerId
                                + " but found "
                                + actualCustomerId);
            }
        }

        Map<Long, Integer> expectedItems = extractLineQuantities(requestNode.path("items"));
        if (!expectedItems.isEmpty()) {
            JsonNode crmItems = resolveOrderItemsNode(crmOrder);
            if (!crmItems.isArray() || crmItems.isEmpty()) {
                return VerificationOutcome.failed(
                        orderIdText,
                        "CRM order " + orderId + " contains no line items matching request");
            }
            Map<Long, Integer> actualItems = extractLineQuantities(crmItems);
            if (!expectedItems.equals(actualItems)) {
                return VerificationOutcome.failed(
                        orderIdText,
                        "Line item mismatch on order "
                                + orderId
                                + ": expected "
                                + expectedItems
                                + " but found "
                                + actualItems);
            }
        }

        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("orderId", orderId);
        evidence.put("status", status != null ? status : "");
        if (expectedCustomerId > 0) {
            evidence.put("customerId", expectedCustomerId);
        }
        evidence.put("lineCount", expectedItems.size());
        evidence.put("verifiedAt", Instant.now().toString());
        return VerificationOutcome.verified(
                orderIdText, "Verified draft order " + orderId + " in CRM", support.toEvidenceJson(evidence));
    }

    private static JsonNode resolveOrderItemsNode(JsonNode crmOrder) {
        if (crmOrder.hasNonNull("items")) {
            return crmOrder.get("items");
        }
        if (crmOrder.hasNonNull("orderItems")) {
            return crmOrder.get("orderItems");
        }
        return crmOrder.path("lines");
    }

    private Map<Long, Integer> extractLineQuantities(JsonNode itemsNode) {
        Map<Long, Integer> totals = new LinkedHashMap<>();
        if (itemsNode == null || !itemsNode.isArray()) {
            return totals;
        }
        for (JsonNode item : itemsNode) {
            long variantId = resolveVariantId(item);
            int quantity = resolveQuantity(item);
            if (variantId > 0) {
                totals.merge(variantId, quantity, Integer::sum);
            }
        }
        return totals;
    }

    private long resolveVariantId(JsonNode item) {
        long direct = support.positiveLong(item, "variantId");
        if (direct > 0) {
            return direct;
        }
        return support.resolveNestedPositiveId(item, "variant", "productVariantId");
    }

    private static int resolveQuantity(JsonNode item) {
        if (item.hasNonNull("quantity")) {
            return item.get("quantity").asInt(0);
        }
        if (item.hasNonNull("qty")) {
            return item.get("qty").asInt(0);
        }
        return 0;
    }
}
