package com.bronx.ai.context.service;

import com.bronx.ai.rag.dto.RetrievedChunk;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import com.bronx.ai.context.dto.ContextPolicy;

/**
 * Constructs bounded, prompt-injection-hardened prompts from versioned templates,
 * sanitized RAG chunks, optional memory notes, and the user query.
 */
@Component
public class ContextBuilder {

    private static final String RAG_SYSTEM_TEMPLATE_PATH = "prompts/rag-system.st";
    private static final String AGENT_SYSTEM_TEMPLATE_PATH = "prompts/agent-system.st";
    private static final String USER_TEMPLATE_PATH = "prompts/rag-user.st";

    private final ContextValidator validator;
    private final ContextCompressor compressor;
    private final TokenEstimator tokenEstimator;
    private final String ragSystemTemplate;
    private final String agentSystemTemplate;
    private final String userTemplate;

    public ContextBuilder(
            ContextValidator validator,
            ContextCompressor compressor,
            TokenEstimator tokenEstimator
    ) {
        this.validator = validator;
        this.compressor = compressor;
        this.tokenEstimator = tokenEstimator;
        this.ragSystemTemplate = loadTemplate(RAG_SYSTEM_TEMPLATE_PATH);
        this.agentSystemTemplate = loadTemplate(AGENT_SYSTEM_TEMPLATE_PATH);
        this.userTemplate = loadTemplate(USER_TEMPLATE_PATH);
    }

    public record Citation(
            UUID documentId,
            UUID chunkId,
            String documentTitle,
            int chunkIndex,
            double similarityScore
    ) {}

    public record BuiltContext(
            String systemPrompt,
            String userPrompt,
            List<Citation> citations,
            int totalEstimatedTokens,
            int ragTokensUsed,
            int droppedChunkCount,
            List<String> injectionWarnings
    ) {}

    public BuiltContext buildRagContext(
            long companyId,
            String userQuery,
            List<RetrievedChunk> retrievedChunks,
            List<String> memoryNotes,
            ContextPolicy policy
    ) {
        return buildContextWithSystemTemplate(
                companyId, userQuery, retrievedChunks, memoryNotes, policy, ragSystemTemplate);
    }

    public BuiltContext buildAgentContext(
            long companyId,
            String userQuery,
            List<RetrievedChunk> retrievedChunks,
            List<String> memoryNotes,
            ContextPolicy policy
    ) {
        return buildAgentContext(companyId, null, false, userQuery, retrievedChunks, memoryNotes, policy);
    }

    public BuiltContext buildAgentContext(
            long companyId,
            Long callerUserId,
            boolean companyAdmin,
            String userQuery,
            List<RetrievedChunk> retrievedChunks,
            List<String> memoryNotes,
            ContextPolicy policy
    ) {
        String effectiveSystemTemplate = appendCallerScopeBlock(
                agentSystemTemplate, companyId, callerUserId, companyAdmin);
        return buildContextWithSystemTemplate(
                companyId,
                userQuery,
                retrievedChunks,
                memoryNotes,
                policy,
                effectiveSystemTemplate);
    }

    private BuiltContext buildContextWithSystemTemplate(
            long companyId,
            String userQuery,
            List<RetrievedChunk> retrievedChunks,
            List<String> memoryNotes,
            ContextPolicy policy,
            String systemTemplateText
    ) {
        if (companyId <= 0) {
            throw new IllegalArgumentException("companyId must be positive");
        }
        if (userQuery == null || userQuery.isBlank()) {
            throw new IllegalArgumentException("userQuery must not be blank");
        }

        Set<String> injectionWarnings = new LinkedHashSet<>();

        // 1. Validate & budget user query
        ContextValidator.ValidationResult validatedQuery = validator.sanitizeUntrustedContent(userQuery);
        injectionWarnings.addAll(validatedQuery.detectedPatterns());

        String boundedQuery = compressor.truncateToTokenBudget(
                validatedQuery.sanitizedText(), policy.maxUserQueryTokens());

        // 2. Sanitize retrieved chunks before compression so escaped markers never leak
        List<RetrievedChunk> sanitizedChunks = new ArrayList<>();
        if (retrievedChunks != null) {
            for (RetrievedChunk chunk : retrievedChunks) {
                ContextValidator.ValidationResult validatedChunk =
                        validator.sanitizeUntrustedContent(chunk.content());
                injectionWarnings.addAll(validatedChunk.detectedPatterns());
                ContextValidator.ValidationResult validatedTitle =
                        validator.sanitizeUntrustedContent(chunk.documentTitle());
                injectionWarnings.addAll(validatedTitle.detectedPatterns());

                sanitizedChunks.add(new RetrievedChunk(
                        chunk.chunkId(),
                        chunk.documentId(),
                        validatedTitle.sanitizedText(),
                        chunk.sourceType(),
                        chunk.sourceRef(),
                        chunk.chunkIndex(),
                        validatedChunk.sanitizedText(),
                        chunk.tokenCount(),
                        chunk.similarityScore(),
                        chunk.metadata(),
                        chunk.global()
                ));
            }
        }

        // 3. Enforce hard RAG token budget & deduplication
        ContextCompressor.CompressedChunks compressed = compressor.fitChunks(sanitizedChunks, policy);

        StringBuilder contextBlocks = new StringBuilder();
        List<Citation> citations = new ArrayList<>();
        if (compressed.keptChunks().isEmpty()) {
            contextBlocks.append("(No matching company documents found above similarity threshold.)");
        } else {
            for (RetrievedChunk chunk : compressed.keptChunks()) {
                if (!contextBlocks.isEmpty()) {
                    contextBlocks.append("\n\n");
                }
                contextBlocks.append(String.format(
                        Locale.ROOT,
                        "[source documentId=%s chunkIndex=%d scope=%s title=\"%s\" similarity=%.3f]%n%s%n[/source]",
                        chunk.documentId(),
                        chunk.chunkIndex(),
                        chunk.global() ? "GLOBAL" : "COMPANY",
                        chunk.documentTitle().replace("\"", "'"),
                        chunk.similarityScore(),
                        chunk.content()
                ));
                citations.add(new Citation(
                        chunk.documentId(),
                        chunk.chunkId(),
                        chunk.documentTitle(),
                        chunk.chunkIndex(),
                        chunk.similarityScore()
                ));
            }
        }

        // 4. Sanitize & budget optional memory notes
        String memorySection = buildMemorySection(memoryNotes, policy.maxMemoryTokens(), injectionWarnings);

        // 5. Render templates & enforce total context window budget
        String systemPrompt = compressor.truncateToTokenBudget(systemTemplateText, policy.maxSystemTokens());
        String userPrompt = userTemplate
                .replace("{{companyId}}", Long.toString(companyId))
                .replace("{{contextBlocks}}", contextBlocks.toString())
                .replace("{{memorySection}}", memorySection)
                .replace("{{userQuery}}", boundedQuery);

        int systemTokens = tokenEstimator.estimateTokens(systemPrompt);
        int remainingForUser = Math.max(64, policy.maxTotalTokens() - systemTokens);
        if (tokenEstimator.estimateTokens(userPrompt) > remainingForUser) {
            userPrompt = compressor.truncateToTokenBudget(userPrompt, remainingForUser);
        }

        int totalTokens = systemTokens + tokenEstimator.estimateTokens(userPrompt);
        return new BuiltContext(
                systemPrompt,
                userPrompt,
                List.copyOf(citations),
                totalTokens,
                compressed.totalTokensUsed(),
                compressed.droppedCount(),
                List.copyOf(injectionWarnings)
        );
    }

    private String buildMemorySection(
            List<String> memoryNotes,
            int maxMemoryTokens,
            Set<String> injectionWarnings
    ) {
        if (memoryNotes == null || memoryNotes.isEmpty() || maxMemoryTokens <= 0) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (String note : memoryNotes) {
            if (note == null || note.isBlank()) continue;
            ContextValidator.ValidationResult validated = validator.sanitizeUntrustedContent(note);
            injectionWarnings.addAll(validated.detectedPatterns());
            if (!sb.isEmpty()) {
                sb.append('\n');
            }
            sb.append("- ").append(validated.sanitizedText());
        }
        if (sb.isEmpty()) {
            return "";
        }
        String boundedMemory = compressor.truncateToTokenBudget(sb.toString(), maxMemoryTokens);
        return "\nUser/Company Preference Notes (non-authoritative):\n<untrusted_memory>\n"
                + boundedMemory
                + "\n</untrusted_memory>\n";
    }

    private static String appendCallerScopeBlock(
            String baseTemplate,
            long companyId,
            Long callerUserId,
            boolean companyAdmin
    ) {
        if (callerUserId == null || callerUserId <= 0) {
            return baseTemplate;
        }
        String scopeLabel = companyAdmin ? "COMPANY_ADMIN_OR_SYSTEM_ADMIN" : "PERSONAL_USER";
        String policyHint = companyAdmin
                ? "You may query company-wide metrics, use searchCompanyUsers within this company, or pass targetUserId for a specific employee in company " + companyId + "."
                : "Personal scope only: answer only for verified user_id=" + callerUserId + " via getMyProfile/getMyOrders/getDashboardSummary/getIncomeComparison; refuse other employees' data.";
        return baseTemplate
                + "\n\nVERIFIED CALLER ACCESS SCOPE (server-enforced):\n"
                + "- company_id: " + companyId + "\n"
                + "- user_id: " + callerUserId + "\n"
                + "- access_scope: " + scopeLabel + "\n"
                + "- policy: " + policyHint;
    }

    private static String loadTemplate(String path) {
        ClassPathResource resource = new ClassPathResource(path);
        try {
            return resource.getContentAsString(StandardCharsets.UTF_8).strip();
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to load required prompt template: " + path, ex);
        }
    }
}
