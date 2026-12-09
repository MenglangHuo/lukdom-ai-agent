package com.bronx.ai.rag.ingestion;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

/**
 * Splits document text into overlapping chunks suitable for embedding.
 * Uses a fixed-size sliding-window approach (characters, not tokens) with
 * configurable chunk size and overlap. Token-aware chunking is deferred to
 * a future milestone when a local tokenizer is available.
 */
@Service
public class ChunkingService {

    private static final Logger log = LoggerFactory.getLogger(ChunkingService.class);

    /** Target chunk size in characters (~300 tokens for typical English text). */
    private static final int DEFAULT_CHUNK_SIZE = 1200;

    /** Overlap in characters between consecutive chunks (10% of chunk size). */
    private static final int DEFAULT_OVERLAP = 120;

    /** Minimum chunk size below which a trailing fragment is merged into the previous chunk. */
    private static final int MIN_CHUNK_SIZE = 200;

    /**
     * Splits {@code text} into overlapping chunks using default chunk size and overlap.
     *
     * @param text the full document text; must not be null
     * @return ordered list of chunk strings; never empty for non-blank input
     */
    public List<String> chunk(String text) {
        return chunk(text, DEFAULT_CHUNK_SIZE, DEFAULT_OVERLAP);
    }

    /**
     * Splits {@code text} into overlapping chunks.
     *
     * @param text      the full document text
     * @param chunkSize target chunk size in characters
     * @param overlap   overlap in characters between consecutive chunks
     * @return ordered list of chunk strings
     */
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

        String normalized = text.strip();
        if (normalized.length() <= chunkSize) {
            return List.of(normalized);
        }

        List<String> chunks = new ArrayList<>();
        int start = 0;

        while (start < normalized.length()) {
            int end = Math.min(start + chunkSize, normalized.length());

            // Try to break at a sentence boundary (period+space or newline) within the last 20% of chunk
            if (end < normalized.length()) {
                int searchFrom = start + (int) (chunkSize * 0.80);
                int breakPoint = findBreakPoint(normalized, searchFrom, end);
                if (breakPoint > 0) {
                    end = breakPoint;
                }
            }

            String chunk = normalized.substring(start, end).strip();

            // Merge tiny trailing fragment into the previous chunk
            if (!chunks.isEmpty() && chunk.length() < MIN_CHUNK_SIZE && end == normalized.length()) {
                String prev = chunks.removeLast();
                chunks.add((prev + " " + chunk).strip());
            } else if (!chunk.isBlank()) {
                chunks.add(chunk);
            }

            if (end >= normalized.length()) {
                break;
            }
            start = Math.max(start + 1, end - overlap);
        }

        log.debug("Chunked {} chars into {} chunks (chunkSize={}, overlap={})",
                normalized.length(), chunks.size(), chunkSize, overlap);
        return List.copyOf(chunks);
    }

    /**
     * Finds the best sentence break point in [searchFrom, end).
     * Prefers newlines, then '. ', then '? ', then '! '.
     *
     * @return index of the break point (exclusive end of previous chunk), or -1 if none found
     */
    private int findBreakPoint(String text, int searchFrom, int end) {
        // Try newline first
        int idx = text.lastIndexOf('\n', end - 1);
        if (idx >= searchFrom) return idx + 1;

        // Try sentence-ending punctuation
        for (String delim : new String[]{". ", "? ", "! ", "; "}) {
            idx = text.lastIndexOf(delim, end - 1);
            if (idx >= searchFrom) return idx + delim.length();
        }
        return -1;
    }
}
