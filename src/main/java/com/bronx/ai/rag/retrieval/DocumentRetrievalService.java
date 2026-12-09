package com.bronx.ai.rag.retrieval;

import com.bronx.ai.rag.config.RagProperties;
import com.bronx.ai.rag.embedding.EmbeddingService;
import com.bronx.ai.security.TenantContextHolder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * Performs tenant-isolated semantic similarity search against {@code ai_document_chunks}.
 *
 * <p>Always derives {@code companyId} from {@link TenantContextHolder} — never from user input.</p>
 */
@Service
public class DocumentRetrievalService {

    private static final Logger log = LoggerFactory.getLogger(DocumentRetrievalService.class);

    private final EmbeddingService embeddingService;
    private final DocumentVectorStore vectorStore;
    private final RagProperties ragProperties;

    public DocumentRetrievalService(
            EmbeddingService embeddingService,
            DocumentVectorStore vectorStore,
            RagProperties ragProperties
    ) {
        this.embeddingService = embeddingService;
        this.vectorStore = vectorStore;
        this.ragProperties = ragProperties;
    }

    public record RetrievalResult(
            long companyId,
            String query,
            List<RetrievedChunk> chunks,
            long latencyMs
    ) {}

    public RetrievalResult retrieve(String query, Integer requestedTopK, Double requestedMinSimilarity) {
        if (query == null || query.isBlank()) {
            throw new IllegalArgumentException("Query must not be blank");
        }

        long companyId = TenantContextHolder.get().companyId();
        int topK = resolveTopK(requestedTopK);
        double minSimilarity = resolveMinSimilarity(requestedMinSimilarity);

        long startNanos = System.nanoTime();
        String queryVectorLiteral = embeddingService.embedAsVectorLiteral(query.strip());
        List<RetrievedChunk> chunks = vectorStore.searchSimilar(companyId, queryVectorLiteral, topK, minSimilarity);
        long latencyMs = (System.nanoTime() - startNanos) / 1_000_000L;

        log.atInfo()
                .addKeyValue("companyId", companyId)
                .addKeyValue("topK", topK)
                .addKeyValue("minSimilarity", minSimilarity)
                .addKeyValue("resultCount", chunks.size())
                .addKeyValue("latencyMs", latencyMs)
                .log("Completed tenant-scoped RAG similarity search");

        return new RetrievalResult(companyId, query.strip(), chunks, latencyMs);
    }

    private int resolveTopK(Integer requestedTopK) {
        if (requestedTopK == null) {
            return ragProperties.defaultTopK();
        }
        return Math.clamp(requestedTopK, 1, ragProperties.maxTopK());
    }

    private double resolveMinSimilarity(Double requestedMinSimilarity) {
        if (requestedMinSimilarity == null) {
            return ragProperties.minSimilarityScore();
        }
        if (requestedMinSimilarity < 0.0 || requestedMinSimilarity > 1.0) {
            throw new IllegalArgumentException("minSimilarity must be between 0.0 and 1.0");
        }
        return requestedMinSimilarity;
    }
}
