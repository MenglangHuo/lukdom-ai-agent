package com.bronx.ai.agent.service.verification;

import com.bronx.ai.agent.dto.VerificationOutcome;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Shared JSON parsing, payload unwrapping, and tenant/deleted/numeric helpers for CRM
 * read-after-write {@link WriteToolVerifier} implementations.
 */
@Component
public class CrmVerificationSupport {

    private final JsonMapper jsonMapper;

    public CrmVerificationSupport(JsonMapper jsonMapper) {
        this.jsonMapper = Objects.requireNonNull(jsonMapper, "jsonMapper");
    }

    public JsonNode parseObject(String rawJson) {
        if (rawJson == null || rawJson.isBlank()) {
            return null;
        }
        try {
            JsonNode root = jsonMapper.readTree(rawJson);
            return root != null && !root.isNull() ? root : null;
        } catch (Exception ex) {
            return null;
        }
    }

    public JsonNode unwrapRequest(String rawRequestJson) {
        JsonNode root = parseObject(rawRequestJson);
        if (root == null) {
            return null;
        }
        JsonNode nestedInput = root.get("input");
        return nestedInput != null && nestedInput.isObject() ? nestedInput : root;
    }

    public JsonNode unwrapResponse(String rawResponseJson) {
        JsonNode root = parseObject(rawResponseJson);
        if (root == null) {
            return null;
        }
        JsonNode nestedData = root.get("data");
        return nestedData != null && nestedData.isObject() ? nestedData : root;
    }

    public long resolvePositiveId(JsonNode requestNode, JsonNode responseNode, String... fieldNames) {
        for (String field : fieldNames) {
            long fromResponse = positiveLong(responseNode, field);
            if (fromResponse > 0) {
                return fromResponse;
            }
        }
        for (String field : fieldNames) {
            long fromRequest = positiveLong(requestNode, field);
            if (fromRequest > 0) {
                return fromRequest;
            }
        }
        return -1L;
    }

    public long resolveNestedPositiveId(JsonNode node, String parentField, String flatField) {
        long flat = positiveLong(node, flatField);
        if (flat > 0) {
            return flat;
        }
        if (node == null || parentField == null) {
            return -1L;
        }
        return positiveLong(node.get(parentField), "id");
    }

    public long resolveCompanyId(JsonNode fetched) {
        return resolveNestedPositiveId(fetched, "company", "companyId");
    }

    public boolean isDeleted(JsonNode fetched) {
        if (fetched == null) {
            return false;
        }
        JsonNode deleted = fetched.get("deleted");
        return deleted != null && deleted.isBoolean() && deleted.asBoolean();
    }

    public long positiveLong(JsonNode node, String field) {
        if (node == null || field == null) {
            return -1L;
        }
        JsonNode value = node.get(field);
        if (value == null || value.isNull()) {
            return -1L;
        }
        if (value.isNumber()) {
            long parsed = value.asLong(-1L);
            return parsed > 0 ? parsed : -1L;
        }
        if (value.isString()) {
            try {
                long parsed = Long.parseLong(value.asString().strip());
                return parsed > 0 ? parsed : -1L;
            } catch (NumberFormatException ignored) {
                return -1L;
            }
        }
        return -1L;
    }

    public String text(JsonNode node, String field) {
        if (node == null || field == null) {
            return null;
        }
        JsonNode value = node.get(field);
        if (value == null || value.isNull()) {
            return null;
        }
        String raw = value.isString() ? value.asString() : value.asString(null);
        return raw == null || raw.isBlank() ? null : raw.strip();
    }

    public BigDecimal decimal(JsonNode node, String field) {
        if (node == null || field == null) {
            return null;
        }
        JsonNode value = node.get(field);
        if (value == null || value.isNull()) {
            return null;
        }
        try {
            if (value.isNumber()) {
                return value.decimalValue();
            }
            String raw = value.isString() ? value.asString() : value.asString(null);
            return (raw == null || raw.isBlank()) ? null : new BigDecimal(raw.strip());
        } catch (RuntimeException ex) {
            return null;
        }
    }

    public VerificationOutcome validateBaseRecord(
            long expectedCompanyId, JsonNode fetched, String resourceId, String entityLabel) {
        if (fetched == null || !fetched.isObject()) {
            return VerificationOutcome.failed(
                    resourceId, "CRM read-after-write returned empty payload for " + entityLabel + " " + resourceId);
        }
        long fetchedCompanyId = resolveCompanyId(fetched);
        if (fetchedCompanyId > 0 && fetchedCompanyId != expectedCompanyId) {
            return VerificationOutcome.failed(
                    resourceId,
                    entityLabel
                            + " tenant mismatch: expected company "
                            + expectedCompanyId
                            + " but CRM returned "
                            + fetchedCompanyId);
        }
        if (isDeleted(fetched)) {
            return VerificationOutcome.failed(
                    resourceId, entityLabel + " " + resourceId + " is marked deleted in CRM");
        }
        return null;
    }

    public String toEvidenceJson(Map<String, Object> fields) {
        try {
            return jsonMapper.writeValueAsString(new LinkedHashMap<>(fields));
        } catch (Exception ex) {
            return "{}";
        }
    }
}
