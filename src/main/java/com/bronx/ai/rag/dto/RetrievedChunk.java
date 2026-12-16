package com.bronx.ai.rag.dto;

import com.bronx.ai.rag.entity.AiDocument;

import java.util.UUID;

/**
 * Immutable retrieved chunk projection including traceable source citation metadata
 * and pgvector cosine similarity score in {@code [0, 1]}.
 */
public record RetrievedChunk(
        UUID chunkId,
        UUID documentId,
        String documentTitle,
        AiDocument.DocumentSourceType sourceType,
        String sourceRef,
        int chunkIndex,
        String content,
        Integer tokenCount,
        double similarityScore,
        String metadata
) {
}
