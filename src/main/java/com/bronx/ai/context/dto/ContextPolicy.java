package com.bronx.ai.context.dto;

import com.bronx.ai.rag.config.RagProperties;

/**
 * Immutable context construction policy enforcing hard token budgets,
 * retrieval limits, and untrusted-data isolation rules.
 */
public record ContextPolicy(
        int maxTotalTokens,
        int maxSystemTokens,
        int maxRagTokens,
        int maxMemoryTokens,
        int maxUserQueryTokens,
        double minChunkSimilarity,
        int maxChunks,
        boolean strictUntrustedDelimiters
) {
    public ContextPolicy {
        if (maxTotalTokens <= 0) throw new IllegalArgumentException("maxTotalTokens must be positive");
        if (maxSystemTokens <= 0) throw new IllegalArgumentException("maxSystemTokens must be positive");
        if (maxRagTokens <= 0) throw new IllegalArgumentException("maxRagTokens must be positive");
        if (maxMemoryTokens < 0) throw new IllegalArgumentException("maxMemoryTokens must be >= 0");
        if (maxUserQueryTokens <= 0) throw new IllegalArgumentException("maxUserQueryTokens must be positive");
        if (minChunkSimilarity < 0.0 || minChunkSimilarity > 1.0) {
            throw new IllegalArgumentException("minChunkSimilarity must be in [0.0, 1.0]");
        }
        if (maxChunks <= 0) throw new IllegalArgumentException("maxChunks must be positive");
    }

    public static ContextPolicy fromProperties(RagProperties props) {
        int maxTotal = props.maxContextTokens();
        int maxSystem = Math.min(700, maxTotal / 3);
        int maxUser = Math.min(600, maxTotal / 4);
        int maxMemory = Math.min(400, maxTotal / 8);
        int maxRag = Math.clamp(maxTotal - maxSystem - maxUser - maxMemory, 256, props.maxRagContextTokens());
        return new ContextPolicy(
                maxTotal,
                maxSystem,
                maxRag,
                maxMemory,
                maxUser,
                props.minSimilarityScore(),
                props.defaultTopK(),
                true
        );
    }
}
