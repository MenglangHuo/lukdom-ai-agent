package com.bronx.ai.approval.service;

import com.bronx.ai.approval.config.ApprovalProperties;
import com.bronx.ai.tools.dto.ToolDescriptor;
import com.bronx.ai.tools.enums.ToolRiskLevel;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * Deterministic risk and confidence classifier deciding when a proposed CRM mutation must
 * escalate to human-in-the-loop approval before execution.
 */
@Service
public class RiskEscalationService {

    private static final List<String> SENSITIVE_PAYLOAD_KEYWORDS =
            List.of("void", "refund", "write-off", "writeoff", "bulk", "override", "discount 100");

    private final ApprovalProperties properties;
    private final JsonMapper jsonMapper;

    public RiskEscalationService(ApprovalProperties properties, JsonMapper jsonMapper) {
        this.properties = Objects.requireNonNull(properties, "properties");
        this.jsonMapper = Objects.requireNonNull(jsonMapper, "jsonMapper");
    }

    public RiskAssessment assess(ToolDescriptor descriptor, String sanitizedArgsJson) {
        return assess(descriptor, sanitizedArgsJson, null);
    }

    public RiskAssessment assess(
            ToolDescriptor descriptor,
            String sanitizedArgsJson,
            Double confidenceScore
    ) {
        if (!properties.enabled() || descriptor.riskLevel() == ToolRiskLevel.READ_ONLY) {
            return new RiskAssessment(false, descriptor.riskLevel(), 0.0d, confidenceScore, List.of());
        }

        List<String> reasons = new ArrayList<>();
        double riskScore = switch (descriptor.riskLevel()) {
            case READ_ONLY -> 0.0d;
            case LOW_RISK_WRITE -> 0.25d;
            case HIGH_RISK_WRITE -> 0.65d;
            case FINANCIAL_MUTATION -> 0.95d;
        };

        if (descriptor.riskLevel() == ToolRiskLevel.FINANCIAL_MUTATION
                && properties.requireApprovalForFinancialMutations()) {
            reasons.add("FINANCIAL_MUTATION actions require mandatory human approval");
        }

        if (descriptor.riskLevel() == ToolRiskLevel.HIGH_RISK_WRITE
                && properties.requireApprovalForAllHighRiskWrites()) {
            reasons.add("Policy requires approval for all HIGH_RISK_WRITE actions");
            riskScore = Math.max(riskScore, 0.85d);
        }

        JsonNode argsNode = parseNode(sanitizedArgsJson);
        int totalQty = extractTotalQuantity(argsNode);
        if (descriptor.riskLevel() != ToolRiskLevel.READ_ONLY
                && totalQty >= properties.highRiskOrderQuantityThreshold()) {
            reasons.add(
                    "Total item quantity "
                            + totalQty
                            + " meets or exceeds approval threshold ("
                            + properties.highRiskOrderQuantityThreshold()
                            + ")");
            riskScore = Math.max(riskScore, 0.85d);
        }

        if (containsSensitiveKeyword(sanitizedArgsJson)) {
            reasons.add("High-impact escalation keyword detected in proposed payload");
            riskScore = Math.max(riskScore, 0.80d);
        }

        if (confidenceScore != null && confidenceScore < properties.minConfidenceScore()) {
            reasons.add(
                    "Model/planner confidence "
                            + confidenceScore
                            + " is below minimum threshold "
                            + properties.minConfidenceScore());
            riskScore = Math.max(riskScore, 0.80d);
        }

        return new RiskAssessment(
                !reasons.isEmpty(),
                descriptor.riskLevel(),
                riskScore,
                confidenceScore,
                List.copyOf(reasons));
    }

    private JsonNode parseNode(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return jsonMapper.readTree(json);
        } catch (Exception ex) {
            return null;
        }
    }

    private static int extractTotalQuantity(JsonNode argsNode) {
        if (argsNode == null || argsNode.isNull()) {
            return 0;
        }
        int total = 0;
        if (argsNode.has("items") && argsNode.get("items").isArray()) {
            for (JsonNode item : argsNode.get("items")) {
                if (item.has("quantity") && item.get("quantity").isNumber()) {
                    total += item.get("quantity").asInt();
                }
            }
        }
        if (argsNode.has("quantity") && argsNode.get("quantity").isNumber()) {
            total += argsNode.get("quantity").asInt();
        }
        return total;
    }

    private static boolean containsSensitiveKeyword(String json) {
        if (json == null || json.isBlank()) {
            return false;
        }
        String normalized = json.toLowerCase(Locale.ROOT);
        for (String keyword : SENSITIVE_PAYLOAD_KEYWORDS) {
            if (normalized.contains(keyword)) {
                return true;
            }
        }
        return false;
    }

    public record RiskAssessment(
            boolean requiresApproval,
            ToolRiskLevel riskLevel,
            double riskScore,
            Double confidenceScore,
            List<String> reasons
    ) {}
}
