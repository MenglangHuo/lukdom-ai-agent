package com.bronx.ai.rag.service;

import com.bronx.ai.common.util.KhmerTextNormalizer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

/**
 * Splits normalized document text into overlapping, grapheme-safe chunks suitable for embedding.
 * Supports Latin/English boundaries as well as Khmer delimiters ({@code ។}, {@code ៕}, {@code ៖},
 * {@code \u200B}) and never splits inside Khmer {@code coeng} or combining vowel clusters.
 */
@Service
public class ChunkingService {

    private static final Logger log = LoggerFactory.getLogger(ChunkingService.class);

    private static final int DEFAULT_CHUNK_SIZE = 1200;
    private static final int DEFAULT_OVERLAP = 120;
    private static final int MIN_CHUNK_SIZE = 200;
    private static final int KHMER_ADAPTIVE_THRESHOLD = 900;
    private static final double KHMER_RATIO_TRIGGER = 0.30d;
    private static final String[] SENTENCE_DELIMITERS = {"។", "៕", "៖", ". ", "? ", "! ", "; "};

    public List<String> chunk(String text) {
        return chunk(text, DEFAULT_CHUNK_SIZE, DEFAULT_OVERLAP);
    }

    public List<String> chunk(String text, int chunkSize, int overlap) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        if (chunkSize <= 0) {
            throw new IllegalArgumentException("chunkSize must be positive");
        }
        if (overlap < 0 || overlap >= chunkSize) {
            throw new IllegalArgumentException("overlap must be >= 0 and < chunkSize");
        }

        String normalized = KhmerTextNormalizer.normalize(text);
        if (normalized.isEmpty()) {
            return List.of();
        }

        // Khmer tokens require ~3-5x more LLM tokens per UTF-16 char than English; tighten large
        // default chunks when a document is Khmer-heavy while honoring smaller explicit limits.
        int effectiveChunkSize = chunkSize;
        int effectiveOverlap = overlap;
        if (chunkSize >= KHMER_ADAPTIVE_THRESHOLD
                && KhmerTextNormalizer.khmerRatio(normalized) >= KHMER_RATIO_TRIGGER) {
            effectiveChunkSize = Math.max(400, (chunkSize * 6) / 10);
            effectiveOverlap = overlap == 0 ? 0 : Math.clamp((overlap * 6L) / 10, 1, effectiveChunkSize - 1);
        }

        if (normalized.length() <= effectiveChunkSize) {
            return List.of(trimChunkEdges(normalized));
        }

        List<String> chunks = new ArrayList<>();
        int start = 0;

        while (start < normalized.length()) {
            int rawEnd = Math.min(start + effectiveChunkSize, normalized.length());
            int end = rawEnd;

            if (rawEnd < normalized.length()) {
                int searchFrom = start + (int) (effectiveChunkSize * 0.70);
                int breakPoint = findBreakPoint(normalized, searchFrom, rawEnd);
                if (breakPoint > start) {
                    end = breakPoint;
                }
            }

            end = KhmerTextNormalizer.snapSafeEnd(normalized, end, Math.min(start + 1, end));
            if (end <= start) {
                end = rawEnd;
            }

            String chunk = trimChunkEdges(normalized.substring(start, end));

            if (!chunks.isEmpty() && chunk.length() < MIN_CHUNK_SIZE && end == normalized.length()) {
                String prev = chunks.removeLast();
                chunks.add(trimChunkEdges(prev + " " + chunk));
            } else if (!chunk.isEmpty()) {
                chunks.add(chunk);
            }

            if (end >= normalized.length()) {
                break;
            }
            int nextStart = KhmerTextNormalizer.snapSafeStart(
                    normalized, Math.max(start + 1, end - effectiveOverlap), normalized.length());
            start = Math.max(start + 1, nextStart);
        }

        log.debug("Chunked {} chars into {} chunks (chunkSize={}, overlap={})",
                normalized.length(), chunks.size(), effectiveChunkSize, effectiveOverlap);
        return List.copyOf(chunks);
    }

    private int findBreakPoint(String text, int searchFrom, int end) {
        int idx = text.lastIndexOf('\n', end - 1);
        if (idx >= searchFrom) {
            return idx + 1;
        }
        for (String delim : SENTENCE_DELIMITERS) {
            idx = text.lastIndexOf(delim, end - 1);
            if (idx >= searchFrom) {
                return idx + delim.length();
            }
        }
        int zwsp = text.lastIndexOf('\u200B', end - 1);
        if (zwsp >= searchFrom) {
            return zwsp + 1;
        }
        int space = text.lastIndexOf(' ', end - 1);
        if (space >= searchFrom) {
            return space + 1;
        }
        return -1;
    }

    private static String trimChunkEdges(String chunk) {
        int left = 0;
        int right = chunk.length();
        while (left < right && (Character.isWhitespace(chunk.charAt(left)) || chunk.charAt(left) == '\u200B')) {
            left++;
        }
        while (right > left && (Character.isWhitespace(chunk.charAt(right - 1)) || chunk.charAt(right - 1) == '\u200B')) {
            right--;
        }
        return chunk.substring(left, right);
    }
}
