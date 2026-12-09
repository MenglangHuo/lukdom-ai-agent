package com.bronx.ai.rag.api.dto;

import com.bronx.ai.rag.domain.AiDocument;
import com.bronx.ai.rag.ingestion.DocumentIngestionService;

import java.time.Instant;
import java.util.UUID;

public record DocumentResponse(
        UUID id,
        String title,
        AiDocument.DocumentSourceType sourceType,
        String sourceRef,
        AiDocument.DocumentStatus status,
        int chunkCount,
        boolean deduplicated,
        Instant createdAt,
        Instant updatedAt
) {
    public static DocumentResponse from(DocumentIngestionService.IngestResult result) {
        return new DocumentResponse(
                result.documentId(),
                result.title(),
                result.sourceType(),
                result.sourceRef(),
                result.status(),
                result.chunkCount(),
                result.deduplicated(),
                result.createdAt(),
                result.updatedAt()
        );
    }
}
