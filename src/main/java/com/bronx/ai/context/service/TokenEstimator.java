package com.bronx.ai.context.service;

import com.bronx.ai.common.util.KhmerTextNormalizer;
import org.springframework.stereotype.Component;

/**
 * Deterministic script-aware token count estimator for prompt budgeting.
 *
 * <p>Uses {@code 0.25} tokens/char ({@code chars / 4.0}) for Latin/ASCII text and a
 * conservative {@code 1.35} tokens/char multiplier for Khmer Unicode characters
 * ({@code U+1780..U+17FF}, {@code U+19E0..U+19FF}) plus per-block framing overhead so
 * mixed Khmer+English prompts never silently exceed model context windows.</p>
 */
@Component
public class TokenEstimator {

    private static final double DEFAULT_TOKENS_PER_CHAR = 0.25d;
    private static final double KHMER_TOKENS_PER_CHAR = 1.35d;
    private static final int BLOCK_FRAMING_OVERHEAD_TOKENS = 8;

    public int estimateTokens(String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        double estimated = 0.0d;
        for (int i = 0; i < text.length(); ) {
            int cp = Character.codePointAt(text, i);
            int charCount = Character.charCount(cp);
            if (cp != '\u200B') {
                estimated += KhmerTextNormalizer.isKhmerCodePoint(cp)
                        ? KHMER_TOKENS_PER_CHAR * charCount
                        : DEFAULT_TOKENS_PER_CHAR * charCount;
            }
            i += charCount;
        }
        return (int) Math.ceil(estimated);
    }

    public int estimateChunkBlockTokens(String content, Integer precomputedTokens) {
        int contentTokens = (precomputedTokens != null && precomputedTokens > 0)
                ? precomputedTokens
                : estimateTokens(content);
        return contentTokens + BLOCK_FRAMING_OVERHEAD_TOKENS;
    }
}
