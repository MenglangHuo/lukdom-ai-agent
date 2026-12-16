package com.bronx.ai.rag.dto;

import com.bronx.ai.context.service.ContextBuilder;
import com.bronx.ai.rag.entity.AiDocument;

import java.util.List;
import java.util.UUID;

public record RagSearchResponse(
        String query,
        long companyId,
        long retrievalLatencyMs,
        List<RetrievedChunkDto> chunks,
        List<ContextBuilder.Citation> citations,
        int totalEstimatedTokens,
        int ragTokensUsed,
        int droppedChunkCount,
        List<String> injectionWarnings,
        String boundedUserPrompt
) {
    public record RetrievedChunkDto(
            UUID chunkId,
            UUID documentId,
            String documentTitle,
            AiDocument.DocumentSourceType sourceType,
            String sourceRef,
            int chunkIndex,
            String content,
            double similarityScore,
            boolean global
    ) {
        public static RetrievedChunkDto from(RetrievedChunk chunk) {
            return new RetrievedChunkDto(
                    chunk.chunkId(),
                    chunk.documentId(),
                    chunk.documentTitle(),
                    chunk.sourceType(),
                    chunk.sourceRef(),
                    chunk.chunkIndex(),
                    chunk.content(),
                    chunk.similarityScore(),
                    chunk.global()
            );
        }
    }
}
