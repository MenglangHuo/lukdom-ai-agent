package com.bronx.ai.rag.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.bronx.ai.rag.config.RagProperties;
import org.junit.jupiter.api.Test;
import org.springframework.ai.embedding.EmbeddingModel;

import java.util.List;
import java.util.stream.IntStream;

class EmbeddingServiceBatchTest {

    @Test
    void embedBatchAsVectorLiteralsSplitsLargeBatchesAndPreservesOrder() {
        EmbeddingModel model = mock(EmbeddingModel.class);
        when(model.embed(anyList())).thenAnswer(inv -> {
            List<String> batch = inv.getArgument(0);
            return batch.stream()
                    .map(s -> new float[] {Float.parseFloat(s.substring(1)), 0.0f})
                    .toList();
        });

        RagProperties ragProperties = new RagProperties(2, 1200, 120, 5, 20, 0.55, 4000, 2000);
        EmbeddingService service = new EmbeddingService(model, ragProperties);

        List<String> inputs = IntStream.range(0, 19).mapToObj(i -> "c" + i).toList();
        List<String> vectors = service.embedBatchAsVectorLiterals(inputs);

        assertThat(vectors).hasSize(19);
        assertThat(vectors.getFirst()).isEqualTo("[0.00000000,0.00000000]");
        assertThat(vectors.getLast()).isEqualTo("[18.00000000,0.00000000]");
        // 19 items -> batches of 8, 8, 3 = 3 calls
        verify(model, times(3)).embed(anyList());
    }
}
