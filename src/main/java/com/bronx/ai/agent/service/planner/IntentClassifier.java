package com.bronx.ai.agent.service.planner;

import com.bronx.ai.agent.enums.AgentIntent;
import com.bronx.ai.common.util.KhmerTextNormalizer;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * Deterministic intent classifier separating read-only Q&A / reporting from explicit CRM
 * mutations across English, Khmer, and mixed Khmer+English prompts, while flagging
 * ambiguous read-to-write scope escalations before execution.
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
                    "compare",
                    "dashboard",
                    "overview",
                    "metrics",
                    "kpi",
                    "statistic",
                    "forecast",
                    "profit",
                    "margin",
                    "income",
                    "expense",
                    "turnover",
                    "earning",
                    "top selling",
                    "best selling",
                    "top customer",
                    "low stock",
                    "out of stock",
                    "unpaid",
                    "receivable",
                    "outstanding",
                    "balance due",
                    "average",
                    "monthly",
                    "weekly",
                    "daily",
                    "yearly",
                    // Khmer analytics / summary / KPI signals
                    "សរុប",
                    "សង្ខេប",
                    "របាយការណ៍",
                    "វិភាគ",
                    "ចំណូល",
                    "ចំណេញ",
                    "ចំណាយ",
                    "ការលក់",
                    "លក់បាន",
                    "ប្រាក់លក់",
                    "ប្រៀបធៀប",
                    "និន្នាការ",
                    "ប៉ុន្មាន",
                    "ចំនួន",
                    "ហួសកំណត់",
                    "មិនទាន់បង់",
                    "មិនទាន់ទូទាត់",
                    "ជំពាក់",
                    "បំណុល",
                    "សមតុល្យ",
                    "សាច់ប្រាក់",
                    "លទ្ធផល",
                    "ស្ថិតិ",
                    "ទិដ្ឋភាពទូទៅ",
                    "លក់ដាច់",
                    "ជិតអស់ស្តុក",
                    "អស់ស្តុក",
                    "មធ្យម",
                    "ប្រចាំថ្ងៃ",
                    "ប្រចាំសប្តាហ៍",
                    "ប្រចាំខែ",
                    "ប្រចាំឆ្នាំ");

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
                    "get",
                    "view",
                    "fetch",
                    "price",
                    "pricing",
                    "cost",
                    "discount",
                    "promotion",
                    "promo",
                    "vat",
                    "tax",
                    "category",
                    "brand",
                    "variant",
                    "barcode",
                    "supplier",
                    "vendor",
                    "refund",
                    "return",
                    "credit limit",
                    "payment term",
                    "profile",
                    "account",
                    "staff",
                    "employee",
                    "salesperson",
                    "permission",
                    "history",
                    "detail",
                    "guideline",
                    "sop",
                    "rule",
                    // Khmer formal & everyday CRM / policy chat signals
                    "អតិថិជន",
                    "ផលិតផល",
                    "ទំនិញ",
                    "ស្តុក",
                    "ឃ្លាំង",
                    "ការបញ្ជាទិញ",
                    "បញ្ជាទិញ",
                    "កុម្ម៉ង់",
                    "កម្ម៉ង់",
                    "អរឌ័រ",
                    "វិក្កយបត្រ",
                    "ការទូទាត់",
                    "បង់ប្រាក់",
                    "តម្លៃ",
                    "បញ្ចុះតម្លៃ",
                    "ប្រូម៉ូសិន",
                    "ពន្ធ",
                    "អាករ",
                    "ប្រភេទ",
                    "ម៉ាក",
                    "បាកូដ",
                    "អ្នកផ្គត់ផ្គង់",
                    "ឥណទាន",
                    "លក្ខខណ្ឌ",
                    "គោលការណ៍",
                    "បទប្បញ្ញត្តិ",
                    "នីតិវិធី",
                    "ច្បាប់",
                    "ស្ថានភាព",
                    "ប្រវត្តិ",
                    "ព័ត៌មាន",
                    "លម្អិត",
                    "នៅសល់",
                    "បរិមាណ",
                    "បុគ្គលិក",
                    "អ្នកលក់",
                    "គណនី",
                    "សិទ្ធិ",
                    "ដឹកជញ្ជូន",
                    "ពិនិត្យ",
                    "ឆែក",
                    "ផ្ទៀងផ្ទាត់",
                    "ស្វែងរក",
                    "រកមើល",
                    "បង្ហាញ",
                    "បញ្ជី",
                    "មើល",
                    "ពន្យល់",
                    "ប្រាប់");

    private static final String EN_ORDER_CREATE_VERBS =
            "\\b(?:create|place|make|submit|new|generate|draft)\\b";
    private static final String EN_ORDER_MODIFY_VERBS =
            "\\b(?:cancel|update|modify|edit|approve|post|void|confirm|complete|change\\s+status)\\b";
    private static final String KM_WRITE_VERBS =
            "បង្កើត|ធ្វើការបង្កើត|ចេញ|ដាក់ស្នើ|ស្នើ|កែប្រែ|ផ្លាស់ប្តូរ|ប្តូរស្ថានភាព|លុប|បោះបង់|អនុម័ត|បញ្ជាក់";
    private static final String KM_ORDER_TARGETS =
            "ការបញ្ជាទិញ|បញ្ជាទិញ|កុម្ម៉ង់|កម្ម៉ង់|អរឌ័រ|សម្រង់តម្លៃ";
    private static final String EN_ORDER_CREATE_TARGETS = "\\b(?:order|quotation|quote)\\b";

    private static final Pattern ORDER_WRITE_PATTERN =
            Pattern.compile(
                    "(?:" + EN_ORDER_CREATE_VERBS + "|" + KM_WRITE_VERBS + ").{0,35}(?:"
                            + EN_ORDER_CREATE_TARGETS + "|" + KM_ORDER_TARGETS + ")"
                            + "|(?:" + EN_ORDER_MODIFY_VERBS + "|បោះបង់|កែប្រែ|ប្តូរស្ថានភាព|អនុម័ត|បញ្ជាក់).{0,35}(?:\\border\\b|"
                            + KM_ORDER_TARGETS + ")");

    private static final String EN_FIN_VERBS =
            "\\b(?:create|issue|generate|draft|void|refund|credit|pay|record|mark\\s+paid|settle|cancel)\\b";
    private static final String KM_FIN_VERBS =
            "បង្កើត|ចេញ|កត់ត្រា|ទូទាត់|បង់ប្រាក់|សងប្រាក់|បោះបង់|លុប";
    private static final String FIN_TARGETS =
            "\\b(?:invoice|payment|refund|credit\\s*note)\\b|វិក្កយបត្រ|ការទូទាត់|បង់ប្រាក់|សងប្រាក់";

    private static final Pattern FINANCIAL_WRITE_PATTERN =
            Pattern.compile("(?:" + EN_FIN_VERBS + "|" + KM_FIN_VERBS + ").{0,35}(?:" + FIN_TARGETS + ")");

    private static final Pattern HYPOTHETICAL_OR_POLICY_SENTENCE =
            Pattern.compile(
                    "^(?:"
                            + "assume|assuming|suppose|supposing|what\\s+if|if\\s+(?:a\\s+|the\\s+)?user"
                            + "|how\\s+(?:to|do\\s+i|do\\s+we|does\\b)"
                            + "|what\\s+(?:is|are)\\s+the\\s+(?:policy|policies|rules?|guideline|sop)"
                            + "|can\\s+(?:a\\s+|the\\s+)?(?:user|customer|admin|staff|employee|manager)\\b"
                            + "|(?:តើ)?(?:គោលការណ៍|បទប្បញ្ញត្តិ|នីតិវិធី|ច្បាប់|របៀប|វិធី|ឧទាហរណ៍|ប្រសិនបើ)"
                            + "|តើត្រូវ"
                            + "|តើ(?:អតិថិជន|បុគ្គលិក|អ្នកលក់|admin|user)"
                            + ").*");

    private static final String EXPLICIT_WRITE_TARGET_LOOKAHEAD =
            "(?:[,;]|\\band\\b|ហើយ)?\\s*(?:please\\b|សូម"
                    + "|\\b(?:create|place|make|submit|issue|void|refund|credit|pay|record|cancel|approve|post|draft|confirm)\\b"
                    + "|បង្កើត|ចេញ|កត់ត្រា|ទូទាត់|បោះបង់|ប្តូរស្ថានភាព"
                    + ")[^.;!?។៕]*(?:\\b(?:for|from|against|on)\\s+(?:customer|order|invoice|account|payment)\\s*#?\\d+"
                    + "|#\\d+|\\b(?:order|invoice|customer|payment)\\s+#?\\d+|សម្រាប់)";

    private static final Pattern NON_COMMAND_CLAUSE_PATTERN =
            Pattern.compile(
                    "(?:"
                            + "\\b(?:(?:policy|policies|rules?|guideline|sop)\\s+(?:for|on|about|to)|how\\s+to"
                            + "|can\\s+(?:a\\s+|the\\s+)?(?:user|customer|admin|staff|employee|manager))\\b"
                            + "|(?:គោលការណ៍|បទប្បញ្ញត្តិ|នីតិវិធី|របៀប)(?:សម្រាប់|អំពី|ក្នុងការ)?"
                            + "|\\b(?:(?:that|which|where)\\s+)?(?:my\\s+account|my\\s+user|(?:a\\s+|the\\s+)?user|users|customers|admins|staff|employees)"
                            + "\\s+(?:did\\s+|have\\s+|has\\s+|had\\s+)?(?:create|created|place|placed|make|made|submit|submitted|issue|issued|record|recorded|pay|paid)\\b"
                            + "|\\b(?:did|have|has|had)\\s+(?:i|we|they|my\\s+account|(?:a\\s+|the\\s+)?user)\\b"
                            + ")[^.;!?។៕]*?(?=" + EXPLICIT_WRITE_TARGET_LOOKAHEAD + "|$)");

    public Classification classify(String query, boolean confirmScopeChange) {
        if (query == null || query.isBlank()) {
            return new Classification(AgentIntent.GENERAL_CHAT, false, null);
        }
        String normalized = KhmerTextNormalizer.normalizeForMatching(query).toLowerCase(Locale.ROOT);
        String commandText = extractCommandText(normalized);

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
        String[] sentences = normalized.split("[.;!?។៕]+");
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
