package com.bronx.ai.approval.service;

import com.bronx.ai.approval.config.ApprovalProperties;
import com.bronx.ai.tools.dto.ToolDescriptor;
import com.bronx.ai.tools.enums.ToolRiskLevel;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Unit tests verifying {@link RiskEscalationService} rules across risk levels,
 * order quantities, sensitive payload signals, and confidence thresholds.
 */
class RiskEscalationServiceTest {

    private RiskEscalationService service;

    @BeforeEach
    void setUp() {
        ApprovalProperties props =
                new ApprovalProperties(true, 60, 10, false, true, 0.70d, 60_000L);
        service = new RiskEscalationService(props, JsonMapper.builder().build());
    }

    @Test
    void readOnlyToolsNeverRequireApproval() {
        ToolDescriptor readTool = new ToolDescriptor(
                "getOrderById", "order", "Get order", ToolRiskLevel.READ_ONLY, Set.of("ORDER:READ"), false);

        RiskEscalationService.RiskAssessment assessment =
                service.assess(readTool, "{\"orderId\":100}", 0.20d);

        assertThat(assessment.requiresApproval()).isFalse();
        assertThat(assessment.reasons()).isEmpty();
    }

    @Test
    void smallDraftOrderBelowThresholdProceedsWithoutApproval() {
        ToolDescriptor orderTool = new ToolDescriptor(
                "createDraftOrder", "order", "Create order", ToolRiskLevel.HIGH_RISK_WRITE, Set.of("ORDER:CREATE"), true);

        RiskEscalationService.RiskAssessment assessment =
                service.assess(
                        orderTool,
                        "{\"customerId\":42,\"items\":[{\"variantId\":7,\"quantity\":2}],\"notes\":\"standard\"}",
                        0.92d);

        assertThat(assessment.requiresApproval()).isFalse();
    }

    @Test
    void bulkOrderMeetingQuantityThresholdRequiresHumanApproval() {
        ToolDescriptor orderTool = new ToolDescriptor(
                "createDraftOrder", "order", "Create order", ToolRiskLevel.HIGH_RISK_WRITE, Set.of("ORDER:CREATE"), true);

        RiskEscalationService.RiskAssessment assessment =
                service.assess(
                        orderTool,
                        "{\"customerId\":42,\"items\":[{\"variantId\":7,\"quantity\":6},{\"variantId\":8,\"quantity\":5}]}",
                        0.95d);

        assertThat(assessment.requiresApproval()).isTrue();
        assertThat(assessment.riskScore()).isGreaterThanOrEqualTo(0.85d);
        assertThat(assessment.reasons()).anyMatch(r -> r.contains("approval threshold"));
    }

    @Test
    void financialMutationAlwaysRequiresHumanApproval() {
        ToolDescriptor invoiceTool = new ToolDescriptor(
                "issueCreditNote", "invoice", "Issue credit", ToolRiskLevel.FINANCIAL_MUTATION, Set.of("INVOICE:CREDIT"), true);

        RiskEscalationService.RiskAssessment assessment =
                service.assess(invoiceTool, "{\"invoiceId\":55,\"amount\":25}", 0.99d);

        assertThat(assessment.requiresApproval()).isTrue();
        assertThat(assessment.reasons()).anyMatch(r -> r.contains("FINANCIAL_MUTATION"));
    }

    @Test
    void lowConfidenceOrSensitiveKeywordTriggersEscalation() {
        ToolDescriptor orderTool = new ToolDescriptor(
                "createDraftOrder", "order", "Create order", ToolRiskLevel.HIGH_RISK_WRITE, Set.of("ORDER:CREATE"), true);

        RiskEscalationService.RiskAssessment lowConf =
                service.assess(orderTool, "{\"customerId\":42,\"items\":[{\"variantId\":7,\"quantity\":1}]}", 0.55d);
        assertThat(lowConf.requiresApproval()).isTrue();
        assertThat(lowConf.reasons()).anyMatch(r -> r.contains("confidence"));

        RiskEscalationService.RiskAssessment keyword =
                service.assess(orderTool, "{\"customerId\":42,\"items\":[{\"variantId\":7,\"quantity\":1}],\"notes\":\"bulk override\"}", 0.95d);
        assertThat(keyword.requiresApproval()).isTrue();
        assertThat(keyword.reasons()).anyMatch(r -> r.contains("keyword"));
    }
}
