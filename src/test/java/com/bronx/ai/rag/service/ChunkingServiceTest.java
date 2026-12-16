package com.bronx.ai.rag.service;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ChunkingServiceTest {

    private final ChunkingService chunkingService = new ChunkingService();

    @Test
    void returnsEmptyForNullOrBlank() {
        assertThat(chunkingService.chunk(null)).isEmpty();
        assertThat(chunkingService.chunk("   \n\t ")).isEmpty();
    }

    @Test
    void returnsSingleChunkWhenWithinLimit() {
        String text = "Standard net-30 payment terms apply to all wholesale invoices.";
        List<String> chunks = chunkingService.chunk(text, 500, 50);
        assertThat(chunks).containsExactly(text);
    }

    @Test
    void splitsLongTextWithOverlapAndValidatesArguments() {
        String sentence = "Customers with Platinum tier receive priority warehouse allocation. ";
        String longText = sentence.repeat(30);

        List<String> chunks = chunkingService.chunk(longText, 300, 60);

        assertThat(chunks.size()).isGreaterThan(3);
        assertThat(chunks).allSatisfy(c -> assertThat(c).isNotBlank());

        assertThatThrownBy(() -> chunkingService.chunk("abc", 0, 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> chunkingService.chunk("abc", 100, 100))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void makesForwardProgressEvenWithLargeOverlap() {
        String text = "Word. ".repeat(50);
        List<String> chunks = chunkingService.chunk(text, 100, 95);
        assertThat(chunks).isNotEmpty();
    }

    @Test
    void chunksKhmerAndMixedPoliciesAtKhmerDelimitersWithoutSplittingCoengClusters() {
        String khmerSentence = "អតិថិជន VIP អាចទទួលបាន Credit Limit ខ្ពស់ជាងធម្មតាសម្រាប់ SKU-100 និង Invoice ប្រចាំខែ។ ";
        String doc = khmerSentence.repeat(18);

        List<String> chunks = chunkingService.chunk(doc);

        assertThat(chunks.size()).isGreaterThan(2);
        assertThat(chunks).allSatisfy(chunk -> {
            assertThat(chunk).isNotBlank();
            assertThat(chunk.charAt(0)).isNotEqualTo('\u17D2');
            assertThat(chunk.charAt(chunk.length() - 1)).isNotEqualTo('\u17D2');
        });
    }
}
