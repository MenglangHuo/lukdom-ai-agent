package com.bronx.ai.reliability.service;

import com.bronx.ai.tools.dto.ToolDescriptor;
import com.bronx.ai.tools.enums.ToolRiskLevel;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.Optional;
import com.bronx.ai.reliability.dto.TenantLockKey;

/**
 * Derives deterministic tenant-scoped resource lock keys for mutating CRM tool calls so
 * concurrent runs within the same tenant serialize safely on shared business entities.
 */
@Component
public class ResourceLockKeyResolver {

    private static final List<String> ORDERED_ID_FIELDS = List.of(
            "orderId",
            "invoiceId",
            "paymentId",
            "customerId",
            "variantId",
            "productId",
            "warehouseId",
            "id"
    );

    private final JsonMapper jsonMapper;

    public ResourceLockKeyResolver(JsonMapper jsonMapper) {
        this.jsonMapper = jsonMapper;
    }

    public Optional<String> resolveWriteLockKey(
            long companyId,
            ToolDescriptor descriptor,
            String sanitizedRequestJson
    ) {
        if (descriptor == null || descriptor.riskLevel() == ToolRiskLevel.READ_ONLY) {
            return Optional.empty();
        }
        String domain = descriptor.domain();
        if (sanitizedRequestJson != null && !sanitizedRequestJson.isBlank()) {
            try {
                JsonNode root = jsonMapper.readTree(sanitizedRequestJson);
                for (String field : ORDERED_ID_FIELDS) {
                    JsonNode candidate = root.get(field);
                    if (candidate != null && !candidate.isNull()) {
                        String val = candidate.isNumber()
                                ? candidate.asString()
                                : candidate.asString("").strip();
                        if (!val.isBlank()) {
                            return Optional.of(TenantLockKey.resourceLock(
                                    companyId, domain + "_" + field, val));
                        }
                    }
                }
            } catch (Exception ignored) {
                // Fall back to deterministic payload digest lock key below
            }
        }
        String fallbackDigest = TenantLockKey.sha256Hex(
                descriptor.toolName() + "|" + (sanitizedRequestJson == null ? "" : sanitizedRequestJson));
        return Optional.of(TenantLockKey.resourceLock(companyId, domain + "_payload", fallbackDigest));
    }
}
