package com.bronx.ai.agent.planner;

import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * Deterministic intent classifier separating read-only Q&A / reporting from explicit CRM
 * mutations and flagging ambiguous read-to-write scope escalations before execution.
 */
@Component
public class IntentClassifier {

    private static final List<String> ANALYTICS_SIGNALS =
            List.of(
                    "summarize",
                    "summary",
                    "report",
                    "analytics",
                    "analyze",
                    "analyse",
                    "revenue",
                    "overdue",
                    "trend",
                    "performance",
                    "breakdown",
                    "recommend",
                    "suggest",
                    "what should we do",
                    "how many",
                    "total sales",
                    "compare");

    private static final List<String> READ_CRM_SIGNALS =
            List.of(
                    "customer",
                    "product",
                    "inventory",
                    "stock",
                    "warehouse",
                    "order",
                    "invoice",
                    "payment",
                    "sku",
                    "policy",
                    "status",
                    "check",
                    "find",
                    "lookup",
                    "look up",
                    "search",
                    "list",
                    "show",
                    "get");

    private static final Pattern ORDER_WRITE_PATTERN =
            Pattern.compile(
                    "\\b(create|place|make|submit|new|generate|draft)\\b.{0,30}\\b(order|quotation|quote)\\b"
                            + "|\\b(cancel|update|modify|edit)\\b.{0,30}\\border\\b");

    private static final Pattern FINANCIAL_WRITE_PATTERN =
            Pattern.compile(
                    "\\b(issue|void|refund|credit|pay|record|mark\\s+paid|cancel)\\b.{0,30}\\b(invoice|payment|refund|credit\\s*note)\\b");

    public Classification classify(String query, boolean confirmScopeChange) {
        if (query == null || query.isBlank()) {
            return new Classification(AgentIntent.GENERAL_CHAT, false, null);
        }
        String normalized = query.toLowerCase(Locale.ROOT).strip();

        boolean hasAnalytics = containsAny(normalized, ANALYTICS_SIGNALS);
        boolean hasFinancialWrite = FINANCIAL_WRITE_PATTERN.matcher(normalized).find();
        boolean hasOrderWrite = ORDER_WRITE_PATTERN.matcher(normalized).find();

        // Mixed analytical prompt + destructive/mutating clause without explicit confirmation
        if (hasAnalytics && (hasFinancialWrite || hasOrderWrite) && !confirmScopeChange) {
            AgentIntent target =
                    hasFinancialWrite ? AgentIntent.FINANCIAL_MUTATION : AgentIntent.ORDER_MUTATION;
            return new Classification(
                    AgentIntent.ANALYTICS_REPORTING,
                    true,
                    "Confirmation required before changing scope from ANALYTICS_REPORTING to "
                            + target
                            + ". Re-submit with confirmScopeChange=true if you intend to modify CRM data.");
        }

        if (hasFinancialWrite) {
            return new Classification(AgentIntent.FINANCIAL_MUTATION, false, null);
        }
        if (hasOrderWrite) {
            return new Classification(AgentIntent.ORDER_MUTATION, false, null);
        }
        if (hasAnalytics) {
            return new Classification(AgentIntent.ANALYTICS_REPORTING, false, null);
        }
        if (containsAny(normalized, READ_CRM_SIGNALS)) {
            return new Classification(AgentIntent.CRM_QA, false, null);
        }
        return new Classification(AgentIntent.GENERAL_CHAT, false, null);
    }

    private static boolean containsAny(String text, List<String> terms) {
        for (String term : terms) {
            if (text.contains(term)) {
                return true;
            }
        }
        return false;
    }

    public record Classification(
            AgentIntent intent,
            boolean confirmationRequired,
            String confirmationPrompt) {}
}
