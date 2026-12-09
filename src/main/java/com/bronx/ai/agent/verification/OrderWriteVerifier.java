package com.bronx.ai.agent.verification;

import com.bronx.ai.tools.audit.AiToolExecution;
import com.bronx.ai.tools.client.BronxCrmClient;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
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
    private final JsonMapper jsonMapper;

    public OrderWriteVerifier(BronxCrmClient crmClient, JsonMapper jsonMapper) {
        this.crmClient = Objects.requireNonNull(crmClient, "crmClient");
        this.jsonMapper = Objects.requireNonNull(jsonMapper, "jsonMapper");
    }

    @Override
    public boolean supports(String toolName) {
        return TOOL_NAME.equals(toolName);
    }

    @Override
    public VerificationOutcome verify(long companyId, AiToolExecution execution) {
        JsonNode responseNode = parseJson(execution.getResponsePayload());
        if (responseNode == null) {
            return VerificationOutcome.failed(
                    null, "Cannot parse createDraftOrder response payload for verification");
        }

        long orderId = extractOrderId(responseNode);
        if (orderId <= 0) {
            return VerificationOutcome.failed(
                    null, "Missing created orderId in createDraftOrder response payload");
        }
        String orderIdText = String.valueOf(orderId);

        JsonNode requestNode = parseJson(execution.getRequestPayload());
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

        if (crmOrder == null || crmOrder.isNull() || crmOrder.isMissingNode()) {
            return VerificationOutcome.failed(
                    orderIdText, "CRM returned empty payload for order " + orderId);
        }

        if (crmOrder.hasNonNull("companyId")) {
            long actualCompanyId = crmOrder.get("companyId").asLong(-1L);
            if (actualCompanyId != companyId) {
                return VerificationOutcome.failed(
                        orderIdText,
                        "Tenant mismatch on verified order "
                                + orderId
                                + ": expected companyId="
                                + companyId
                                + " but found "
                                + actualCompanyId);
            }
        }

        if (crmOrder.hasNonNull("deleted") && crmOrder.get("deleted").asBoolean(false)) {
            return VerificationOutcome.failed(
                    orderIdText, "Verified order " + orderId + " is marked deleted in CRM");
        }

        String status = crmOrder.hasNonNull("status") ? crmOrder.get("status").asString("") : "";
        if ("CANCELLED".equalsIgnoreCase(status) || "DELETED".equalsIgnoreCase(status)) {
            return VerificationOutcome.failed(
                    orderIdText, "Verified order " + orderId + " has invalid status: " + status);
        }

        long expectedCustomerId = requestNode.path("customerId").asLong(-1L);
        if (expectedCustomerId > 0) {
            long actualCustomerId = extractCustomerId(crmOrder);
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

        String evidenceJson = buildEvidenceJson(orderId, status, expectedCustomerId, expectedItems.size());
        return VerificationOutcome.verified(
                orderIdText, "Verified draft order " + orderId + " in CRM", evidenceJson);
    }

    private JsonNode parseJson(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return jsonMapper.readTree(json);
        } catch (JacksonException ex) {
            return null;
        }
    }

    private static long extractOrderId(JsonNode node) {
        if (node.hasNonNull("id")) {
            return node.get("id").asLong(-1L);
        }
        if (node.hasNonNull("orderId")) {
            return node.get("orderId").asLong(-1L);
        }
        JsonNode data = node.path("data");
        if (data.hasNonNull("id")) {
            return data.get("id").asLong(-1L);
        }
        if (data.hasNonNull("orderId")) {
            return data.get("orderId").asLong(-1L);
        }
        return -1L;
    }

    private static long extractCustomerId(JsonNode crmOrder) {
        if (crmOrder.hasNonNull("customerId")) {
            return crmOrder.get("customerId").asLong(-1L);
        }
        JsonNode nested = crmOrder.path("customer");
        if (nested.hasNonNull("id")) {
            return nested.get("id").asLong(-1L);
        }
        return -1L;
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

    private static Map<Long, Integer> extractLineQuantities(JsonNode itemsNode) {
        Map<Long, Integer> totals = new LinkedHashMap<>();
        if (itemsNode == null || !itemsNode.isArray()) {
            return totals;
        }
        for (JsonNode item : itemsNode) {
            long variantId = extractVariantId(item);
            int quantity = extractQuantity(item);
            if (variantId > 0) {
                totals.merge(variantId, quantity, Integer::sum);
            }
        }
        return totals;
    }

    private static long extractVariantId(JsonNode item) {
        if (item.hasNonNull("variantId")) {
            return item.get("variantId").asLong(-1L);
        }
        if (item.hasNonNull("productVariantId")) {
            return item.get("productVariantId").asLong(-1L);
        }
        JsonNode nested = item.path("variant");
        if (nested.hasNonNull("id")) {
            return nested.get("id").asLong(-1L);
        }
        return -1L;
    }

    private static int extractQuantity(JsonNode item) {
        if (item.hasNonNull("quantity")) {
            return item.get("quantity").asInt(0);
        }
        if (item.hasNonNull("qty")) {
            return item.get("qty").asInt(0);
        }
        return 0;
    }

    private String buildEvidenceJson(
            long orderId, String status, long customerId, int lineCount) {
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("orderId", orderId);
        evidence.put("status", status);
        if (customerId > 0) {
            evidence.put("customerId", customerId);
        }
        evidence.put("lineCount", lineCount);
        evidence.put("verifiedAt", Instant.now().toString());
        return jsonMapper.writeValueAsString(evidence);
    }
}
