package com.bronx.ai.rag.service;

import com.bronx.ai.provider.config.AiProviderConfiguration.ManagedDelegatingModel;
import com.bronx.ai.provider.service.ModelRoutingService;
import com.bronx.ai.provider.service.ProviderClientRegistry;
import com.bronx.ai.rag.config.RagProperties;
import com.bronx.ai.security.context.TenantContextHolder;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * Generates vector embeddings via Spring AI {@link EmbeddingModel} and formats them
 * into pgvector text literals while enforcing expected dimensionality.
 *
 * <p>Resolves tenant-configured or platform-default embedding providers dynamically via
 * {@link ModelRoutingService} and {@link ProviderClientRegistry}.</p>
 *
 * <p>Callers must NEVER hold an open database transaction across calls to this service.</p>
 */
@Service
public class EmbeddingService {

    private static final Logger log = LoggerFactory.getLogger(EmbeddingService.class);
    private static final int MAX_EMBED_BATCH_SIZE = 8;

    private final EmbeddingModel embeddingModel;
    private final int expectedDimensions;
    private final ProviderClientRegistry clientRegistry;
    private final ModelRoutingService modelRoutingService;

    public EmbeddingService(EmbeddingModel embeddingModel, RagProperties ragProperties) {
        this(embeddingModel, ragProperties, null, null);
    }

    @Autowired
    public EmbeddingService(
            EmbeddingModel embeddingModel,
            RagProperties ragProperties,
            ObjectProvider<ProviderClientRegistry> clientRegistryProvider,
            ObjectProvider<ModelRoutingService> modelRoutingServiceProvider
    ) {
        this.embeddingModel = Objects.requireNonNull(embeddingModel, "embeddingModel");
        this.expectedDimensions = Objects.requireNonNull(ragProperties, "ragProperties").embeddingDimensions();
        this.clientRegistry = clientRegistryProvider != null ? clientRegistryProvider.getIfAvailable() : null;
        this.modelRoutingService = modelRoutingServiceProvider != null
                ? modelRoutingServiceProvider.getIfAvailable()
                : null;
    }

    /**
     * Embeds a single text input and returns its validated pgvector literal representation.
     */
    public String embedAsVectorLiteral(String text) {
        if (text == null || text.isBlank()) {
            throw new IllegalArgumentException("Cannot embed blank text");
        }
        try {
            float[] vector = resolveEmbeddingModel().embed(text);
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
            EmbeddingModel model = resolveEmbeddingModel();
            List<String> result = new java.util.ArrayList<>(texts.size());
            for (int start = 0; start < texts.size(); start += MAX_EMBED_BATCH_SIZE) {
                int end = Math.min(start + MAX_EMBED_BATCH_SIZE, texts.size());
                List<String> subBatch = texts.subList(start, end);
                List<float[]> vectors = model.embed(subBatch);
                if (vectors.size() != subBatch.size()) {
                    throw new EmbeddingException(
                            "Embedding provider returned "
                                    + vectors.size()
                                    + " vectors for " + subBatch.size() + " inputs");
                }
                for (float[] vector : vectors) {
                    result.add(toVectorLiteral(vector));
                }
            }
            return List.copyOf(result);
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

    private EmbeddingModel resolveEmbeddingModel() {
        if (!(embeddingModel instanceof ManagedDelegatingModel)) {
            return embeddingModel;
        }
        if (clientRegistry != null && modelRoutingService != null && TenantContextHolder.isPresent()) {
            long companyId = TenantContextHolder.get().companyId();
            var route = modelRoutingService.resolveEmbeddingRoute(companyId);
            return clientRegistry.getEmbeddingModel(route.providerType(), route.modelName());
        }
        return embeddingModel;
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
