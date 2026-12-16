package com.bronx.ai.context.service;

import org.springframework.stereotype.Component;

/**
 * Deterministic token count estimator for prompt budgeting.
 *
 * <p>Uses a conservative character-to-token ratio ({@code ceil(chars / 4.0)}) plus
 * per-block framing overhead so context windows are never silently exceeded even
 * before provider-specific tokenizers are invoked.</p>
 */
@Component
public class TokenEstimator {

    private static final double CHARS_PER_TOKEN = 4.0d;
    private static final int BLOCK_FRAMING_OVERHEAD_TOKENS = 8;

    public int estimateTokens(String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        return (int) Math.ceil(text.length() / CHARS_PER_TOKEN);
    }

    public int estimateChunkBlockTokens(String content, Integer precomputedTokens) {
        int contentTokens = (precomputedTokens != null && precomputedTokens > 0)
                ? precomputedTokens
                : estimateTokens(content);
        return contentTokens + BLOCK_FRAMING_OVERHEAD_TOKENS;
    }
}
