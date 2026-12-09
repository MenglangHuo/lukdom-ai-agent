package com.bronx.ai.rag.config;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Configuration properties for RAG chunking, embedding dimensions, and retrieval budgets.
 */
@Validated
@ConfigurationProperties(prefix = "bronx.ai.rag")
public record RagProperties(
        @Min(1) int embeddingDimensions,
        @Min(100) @Max(16000) int chunkSizeChars,
        @Min(0) @Max(4000) int chunkOverlapChars,
        @Min(1) @Max(50) int defaultTopK,
        @Min(1) @Max(100) int maxTopK,
        @DecimalMin("0.0") @DecimalMax("1.0") double minSimilarityScore,
        @Min(256) int maxContextTokens,
        @Min(128) int maxRagContextTokens
) {
    public RagProperties {
        if (embeddingDimensions <= 0) embeddingDimensions = 768;
        if (chunkSizeChars <= 0) chunkSizeChars = 1200;
        if (chunkOverlapChars < 0) chunkOverlapChars = 120;
        if (chunkOverlapChars >= chunkSizeChars) {
            throw new IllegalArgumentException("chunkOverlapChars must be strictly less than chunkSizeChars");
        }
        if (defaultTopK <= 0) defaultTopK = 5;
        if (maxTopK <= 0) maxTopK = 20;
        if (defaultTopK > maxTopK) defaultTopK = maxTopK;
        if (minSimilarityScore < 0.0 || minSimilarityScore > 1.0) minSimilarityScore = 0.55;
        if (maxContextTokens <= 0) maxContextTokens = 4000;
        if (maxRagContextTokens <= 0) maxRagContextTokens = 2000;
    }
}
