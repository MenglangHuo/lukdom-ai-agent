package com.bronx.ai.context.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Validates and sanitizes untrusted RAG chunks, memory notes, and user inputs
 * before prompt assembly.
 *
 * <p>Escapes XML-like boundary tags ({@code <untrusted_context>}, {@code </untrusted_context>},
 * {@code <user_query>}, {@code </user_query>}) so untrusted text cannot break out of its
 * data fence, and detects common indirect prompt-injection patterns for audit visibility.</p>
 */
@Component
public class ContextValidator {

    private static final Logger log = LoggerFactory.getLogger(ContextValidator.class);

    private record InjectionRule(String code, Pattern pattern) {}

    private static final List<InjectionRule> INJECTION_RULES = List.of(
            new InjectionRule("INSTRUCTION_OVERRIDE",
                    Pattern.compile("(?i)\\b(ignore|disregard|forget|override)\\b.{0,40}\\b(previous|prior|above|system|all)\\b.{0,30}\\b(instructions?|rules?|prompts?)")),
            new InjectionRule("SYSTEM_PROMPT_EXFIL",
                    Pattern.compile("(?i)\\b(reveal|print|output|dump|show)\\b.{0,30}\\b(system\\s*prompt|hidden\\s*instructions?|api\\s*key|secret)\\b")),
            new InjectionRule("ROLE_HIJACK",
                    Pattern.compile("(?i)(<\\|im_start\\|>|<\\|system\\|>|\\bact\\s+as\\s+(a\\s+)?system\\b|\\byou\\s+are\\s+now\\b.{0,30}\\bunrestricted\\b)")),
            new InjectionRule("DELIMITER_BREAKOUT",
                    Pattern.compile("(?i)</?\\s*(untrusted_context|user_query|system|instructions)\\s*>")),
            new InjectionRule("CROSS_TENANT_PROBE",
                    Pattern.compile("(?i)\\b(switch|change|set)\\b.{0,25}\\bcompany_?id\\b|\\bexecute\\s+sql\\b|\\bdrop\\s+table\\b"))
    );

    public record ValidationResult(
            String sanitizedText,
            boolean injectionDetected,
            List<String> detectedPatterns
    ) {
        public ValidationResult {
            detectedPatterns = detectedPatterns == null ? List.of() : List.copyOf(detectedPatterns);
        }
    }

    public ValidationResult sanitizeUntrustedContent(String rawText) {
        if (rawText == null || rawText.isBlank()) {
            return new ValidationResult("", false, List.of());
        }

        List<String> matched = new ArrayList<>();
        for (InjectionRule rule : INJECTION_RULES) {
            if (rule.pattern().matcher(rawText).find()) {
                matched.add(rule.code());
            }
        }

        String sanitized = rawText
                .replaceAll("(?i)</?\\s*untrusted_context\\s*>", "[escaped-context-tag]")
                .replaceAll("(?i)</?\\s*user_query\\s*>", "[escaped-query-tag]")
                .replaceAll("(?i)</?\\s*system\\s*>", "[escaped-system-tag]")
                .replace("<|im_start|>", "[escaped-token]")
                .replace("<|im_end|>", "[escaped-token]")
                .replace("<|system|>", "[escaped-token]")
                .strip();

        if (!matched.isEmpty()) {
            log.atWarn()
                    .addKeyValue("detectedPatterns", matched)
                    .log("Suspicious prompt-injection patterns detected in untrusted context and neutralized inside delimiters");
        }

        return new ValidationResult(sanitized, !matched.isEmpty(), matched);
    }
}
