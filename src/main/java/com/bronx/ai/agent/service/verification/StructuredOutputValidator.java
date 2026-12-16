package com.bronx.ai.agent.service.verification;

import com.bronx.ai.context.service.ContextBuilder;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Validates and formats final assistant answers and structured JSON outputs against Bean Validation rules.
 */
@Component
public class StructuredOutputValidator {

    private static final Pattern OUTER_CODE_FENCE =
            Pattern.compile("^\\s*```(?:markdown|md|html)?\\s*\\R([\\s\\S]*?)\\R```\\s*$", Pattern.CASE_INSENSITIVE);
    private static final Pattern BRACKETED_DOC_CLUSTER =
            Pattern.compile("[\\[(]\\s*doc:[0-9a-fA-F-]{8,}[^\\])\\r\\n]*[\\])]", Pattern.CASE_INSENSITIVE);
    private static final Pattern DOC_TOKEN =
            Pattern.compile("doc:([0-9a-fA-F-]{8,})(?:#(?:chunkIndex=)?(\\d+))?", Pattern.CASE_INSENSITIVE);
    private static final Pattern TRAILING_CHUNK_TOKEN =
            Pattern.compile("#(?:chunkIndex=)?(\\d+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern SOURCE_TAG =
            Pattern.compile("\\[source\\s+documentId=[^\\]\\r\\n]*\\]", Pattern.CASE_INSENSITIVE);
    private static final Pattern LATEX_BLOCK =
            Pattern.compile("\\$\\$([\\s\\S]*?)\\$\\$|\\\\\\[([\\s\\S]*?)\\\\\\]");
    private static final Pattern LATEX_INLINE =
            Pattern.compile("\\\\\\(([\\s\\S]*?)\\\\\\)|\\$([^$\\r\\n]*\\\\[a-zA-Z]+[^$\\r\\n]*)\\$");

    private final JsonMapper jsonMapper;
    private final Validator validator;

    public StructuredOutputValidator(JsonMapper jsonMapper, Validator validator) {
        this.jsonMapper = Objects.requireNonNull(jsonMapper, "jsonMapper");
        this.validator = Objects.requireNonNull(validator, "validator");
    }

    public ValidationResult validateAnswer(String answer) {
        if (answer == null || answer.isBlank()) {
            return ValidationResult.invalid("Final assistant answer must not be blank");
        }
        return ValidationResult.ok();
    }

    /**
     * Normalizes LLM output before persistence and delivery: converts internal
     * {@code [doc:{uuid}#chunkIndex=N]} clusters into readable policy titles, strips stray wrapper
     * fences/prompt source tags, and cleans raw LaTeX expressions into plain readable code.
     */
    public String formatFinalAnswer(String rawAnswer, List<ContextBuilder.Citation> citations) {
        if (rawAnswer == null || rawAnswer.isBlank()) {
            return "";
        }

        String text = rawAnswer.strip();
        Matcher fenceMatcher = OUTER_CODE_FENCE.matcher(text);
        if (fenceMatcher.matches()) {
            text = fenceMatcher.group(1).strip();
        }

        Map<String, String> titlesByDocId = buildTitleIndex(citations);
        text = replaceDocCitationClusters(text, titlesByDocId);
        text = SOURCE_TAG.matcher(text).replaceAll("");
        text = cleanLatexExpressions(text);
        text = text.replaceAll("[ \\t]+([.,;:!?])", "$1");
        text = text.replaceAll("\\R{3,}", "\n\n");
        return text.strip();
    }

    private static Map<String, String> buildTitleIndex(List<ContextBuilder.Citation> citations) {
        Map<String, String> index = new LinkedHashMap<>();
        if (citations == null) {
            return index;
        }
        for (ContextBuilder.Citation citation : citations) {
            if (citation.documentId() != null && citation.documentTitle() != null) {
                String cleanTitle = formatDocumentTitle(citation.documentTitle());
                if (!cleanTitle.isBlank()) {
                    index.putIfAbsent(citation.documentId().toString().toLowerCase(Locale.ROOT), cleanTitle);
                }
            }
        }
        return index;
    }

    private static String replaceDocCitationClusters(String text, Map<String, String> titlesByDocId) {
        Matcher clusterMatcher = BRACKETED_DOC_CLUSTER.matcher(text);
        StringBuilder out = new StringBuilder();
        while (clusterMatcher.find()) {
            String cluster = clusterMatcher.group();
            String formatted = formatCitationCluster(cluster, titlesByDocId);
            clusterMatcher.appendReplacement(out, Matcher.quoteReplacement(formatted));
        }
        clusterMatcher.appendTail(out);
        return out.toString();
    }

    private static String formatCitationCluster(String cluster, Map<String, String> titlesByDocId) {
        Map<String, Set<Integer>> sectionsByTitle = new LinkedHashMap<>();
        String lastTitle = "Company Policy";

        String[] parts = cluster.substring(1, cluster.length() - 1).split("[,;]");
        for (String part : parts) {
            Matcher docMatcher = DOC_TOKEN.matcher(part);
            if (docMatcher.find()) {
                String docId = docMatcher.group(1).toLowerCase(Locale.ROOT);
                lastTitle = titlesByDocId.getOrDefault(docId, "Company Policy");
                Set<Integer> sections = sectionsByTitle.computeIfAbsent(lastTitle, k -> new LinkedHashSet<>());
                if (docMatcher.group(2) != null) {
                    sections.add(Integer.parseInt(docMatcher.group(2)) + 1);
                }
            } else {
                Matcher chunkOnly = TRAILING_CHUNK_TOKEN.matcher(part);
                if (chunkOnly.find()) {
                    Set<Integer> sections = sectionsByTitle.computeIfAbsent(lastTitle, k -> new LinkedHashSet<>());
                    sections.add(Integer.parseInt(chunkOnly.group(1)) + 1);
                }
            }
        }

        if (sectionsByTitle.isEmpty()) {
            return "*(Company Policy)*";
        }

        List<String> rendered = new ArrayList<>();
        for (Map.Entry<String, Set<Integer>> entry : sectionsByTitle.entrySet()) {
            if (entry.getValue().isEmpty()) {
                rendered.add(entry.getKey());
            } else {
                String sectionList = formatSectionNumbers(entry.getValue());
                rendered.add(entry.getKey() + " " + sectionList);
            }
        }
        return "*(" + String.join("; ", rendered) + ")*";
    }

    private static String formatSectionNumbers(Set<Integer> sectionNums) {
        List<Integer> sorted = sectionNums.stream().sorted().toList();
        if (sorted.size() == 1) {
            return "§" + sorted.getFirst();
        }
        if (sorted.size() >= 2 && isContiguous(sorted)) {
            return "§" + sorted.getFirst() + "–" + sorted.getLast();
        }
        return "§" + sorted.stream().map(String::valueOf).collect(Collectors.joining(", §"));
    }

    private static boolean isContiguous(List<Integer> sorted) {
        for (int i = 1; i < sorted.size(); i++) {
            if (sorted.get(i) != sorted.get(i - 1) + 1) {
                return false;
            }
        }
        return true;
    }

    private static String formatDocumentTitle(String rawTitle) {
        if (rawTitle == null) {
            return "";
        }
        return rawTitle.strip()
                .replaceAll("(?i)\\.(pdf|docx?|txt|md)$", "")
                .replaceAll("^\\d+[-_\\s]*", "")
                .replaceAll("[-_]+", " ")
                .replaceAll("\\s{2,}", " ")
                .trim();
    }

    private static String cleanLatexExpressions(String text) {
        Matcher blockMatcher = LATEX_BLOCK.matcher(text);
        StringBuilder afterBlocks = new StringBuilder();
        while (blockMatcher.find()) {
            String inner = blockMatcher.group(1) != null ? blockMatcher.group(1) : blockMatcher.group(2);
            String cleaned = simplifyLatex(inner);
            String replacement = cleaned.isBlank() ? "" : "\n> `" + cleaned + "`\n";
            blockMatcher.appendReplacement(afterBlocks, Matcher.quoteReplacement(replacement));
        }
        blockMatcher.appendTail(afterBlocks);

        Matcher inlineMatcher = LATEX_INLINE.matcher(afterBlocks.toString());
        StringBuilder afterInline = new StringBuilder();
        while (inlineMatcher.find()) {
            String inner = inlineMatcher.group(1) != null ? inlineMatcher.group(1) : inlineMatcher.group(2);
            String cleaned = simplifyLatex(inner);
            String replacement = cleaned.isBlank() ? "" : "`" + cleaned + "`";
            inlineMatcher.appendReplacement(afterInline, Matcher.quoteReplacement(replacement));
        }
        inlineMatcher.appendTail(afterInline);
        return afterInline.toString();
    }

    private static String simplifyLatex(String expr) {
        if (expr == null) {
            return "";
        }
        return expr.strip()
                .replaceAll("\\\\frac\\{([^{}]+)\\}\\{([^{}]+)\\}", "($1 / $2)")
                .replaceAll("\\\\(?:text|mathbf|mathrm|textbf|mathit)\\{([^{}]*)\\}", "$1")
                .replace("\\times", "×")
                .replace("\\div", "÷")
                .replace("\\cdot", "·")
                .replace("\\leq", "≤")
                .replace("\\le", "≤")
                .replace("\\geq", "≥")
                .replace("\\ge", "≥")
                .replace("\\neq", "≠")
                .replace("\\approx", "≈")
                .replace("\\pm", "±")
                .replace("\\longrightarrow", "→")
                .replace("\\rightarrow", "→")
                .replace("\\to", "→")
                .replace("\\sum", "SUM")
                .replace("\\%", "%")
                .replace("\\$", "$")
                .replace("\\\\", " ")
                .replaceAll("\\s{2,}", " ")
                .trim();
    }

    public <T> TypedValidationResult<T> validateJson(String json, Class<T> targetType) {
        Objects.requireNonNull(targetType, "targetType");
        if (json == null || json.isBlank()) {
            return TypedValidationResult.invalid("Structured JSON payload must not be blank");
        }
        final T parsed;
        try {
            parsed = jsonMapper.readValue(json, targetType);
        } catch (JacksonException ex) {
            return TypedValidationResult.invalid(
                    "Invalid JSON for " + targetType.getSimpleName() + ": " + ex.getMessage());
        }
        if (parsed == null) {
            return TypedValidationResult.invalid(
                    "Parsed JSON object was null for " + targetType.getSimpleName());
        }
        Set<ConstraintViolation<T>> violations = validator.validate(parsed);
        if (!violations.isEmpty()) {
            String detail = violations.stream()
                    .map(v -> v.getPropertyPath() + " " + v.getMessage())
                    .sorted()
                    .collect(Collectors.joining("; "));
            return TypedValidationResult.invalid("Bean validation failed: " + detail);
        }
        return TypedValidationResult.ok(parsed);
    }

    public record ValidationResult(boolean valid, String reason) {
        public static ValidationResult ok() {
            return new ValidationResult(true, null);
        }

        public static ValidationResult invalid(String reason) {
            return new ValidationResult(false, reason);
        }
    }

    public record TypedValidationResult<T>(boolean valid, T value, String reason) {
        public static <T> TypedValidationResult<T> ok(T value) {
            return new TypedValidationResult<>(true, value, null);
        }

        public static <T> TypedValidationResult<T> invalid(String reason) {
            return new TypedValidationResult<>(false, null, reason);
        }
    }
}
