package com.bronx.ai.common.util;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class KhmerTextNormalizerTest {

    @Test
    void normalizesZeroWidthSpacesNbspAndLineEndingsConsistently() {
        String wordDocText = "គោលការណ៍\u200B\u200Bលក់\u00A0SKU-101\r\nបន្ទាត់\uFEFFទី២";
        String typedChatText = "គោលការណ៍លក់ SKU-101\nបន្ទាត់ទី២";

        assertThat(KhmerTextNormalizer.normalize(wordDocText))
                .isEqualTo("គោលការណ៍\u200Bលក់ SKU-101\nបន្ទាត់ទី២");
        assertThat(KhmerTextNormalizer.normalizeForMatching(wordDocText))
                .isEqualTo(KhmerTextNormalizer.normalizeForMatching(typedChatText));
    }

    @Test
    void computesKhmerScriptRatioAndSnapsOutsideCoengOrVowelClusters() {
        String sample = "ស្តុក និង ការបញ្ជាទិញ";
        assertThat(KhmerTextNormalizer.containsKhmer(sample)).isTrue();
        assertThat(KhmerTextNormalizer.khmerRatio(sample)).isEqualTo(1.0);

        String mixed = "បង្កើត Invoice #INV-100";
        assertThat(KhmerTextNormalizer.khmerRatio(mixed)).isBetween(0.20, 0.50);

        // "ស្តុ" = ស (0), ្ (1), ត (2), ុ (3) — cutting at index 2 (after coeng '្') must snap safely
        String cluster = "ស្តុកABC";
        int safeEnd = KhmerTextNormalizer.snapSafeEnd(cluster, 2, 0);
        assertThat(safeEnd).isZero();
        assertThat(cluster.substring(safeEnd)).doesNotStartWith("\u17D2");
    }
}
