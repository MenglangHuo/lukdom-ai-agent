package com.bronx.ai.rag.dto;

import com.bronx.ai.rag.entity.AiDocument;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.Map;

public record IngestDocumentRequest(
        @NotBlank @Size(max = 255) String title,
        @NotNull AiDocument.DocumentSourceType sourceType,
        @Size(max = 500) String sourceRef,
        @NotBlank @Size(max = 2_000_000) String content,
        Map<String, Object> metadata,
        Boolean global
) {
    public IngestDocumentRequest(
            String title,
            AiDocument.DocumentSourceType sourceType,
            String sourceRef,
            String content,
            Map<String, Object> metadata
    ) {
        this(title, sourceType, sourceRef, content, metadata, false);
    }

    public boolean isGlobalScope() {
        return Boolean.TRUE.equals(global);
    }
}
