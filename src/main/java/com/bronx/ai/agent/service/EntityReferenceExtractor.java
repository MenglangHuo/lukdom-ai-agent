package com.bronx.ai.agent.service;

import com.bronx.ai.agent.dto.EntityReferenceDto;
import com.bronx.ai.tools.enums.ToolRiskLevel;
import com.bronx.ai.tools.entity.AiToolExecution;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Extracts normalized CRM entity deep-links from successful {@link AiToolExecution} payloads so
 * {@code crm-dashboard} can render clickable entity cards alongside assistant answers.
 */
@Component
public class EntityReferenceExtractor {

    private static final int MAX_REFERENCES = 5;

    private final JsonMapper jsonMapper;

    public EntityReferenceExtractor(JsonMapper jsonMapper) {
        this.jsonMapper = Objects.requireNonNull(jsonMapper, "jsonMapper");
    }

    public List<EntityReferenceDto> extract(List<AiToolExecution> executions) {
        return extract(executions, null);
    }

    public List<EntityReferenceDto> extract(List<AiToolExecution> executions, String answerText) {
        if (executions == null || executions.isEmpty()) {
            return List.of();
        }
        Map<String, EntityReferenceDto> dedupedById = new LinkedHashMap<>();
        Map<String, EntityReferenceDto> dedupedByLabel = new LinkedHashMap<>();
        boolean hasMutationTool = false;

        for (AiToolExecution exec : executions) {
            if (exec.getStatus() != AiToolExecution.ExecutionStatus.SUCCESS
                    || exec.getResponsePayload() == null
                    || exec.getResponsePayload().isBlank()
                    || isAggregateReportTool(exec.getToolName())) {
                continue;
            }
            if (exec.getRiskLevel() != ToolRiskLevel.READ_ONLY) {
                hasMutationTool = true;
            }
            try {
                JsonNode root = jsonMapper.readTree(exec.getResponsePayload());
                extractNode(exec.getToolName(), root, dedupedById, dedupedByLabel);
            } catch (Exception ignored) {
                // Skip non-JSON tool payloads gracefully
            }
        }

        if (dedupedById.isEmpty()) {
            return List.of();
        }

        List<EntityReferenceDto> candidates = List.copyOf(dedupedById.values());
        if (answerText == null || answerText.isBlank()) {
            return candidates.stream().limit(MAX_REFERENCES).toList();
        }

        String lowerAnswer = answerText.toLowerCase(Locale.ROOT);
        List<EntityReferenceDto> mentioned =
                candidates.stream()
                        .filter(ref -> isMentionedInAnswer(ref, lowerAnswer))
                        .limit(MAX_REFERENCES)
                        .toList();
        if (!mentioned.isEmpty()) {
            return mentioned;
        }
        if (hasMutationTool) {
            return candidates.stream().limit(3).toList();
        }
        return List.of();
    }

    private static boolean isAggregateReportTool(String toolName) {
        if (toolName == null) {
            return false;
        }
        String lower = toolName.toLowerCase(Locale.ROOT);
        return lower.contains("dashboard") || lower.contains("incomecomparison");
    }

    private static boolean isMentionedInAnswer(EntityReferenceDto ref, String lowerAnswer) {
        if (ref.label() != null && !ref.label().isBlank()) {
            String lowerLabel = ref.label().toLowerCase(Locale.ROOT);
            if (lowerAnswer.contains(lowerLabel)) {
                return true;
            }
        }
        if (ref.entityId() != null && !ref.entityId().isBlank()) {
            String lowerId = ref.entityId().toLowerCase(Locale.ROOT);
            return lowerAnswer.contains("#" + lowerId)
                    || lowerAnswer.contains("id: " + lowerId)
                    || lowerAnswer.contains("id " + lowerId);
        }
        return false;
    }

    private void extractNode(
            String toolName,
            JsonNode node,
            Map<String, EntityReferenceDto> dedupedById,
            Map<String, EntityReferenceDto> dedupedByLabel) {
        if (node == null || node.isNull()) {
            return;
        }
        if (node.isArray()) {
            for (JsonNode element : node) {
                extractNode(toolName, element, dedupedById, dedupedByLabel);
            }
            return;
        }
        if (!node.isObject()) {
            return;
        }

        addIfPresent(dedupedById, dedupedByLabel, "order", textValue(node, "orderId"), textValue(node, "orderNumber"), "/orders/", toolName);
        addIfPresent(dedupedById, dedupedByLabel, "customer", textValue(node, "customerId"), textValue(node, "customerName"), "/customers/", toolName);
        addIfPresent(dedupedById, dedupedByLabel, "invoice", textValue(node, "invoiceId"), textValue(node, "invoiceNumber"), "/invoices/", toolName);
        addIfPresent(dedupedById, dedupedByLabel, "payment", textValue(node, "paymentId"), textValue(node, "paymentNumber"), "/payments/", toolName);
        addIfPresent(dedupedById, dedupedByLabel, "product", textValue(node, "productId"), textValue(node, "productName"), "/products/", toolName);

        String genericId = textValue(node, "id");
        if (genericId != null) {
            String inferredType = inferEntityType(toolName);
            if (inferredType != null) {
                String label = firstNonBlank(
                        textValue(node, "orderNumber"),
                        textValue(node, "invoiceNumber"),
                        textValue(node, "paymentNumber"),
                        textValue(node, "name"),
                        textValue(node, "code"),
                        textValue(node, "sku"),
                        inferredType + "#" + genericId);
                addIfPresent(
                        dedupedById,
                        dedupedByLabel,
                        inferredType,
                        genericId,
                        label,
                        "/" + pluralSegment(inferredType) + "/",
                        toolName);
            }
        }

        for (String containerField : List.of("data", "content", "items", "results")) {
            JsonNode nested = node.get(containerField);
            if (nested != null && (nested.isObject() || nested.isArray())) {
                extractNode(toolName, nested, dedupedById, dedupedByLabel);
            }
        }
    }

    private static void addIfPresent(
            Map<String, EntityReferenceDto> dedupedById,
            Map<String, EntityReferenceDto> dedupedByLabel,
            String entityType,
            String entityId,
            String rawLabel,
            String basePath,
            String toolName) {
        if (entityId == null || entityId.isBlank()) {
            return;
        }
        String cleanId = entityId.strip();
        String idKey = entityType + ":" + cleanId;
        if (dedupedById.containsKey(idKey)) {
            return;
        }
        String label = (rawLabel != null && !rawLabel.isBlank()) ? rawLabel.strip() : entityType + "#" + cleanId;
        String labelKey = entityType + ":" + label.toLowerCase(Locale.ROOT);
        if (dedupedByLabel.containsKey(labelKey)) {
            return;
        }
        EntityReferenceDto dto = new EntityReferenceDto(entityType, cleanId, label, basePath + cleanId, toolName);
        dedupedById.put(idKey, dto);
        dedupedByLabel.put(labelKey, dto);
    }

    private static String inferEntityType(String toolName) {
        if (toolName == null) {
            return null;
        }
        String lower = toolName.toLowerCase(Locale.ROOT);
        if (lower.contains("payment")) return "payment";
        if (lower.contains("invoice")) return "invoice";
        if (lower.contains("order")) return "order";
        if (lower.contains("customer")) return "customer";
        if (lower.contains("product")) return "product";
        return null;
    }

    private static String pluralSegment(String entityType) {
        return switch (entityType) {
            case "order" -> "orders";
            case "customer" -> "customers";
            case "invoice" -> "invoices";
            case "payment" -> "payments";
            case "product" -> "products";
            default -> entityType + "s";
        };
    }

    private static String textValue(JsonNode node, String field) {
        JsonNode candidate = node.get(field);
        if (candidate == null || candidate.isNull()) {
            return null;
        }
        String val = candidate.asString("").strip();
        return val.isBlank() ? null : val;
    }

    private static String firstNonBlank(String... candidates) {
        for (String candidate : candidates) {
            if (candidate != null && !candidate.isBlank()) {
                return candidate;
            }
        }
        return null;
    }
}
