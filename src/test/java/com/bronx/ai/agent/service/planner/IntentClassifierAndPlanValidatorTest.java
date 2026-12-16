package com.bronx.ai.agent.service.planner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.bronx.ai.agent.dto.AgentPlan;
import com.bronx.ai.agent.enums.AgentIntent;
import com.bronx.ai.tools.dto.ToolDescriptor;
import com.bronx.ai.tools.service.ToolRegistry;
import com.bronx.ai.tools.enums.ToolRiskLevel;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;

/**
 * Unit tests for deterministic intent classification, capability attenuation ({@link AllowedToolPolicy}),
 * mixed read/write confirmation escalation, and {@link PlanValidator} fail-closed invariants.
 */
class IntentClassifierAndPlanValidatorTest {

    private IntentClassifier classifier;
    private ToolRegistry toolRegistry;
    private AllowedToolPolicy allowedToolPolicy;
    private PlanValidator planValidator;

    @BeforeEach
    void setUp() {
        classifier = new IntentClassifier();
        toolRegistry = mock(ToolRegistry.class);

        ToolDescriptor getCustomer =
                new ToolDescriptor(
                        "getCustomerById",
                        "customer",
                        "Lookup customer",
                        ToolRiskLevel.READ_ONLY,
                        Set.of("CUSTOMER:READ"),
                        false);
        ToolDescriptor listOverdue =
                new ToolDescriptor(
                        "listOverdueInvoices",
                        "invoice",
                        "List overdue invoices",
                        ToolRiskLevel.READ_ONLY,
                        Set.of("INVOICE:READ"),
                        false);
        ToolDescriptor createOrder =
                new ToolDescriptor(
                        "createDraftOrder",
                        "order",
                        "Create draft order",
                        ToolRiskLevel.HIGH_RISK_WRITE,
                        Set.of("ORDER:CREATE"),
                        true);
        ToolDescriptor issueInvoice =
                new ToolDescriptor(
                        "issueInvoice",
                        "invoice",
                        "Issue invoice",
                        ToolRiskLevel.FINANCIAL_MUTATION,
                        Set.of("INVOICE:ISSUE"),
                        true);

        when(toolRegistry.listDescriptors())
                .thenReturn(List.of(getCustomer, listOverdue, createOrder, issueInvoice));
        when(toolRegistry.findDescriptor("getCustomerById")).thenReturn(Optional.of(getCustomer));
        when(toolRegistry.findDescriptor("listOverdueInvoices")).thenReturn(Optional.of(listOverdue));
        when(toolRegistry.findDescriptor("createDraftOrder")).thenReturn(Optional.of(createOrder));
        when(toolRegistry.findDescriptor("issueInvoice")).thenReturn(Optional.of(issueInvoice));

        allowedToolPolicy = new AllowedToolPolicy(toolRegistry);
        planValidator = new PlanValidator(toolRegistry, allowedToolPolicy);
    }

    @Test
    void classifiesAnalyticalPromptAndExposesOnlyReadOnlyTools() {
        IntentClassifier.Classification classification =
                classifier.classify(
                        "Summarize overdue invoices for Q3 and suggest what we should do", false);

        assertThat(classification.intent()).isEqualTo(AgentIntent.ANALYTICS_REPORTING);
        assertThat(classification.confirmationRequired()).isFalse();

        AgentPlan plan = planValidator.buildAndValidate(classification);
        assertThat(plan.writesPermitted()).isFalse();
        assertThat(plan.allowedTools())
                .containsExactlyInAnyOrder("getCustomerById", "listOverdueInvoices")
                .doesNotContain("createDraftOrder", "issueInvoice");
    }

    @Test
    void classifiesExplicitOrderWriteIntentWithOrderDomainScope() {
        IntentClassifier.Classification classification =
                classifier.classify("Create draft order for customer 42", false);

        assertThat(classification.intent()).isEqualTo(AgentIntent.ORDER_MUTATION);
        assertThat(classification.confirmationRequired()).isFalse();

        AgentPlan plan = planValidator.buildAndValidate(classification);
        assertThat(plan.writesPermitted()).isTrue();
        assertThat(plan.allowedTools())
                .containsExactlyInAnyOrder("getCustomerById", "listOverdueInvoices", "createDraftOrder")
                .doesNotContain("issueInvoice");
    }

    @Test
    void requiresConfirmationForMixedAnalyticsAndWritePromptUnlessConfirmed() {
        String mixedQuery =
                "Summarize overdue invoices and issue invoice for customer 42";

        IntentClassifier.Classification unconfirmed = classifier.classify(mixedQuery, false);
        assertThat(unconfirmed.intent()).isEqualTo(AgentIntent.ANALYTICS_REPORTING);
        assertThat(unconfirmed.confirmationRequired()).isTrue();
        assertThat(unconfirmed.confirmationPrompt()).contains("confirmScopeChange=true");

        AgentPlan pausedPlan = planValidator.buildAndValidate(unconfirmed);
        assertThat(pausedPlan.writesPermitted()).isFalse();
        assertThat(pausedPlan.confirmationRequired()).isTrue();

        IntentClassifier.Classification confirmed = classifier.classify(mixedQuery, true);
        assertThat(confirmed.intent()).isEqualTo(AgentIntent.FINANCIAL_MUTATION);
        assertThat(confirmed.confirmationRequired()).isFalse();

        AgentPlan confirmedPlan = planValidator.buildAndValidate(confirmed);
        assertThat(confirmedPlan.writesPermitted()).isTrue();
        assertThat(confirmedPlan.allowedTools()).contains("issueInvoice");
    }

    @Test
    void filterCallbacksRestrictsSpringAiToolsToAllowedAllowlist() {
        ToolCallback cbRead = callbackWithName("getCustomerById");
        ToolCallback cbWrite = callbackWithName("createDraftOrder");
        when(toolRegistry.callbacks()).thenReturn(new ToolCallback[] {cbRead, cbWrite});

        List<ToolCallback> filtered =
                allowedToolPolicy.filterCallbacks(Set.of("getCustomerById"));

        assertThat(filtered)
                .extracting(cb -> cb.getToolDefinition().name())
                .containsExactly("getCustomerById");
    }

    @Test
    void planValidatorFailsClosedIfWriteToolSneaksIntoReadOnlyPlan() {
        assertThatThrownBy(
                        () ->
                                planValidator.validateInvariants(
                                        AgentIntent.ANALYTICS_REPORTING,
                                        Set.of("getCustomerById", "createDraftOrder")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Scope violation");
    }

    @Test
    void classifiesDailyOrderStatusAndCreateInvoicePrompts() {
        IntentClassifier.Classification approveOrder =
                classifier.classify("Approve order 5001 and mark posted", false);
        assertThat(approveOrder.intent()).isEqualTo(AgentIntent.ORDER_MUTATION);

        IntentClassifier.Classification voidOrder =
                classifier.classify("Void order 5001 due to cancellation", false);
        assertThat(voidOrder.intent()).isEqualTo(AgentIntent.ORDER_MUTATION);

        IntentClassifier.Classification createInvoice =
                classifier.classify("Create invoice from order 5001", false);
        assertThat(createInvoice.intent()).isEqualTo(AgentIntent.FINANCIAL_MUTATION);
    }

    @Test
    void doesNotTriggerScopeConfirmationForAnalyticalAccountCashflowOrPolicyQuestions() {
        List<String> analyticalQueries =
                List.of(
                        "how much money that my account create order and issue invoice and payments the summary cashflow",
                        "summary money that my account create order and issue invoice and payments the summary cashflow");
        for (String query : analyticalQueries) {
            IntentClassifier.Classification classification = classifier.classify(query, false);
            assertThat(classification.intent()).isEqualTo(AgentIntent.ANALYTICS_REPORTING);
            assertThat(classification.confirmationRequired()).isFalse();
            AgentPlan plan = planValidator.buildAndValidate(classification);
            assertThat(plan.writesPermitted()).isFalse();
        }

        List<String> policyAndHypotheticalQueries =
                List.of(
                        "assume user make an Order for product A with qty=90 with status Draft can user return this product to supplier ?",
                        "What is the policy to void an invoice or refund a payment?",
                        "How to create draft order and issue invoice?");
        for (String query : policyAndHypotheticalQueries) {
            IntentClassifier.Classification classification = classifier.classify(query, false);
            assertThat(classification.intent()).isEqualTo(AgentIntent.CRM_QA);
            assertThat(classification.confirmationRequired()).isFalse();
            AgentPlan plan = planValidator.buildAndValidate(classification);
            assertThat(plan.writesPermitted()).isFalse();
        }
    }

    @Test
    void preservesMixedScopeEscalationWhenExplicitTargetCommandFollowsAttributionOrQuestion() {
        IntentClassifier.Classification withAttribution =
                classifier.classify(
                        "Summarize overdue invoices that my account created and issue invoice for customer 42",
                        false);
        assertThat(withAttribution.intent()).isEqualTo(AgentIntent.ANALYTICS_REPORTING);
        assertThat(withAttribution.confirmationRequired()).isTrue();

        IntentClassifier.Classification twoSentenceMixed =
                classifier.classify(
                        "How many overdue invoices exist? Issue invoice for customer 42",
                        false);
        assertThat(twoSentenceMixed.intent()).isEqualTo(AgentIntent.ANALYTICS_REPORTING);
        assertThat(twoSentenceMixed.confirmationRequired()).isTrue();
    }

    private static ToolCallback callbackWithName(String name) {
        ToolCallback cb = mock(ToolCallback.class);
        when(cb.getToolDefinition())
                .thenReturn(ToolDefinition.builder().name(name).description(name).inputSchema("{}").build());
        return cb;
    }
}
