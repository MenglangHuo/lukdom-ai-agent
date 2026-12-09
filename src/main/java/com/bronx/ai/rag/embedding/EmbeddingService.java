package com.bronx.ai.rag.embedding;

import com.bronx.ai.rag.config.RagProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Locale;

/**
 * Generates vector embeddings via Spring AI {@link EmbeddingModel} and formats them
 * into pgvector text literals while enforcing expected dimensionality.
 *
 * <p>Callers must NEVER hold an open database transaction across calls to this service.</p>
 */
@Service
public class EmbeddingService {

    private static final Logger log = LoggerFactory.getLogger(EmbeddingService.class);

    private final EmbeddingModel embeddingModel;
    private final int expectedDimensions;

    public EmbeddingService(EmbeddingModel embeddingModel, RagProperties ragProperties) {
        this.embeddingModel = embeddingModel;
        this.expectedDimensions = ragProperties.embeddingDimensions();
    }

    /**
     * Embeds a single text input and returns its validated pgvector literal representation.
     */
    public String embedAsVectorLiteral(String text) {
        if (text == null || text.isBlank()) {
            throw new IllegalArgumentException("Cannot embed blank text");
        }
        try {
            float[] vector = embeddingModel.embed(text);
            return toVectorLiteral(vector);
        } catch (EmbeddingException ex) {
            throw ex;
        } catch (Exception ex) {
            log.atError()
                    .addKeyValue("expectedDimensions", expectedDimensions)
                    .setCause(ex)
                    .log("Failed to generate embedding for text input");
            throw new EmbeddingException("Embedding provider failed to generate vector", ex);
        }
    }

    /**
     * Embeds a batch of texts in order and returns their pgvector literal representations.
     */
    public List<String> embedBatchAsVectorLiterals(List<String> texts) {
        if (texts == null || texts.isEmpty()) {
            return List.of();
        }
        try {
            List<float[]> vectors = embeddingModel.embed(texts);
            if (vectors.size() != texts.size()) {
                throw new EmbeddingException(
                        "Embedding provider returned "
                                + vectors.size()
                                + " vectors for " + texts.size() + " inputs");
            }
            return vectors.stream()
                    .map(this::toVectorLiteral)
                    .toList();
        } catch (EmbeddingException ex) {
            throw ex;
        } catch (Exception ex) {
            log.atError()
                    .addKeyValue("batchSize", texts.size())
                    .addKeyValue("expectedDimensions", expectedDimensions)
                    .setCause(ex)
                    .log("Failed to generate batch embeddings");
            throw new EmbeddingException("Embedding provider failed during batch embedding", ex);
        }
    }

    public String toVectorLiteral(float[] vector) {
        if (vector == null || vector.length != expectedDimensions) {
            int actual = (vector == null) ? 0 : vector.length;
            throw new EmbeddingException(
                    "Embedding dimension mismatch: expected " + expectedDimensions + ", got " + actual);
        }
        StringBuilder sb = new StringBuilder(vector.length * 10 + 2);
        sb.append('[');
        for (int i = 0; i < vector.length; i++) {
            float val = vector[i];
            if (!Float.isFinite(val)) {
                throw new EmbeddingException("Embedding contains non-finite value at index " + i);
            }
            if (i > 0) {
                sb.append(',');
            }
            sb.append(String.format(Locale.ROOT, "%.8f", val));
        }
        sb.append(']');
        return sb.toString();
    }

    public static final class EmbeddingException extends RuntimeException {
        public EmbeddingException(String message) {
            super(message);
        }

        public EmbeddingException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
