package com.bronx.ai.agent.service.planner;

import com.bronx.ai.agent.enums.AgentIntent;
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
                    "how much",
                    "total sales",
                    "total revenue",
                    "cashflow",
                    "cash flow",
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
                            + "|\\b(cancel|update|modify|edit|approve|post|void)\\b.{0,30}\\border\\b");

    private static final Pattern FINANCIAL_WRITE_PATTERN =
            Pattern.compile(
                    "\\b(create|issue|generate|void|refund|credit|pay|record|mark\\s+paid|cancel)\\b.{0,30}\\b(invoice|payment|refund|credit\\s*note)\\b");

    private static final Pattern HYPOTHETICAL_OR_POLICY_SENTENCE =
            Pattern.compile(
                    "^(?:assume|assuming|suppose|supposing|what\\s+if|if\\s+(?:a\\s+|the\\s+)?user"
                            + "|how\\s+(?:to|do\\s+i|do\\s+we|does\\b)"
                            + "|what\\s+(?:is|are)\\s+the\\s+(?:policy|policies|rules?)"
                            + "|can\\s+(?:a\\s+|the\\s+)?(?:user|customer|admin|staff|employee|manager)\\b).*");

    private static final String EXPLICIT_WRITE_TARGET_LOOKAHEAD =
            "(?:[,;]|\\band\\b)?\\s*(?:please\\b"
                    + "|\\b(?:create|place|make|submit|issue|void|refund|credit|pay|record|cancel|approve|post|draft)\\b"
                    + "[^.;!?]*(?:\\b(?:for|from|against|on)\\s+(?:customer|order|invoice|account|payment)\\s*#?\\d+"
                    + "|#\\d+|\\b(?:order|invoice|customer|payment)\\s+#?\\d+))";

    private static final Pattern NON_COMMAND_CLAUSE_PATTERN =
            Pattern.compile(
                    "(?:"
                            + "\\b(?:(?:policy|policies|rules?)\\s+(?:for|on|about|to)|how\\s+to"
                            + "|can\\s+(?:a\\s+|the\\s+)?(?:user|customer|admin|staff|employee|manager))\\b"
                            + "|\\b(?:(?:that|which|where)\\s+)?(?:my\\s+account|my\\s+user|(?:a\\s+|the\\s+)?user|users|customers|admins|staff|employees)"
                            + "\\s+(?:did\\s+|have\\s+|has\\s+|had\\s+)?(?:create|created|place|placed|make|made|submit|submitted|issue|issued|record|recorded|pay|paid)\\b"
                            + "|\\b(?:did|have|has|had)\\s+(?:i|we|they|my\\s+account|(?:a\\s+|the\\s+)?user)\\b"
                            + ")[^.;!?]*?(?=" + EXPLICIT_WRITE_TARGET_LOOKAHEAD + "|$)");

    public Classification classify(String query, boolean confirmScopeChange) {

        if (query == null || query.isBlank()) {
            return new Classification(AgentIntent.GENERAL_CHAT, false, null);
        }
        String normalized = query.toLowerCase(Locale.ROOT).strip();
        String commandText = extractCommandText(normalized);//replace with a method that extracts the command text from the normalized query

        boolean hasAnalytics = containsAny(normalized, ANALYTICS_SIGNALS);
        boolean hasFinancialWrite = FINANCIAL_WRITE_PATTERN.matcher(commandText).find();
        boolean hasOrderWrite = ORDER_WRITE_PATTERN.matcher(commandText).find();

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

    private static String extractCommandText(String normalized) {
        String[] sentences = normalized.split("[.;!?]+");
        StringBuilder commandBuilder = new StringBuilder();
        for (String sentence : sentences) {
            String trimmed = sentence.strip();
            if (trimmed.isEmpty() || HYPOTHETICAL_OR_POLICY_SENTENCE.matcher(trimmed).matches()) {
                continue;
            }
            String filtered = NON_COMMAND_CLAUSE_PATTERN.matcher(trimmed).replaceAll(" ").strip();
            if (!filtered.isEmpty()) {
                if (!commandBuilder.isEmpty()) {
                    commandBuilder.append(' ');
                }
                commandBuilder.append(filtered);
            }
        }
        return commandBuilder.toString();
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
