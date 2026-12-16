package com.bronx.ai.approval.service;

import com.bronx.ai.approval.config.ApprovalProperties;
import com.bronx.ai.approval.dto.ApprovalProposal;
import com.bronx.ai.approval.entity.AiApproval;
import com.bronx.ai.approval.repository.AiApprovalRepository;
import com.bronx.ai.approval.enums.ApprovalStatus;
import com.bronx.ai.audit.service.AuditLogService;
import com.bronx.ai.audit.enums.AuditOutcome;
import com.bronx.ai.security.context.TenantContextHolder;
import com.bronx.ai.tools.dto.ToolDescriptor;
import com.bronx.ai.tools.service.ToolRegistry;
import com.bronx.ai.tools.service.ApprovalExecutionHook;
import com.bronx.ai.tools.service.ToolExecutionHook;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.NullNode;
import tools.jackson.databind.node.ObjectNode;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Implements {@link ApprovalExecutionHook} to gate high-impact or low-confidence CRM
 * mutations inside {@code ToolExecutionService} without circular module dependencies.
 */
@Component
public class ApprovalExecutionBridge implements ApprovalExecutionHook {

    private static final Logger log = LoggerFactory.getLogger(ApprovalExecutionBridge.class);

    private final RiskEscalationService riskEscalationService;
    private final AiApprovalRepository approvalRepository;
    private final ObjectProvider<ToolRegistry> toolRegistryProvider;
    private final AuditLogService auditLogService;
    private final ApprovalProperties approvalProperties;
    private final TransactionTemplate transactionTemplate;
    private final JsonMapper jsonMapper;

    public ApprovalExecutionBridge(
            RiskEscalationService riskEscalationService,
            AiApprovalRepository approvalRepository,
            ObjectProvider<ToolRegistry> toolRegistryProvider,
            AuditLogService auditLogService,
            ApprovalProperties approvalProperties,
            TransactionTemplate transactionTemplate,
            JsonMapper jsonMapper
    ) {
        this.riskEscalationService = Objects.requireNonNull(riskEscalationService, "riskEscalationService");
        this.approvalRepository = Objects.requireNonNull(approvalRepository, "approvalRepository");
        this.toolRegistryProvider = Objects.requireNonNull(toolRegistryProvider, "toolRegistryProvider");
        this.auditLogService = Objects.requireNonNull(auditLogService, "auditLogService");
        this.approvalProperties = Objects.requireNonNull(approvalProperties, "approvalProperties");
        this.transactionTemplate = Objects.requireNonNull(transactionTemplate, "transactionTemplate");
        this.jsonMapper = Objects.requireNonNull(jsonMapper, "jsonMapper");
    }

    @Override
    public ApprovalGateOutcome evaluateBeforeExecute(
            Optional<ToolExecutionHook.ToolRunBinding> binding,
            long companyId,
            long userId,
            ToolDescriptor descriptor,
            String sanitizedRequestJson,
            String idempotencyKey
    ) {
        RiskEscalationService.RiskAssessment assessment =
                riskEscalationService.assess(descriptor, sanitizedRequestJson);
        if (!assessment.requiresApproval()) {
            return new ApprovalGateOutcome.Proceed();
        }
        if (binding.isEmpty()) {
            throw new ApprovalRequiredException(
                    null,
                    descriptor.toolName(),
                    descriptor.riskLevel().name(),
                    Instant.now().plus(approvalProperties.defaultTtlMinutes(), ChronoUnit.MINUTES),
                    "High-risk CRM mutation '" + descriptor.toolName() + "' requires an active agent run and human approval");
        }

        UUID runId = binding.get().runId();
        JsonNode argsTree = parseTree(sanitizedRequestJson);
        List<AiApproval> existingApprovals =
                approvalRepository.findByCompanyIdAndRunIdOrderByCreatedAtAsc(companyId, runId);

        for (AiApproval existing : existingApprovals) {
            if (!descriptor.toolName().equals(existing.getActionType())) {
                continue;
            }
            ApprovalProposal proposal = parseProposal(existing.getProposedPayload());
            if (proposal == null || !Objects.equals(proposal.args(), argsTree)) {
                continue;
            }
            if (existing.getStatus() == ApprovalStatus.APPROVED) {
                return new ApprovalGateOutcome.Approved(existing.getId());
            }
            if (existing.getStatus() == ApprovalStatus.PENDING
                    && existing.getExpiresAt().isAfter(Instant.now())) {
                throw new ApprovalRequiredException(
                        existing.getId(),
                        existing.getActionType(),
                        existing.getRiskLevel().name(),
                        existing.getExpiresAt(),
                        "Pending human approval '" + existing.getId() + "' is still awaiting decision");
            }
        }

        JsonNode methodCallPayload = buildMethodCallPayload(descriptor, argsTree, idempotencyKey);
        ApprovalProposal proposal = new ApprovalProposal(
                descriptor.toolName(),
                descriptor.domain(),
                idempotencyKey,
                argsTree,
                methodCallPayload,
                assessment.riskScore(),
                assessment.confidenceScore(),
                assessment.reasons());
        String proposalJson = serialize(proposal);
        Instant expiresAt = Instant.now().plus(approvalProperties.defaultTtlMinutes(), ChronoUnit.MINUTES);

        AiApproval created = transactionTemplate.execute(
                tx -> approvalRepository.saveAndFlush(
                        new AiApproval(
                                companyId,
                                runId,
                                userId,
                                descriptor.toolName(),
                                descriptor.riskLevel(),
                                proposalJson,
                                expiresAt)));
        if (created == null) {
            throw new IllegalStateException("Failed to persist AiApproval row");
        }

        String clientIp = TenantContextHolder.isPresent() ? TenantContextHolder.get().clientIp() : null;
        auditLogService.recordEvent(
                companyId,
                userId,
                runId,
                "APPROVAL_REQUESTED",
                "ai_approval",
                created.getId().toString(),
                AuditOutcome.ESCALATED,
                clientIp,
                Map.of(
                        "actionType", descriptor.toolName(),
                        "riskLevel", descriptor.riskLevel().name(),
                        "riskScore", assessment.riskScore(),
                        "reasons", String.join("; ", assessment.reasons())));

        log.atInfo()
                .addKeyValue("companyId", companyId)
                .addKeyValue("runId", runId)
                .addKeyValue("approvalId", created.getId())
                .addKeyValue("actionType", descriptor.toolName())
                .log("Escalated CRM action for human approval");

        throw new ApprovalRequiredException(
                created.getId(),
                created.getActionType(),
                created.getRiskLevel().name(),
                created.getExpiresAt(),
                "Human approval required (" + created.getId() + ") before executing '"
                        + descriptor.toolName() + "': " + String.join("; ", assessment.reasons()));
    }

    private JsonNode buildMethodCallPayload(
            ToolDescriptor descriptor, JsonNode argsTree, String idempotencyKey) {
        boolean wrapsInput = usesNestedInputParameter(descriptor.toolName());
        if (!wrapsInput && !descriptor.requiresIdempotencyKey()) {
            return argsTree;
        }
        ObjectNode root = jsonMapper.createObjectNode();
        if (wrapsInput) {
            root.set("input", argsTree);
        } else if (argsTree != null && argsTree.isObject()) {
            argsTree.properties().forEach(entry -> root.set(entry.getKey(), entry.getValue()));
        }
        if (idempotencyKey != null && !idempotencyKey.isBlank()) {
            root.put("idempotencyKey", idempotencyKey);
        }
        return root;
    }

    private boolean usesNestedInputParameter(String toolName) {
        ToolRegistry registry = toolRegistryProvider.getIfAvailable();
        if (registry == null) {
            return false;
        }
        for (ToolCallback cb : registry.callbacks()) {
            if (toolName.equals(cb.getToolDefinition().name())) {
                try {
                    JsonNode schema = jsonMapper.readTree(cb.getToolDefinition().inputSchema());
                    return schema.path("properties").has("input");
                } catch (Exception ignored) {
                    return false;
                }
            }
        }
        return false;
    }

    private JsonNode parseTree(String json) {
        if (json == null || json.isBlank()) {
            return NullNode.getInstance();
        }
        try {
            return jsonMapper.readTree(json);
        } catch (Exception ex) {
            return jsonMapper.stringNode(json);
        }
    }

    private ApprovalProposal parseProposal(String json) {
        try {
            return jsonMapper.readValue(json, ApprovalProposal.class);
        } catch (Exception ex) {
            return null;
        }
    }

    private String serialize(Object value) {
        try {
            return jsonMapper.writeValueAsString(value);
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to serialize approval proposal", ex);
        }
    }
}
