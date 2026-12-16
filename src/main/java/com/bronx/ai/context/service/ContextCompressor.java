package com.bronx.ai.context.service;

import com.bronx.ai.common.util.KhmerTextNormalizer;
import com.bronx.ai.rag.dto.RetrievedChunk;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import com.bronx.ai.context.dto.ContextPolicy;

/**
 * Fits ranked RAG chunks and auxiliary text segments into {@link ContextPolicy} token budgets
 * while preserving top-ranked semantic relevance and removing duplicates.
 */
@Component
public class ContextCompressor {

    private static final int MIN_WORTHWHILE_TOKENS = 20;

    private final TokenEstimator tokenEstimator;

    public ContextCompressor(TokenEstimator tokenEstimator) {
        this.tokenEstimator = tokenEstimator;
    }

    public record CompressedChunks(
            List<RetrievedChunk> keptChunks,
            int totalTokensUsed,
            int droppedCount
    ) {}

    public CompressedChunks fitChunks(List<RetrievedChunk> rankedChunks, ContextPolicy policy) {
        if (rankedChunks == null || rankedChunks.isEmpty()) {
            return new CompressedChunks(List.of(), 0, 0);
        }

        List<RetrievedChunk> kept = new ArrayList<>();
        Set<String> seenFingerprints = new HashSet<>();
        int usedTokens = 0;
        int dropped = 0;

        for (RetrievedChunk chunk : rankedChunks) {
            if (kept.size() >= policy.maxChunks()) {
                dropped++;
                continue;
            }

            if (chunk.similarityScore() < policy.minChunkSimilarity()) {
                dropped++;
                continue;
            }

            String fingerprint = chunk.content() == null ? "" : chunk.content().strip();
            if (fingerprint.isEmpty() || !seenFingerprints.add(fingerprint)) {
                dropped++;
                continue;
            }

            int remainingBudget = policy.maxRagTokens() - usedTokens;
            if (remainingBudget < MIN_WORTHWHILE_TOKENS) {
                dropped++;
                continue;
            }

            int estimatedTokens = tokenEstimator.estimateChunkBlockTokens(chunk.content(), chunk.tokenCount());
            if (estimatedTokens <= remainingBudget) {
                kept.add(chunk);
                usedTokens += estimatedTokens;
            } else {
                String truncated = truncateToTokenBudget(chunk.content(), remainingBudget - 8);
                if (truncated.isBlank() || tokenEstimator.estimateTokens(truncated) < MIN_WORTHWHILE_TOKENS) {
                    dropped++;
                    continue;
                }
                int newTokens = tokenEstimator.estimateChunkBlockTokens(truncated, null);
                kept.add(new RetrievedChunk(
                        chunk.chunkId(),
                        chunk.documentId(),
                        chunk.documentTitle(),
                        chunk.sourceType(),
                        chunk.sourceRef(),
                        chunk.chunkIndex(),
                        truncated,
                        tokenEstimator.estimateTokens(truncated),
                        chunk.similarityScore(),
                        chunk.metadata(),
                        chunk.global()
                ));
                usedTokens += newTokens;
            }
        }

        return new CompressedChunks(List.copyOf(kept), usedTokens, dropped);
    }

    public String truncateToTokenBudget(String text, int maxTokens) {
        if (text == null || text.isBlank() || maxTokens <= 0) {
            return "";
        }
        String trimmed = text.strip();
        if (tokenEstimator.estimateTokens(trimmed) <= maxTokens) {
            return trimmed;
        }

        // Binary-search max character prefix fitting inside script-aware tokenEstimator budget.
        int lo = 0;
        int hi = trimmed.length();
        while (lo < hi) {
            int mid = (lo + hi + 1) >>> 1;
            if (tokenEstimator.estimateTokens(trimmed.substring(0, mid)) <= maxTokens - 1) {
                lo = mid;
            } else {
                hi = mid - 1;
            }
        }
        if (lo <= 0) {
            return "";
        }

        int cut = KhmerTextNormalizer.snapSafeEnd(trimmed, lo, 1);
        String slice = trimmed.substring(0, cut).stripTrailing();
        int lastSentenceBreak = Math.max(
                Math.max(slice.lastIndexOf("។"), slice.lastIndexOf("៕")),
                Math.max(slice.lastIndexOf(". "), slice.lastIndexOf('\n')));
        if (lastSentenceBreak > cut / 2) {
            int breakEnd = (slice.charAt(lastSentenceBreak) == '។' || slice.charAt(lastSentenceBreak) == '៕'
                    || slice.charAt(lastSentenceBreak) == '\n' || slice.charAt(lastSentenceBreak) == '.')
                    ? lastSentenceBreak + 1
                    : lastSentenceBreak;
            slice = slice.substring(0, KhmerTextNormalizer.snapSafeEnd(slice, breakEnd, 1));
        } else {
            int lastWordBreak = Math.max(slice.lastIndexOf('\u200B'), slice.lastIndexOf(' '));
            if (lastWordBreak > cut / 2) {
                slice = slice.substring(0, KhmerTextNormalizer.snapSafeEnd(slice, lastWordBreak, 1));
            }
        }
        return slice.strip() + "...";
    }
}
