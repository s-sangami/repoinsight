package com.repoinsight.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Verifies that truncation follows the configured embed-max-seq-length property:
 * a text with ~400 word pieces gets the same vector as its first 256 pieces at 256,
 * and as its first 128 at 128.
 */
class EmbeddingTruncationTest {

    @BeforeAll
    static void requireNativeRuntime() {
        try {
            new MiniLmEmbedder().embed(List.of("warm up"));
        } catch (LinkageError e) {
            Assumptions.abort("ONNX runtime: " + e.getMessage());
        }
    }

    private static double cosine(float[] a, float[] b) {
        double dot = 0;
        for (int i = 0; i < a.length; i++) dot += (double) a[i] * b[i];
        return dot; // already L2-normalised
    }

    private static String longText() {
        // ~400 word pieces: repeat a varied sentence many times
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 50; i++) {
            sb.append("The pytest framework provides fixtures, parametrize, and assertion introspection. ");
        }
        return sb.toString();
    }

    @Test
    void longTextAt256EqualsFirst256WordPiecesAndDiffersFrom128() {
        String full = longText();
        // Build a prefix that fits in 256 word pieces but not the full text.
        // The tokenizer does subwords, but for plain repeated words whitespace-split
        // tokens approximate word pieces closely enough.
        String[] words = full.split("\\s+");
        StringBuilder prefix = new StringBuilder();
        for (int i = 0; i < Math.min(256, words.length); i++) {
            if (i > 0) prefix.append(' ');
            prefix.append(words[i]);
        }

        MiniLmEmbedder at256 = new MiniLmEmbedder(256);
        MiniLmEmbedder at128 = new MiniLmEmbedder(128);

        float[] vFull256 = at256.embed(List.of(full)).get(0);
        float[] vPrefix256 = at256.embed(List.of(prefix.toString())).get(0);
        float[] vFull128 = at128.embed(List.of(full)).get(0);

        double cosFullVsPrefix = cosine(vFull256, vPrefix256);
        double cosFullVs128 = cosine(vFull256, vFull128);

        assertEquals(1.0, cosFullVsPrefix, 1e-4,
                "full text at max 256 should equal its first 256 word pieces, got cosine=" + cosFullVsPrefix);
        assertTrue(cosFullVs128 < 0.999,
                "full text at 256 should differ from full text at 128, got cosine=" + cosFullVs128);
    }

    @Test
    void truncationAt128DiffersFromTruncationAt256OnLongText() {
        MiniLmEmbedder at128 = new MiniLmEmbedder(128);
        MiniLmEmbedder at256 = new MiniLmEmbedder(256);
        String text = longText();

        float[] v128 = at128.embed(List.of(text)).get(0);
        float[] v256 = at256.embed(List.of(text)).get(0);

        double cos = cosine(v128, v256);
        System.out.println("cosine(128-trunc, 256-trunc) on 400wp text = " + cos);
        // They see different amounts of text, so they should differ meaningfully
        assertTrue(cos < 0.999, "128 and 256 truncation should produce different vectors for a 400wp text, got cosine=" + cos);
        assertTrue(cos > 0.5, "they should still be related, got cosine=" + cos);
    }

    @Test
    void truncationAt256MatchesTruncationAt256OnShortText() {
        MiniLmEmbedder at128 = new MiniLmEmbedder(128);
        MiniLmEmbedder at256 = new MiniLmEmbedder(256);
        String shortText = "How are fixtures resolved?";

        float[] v128 = at128.embed(List.of(shortText)).get(0);
        float[] v256 = at256.embed(List.of(shortText)).get(0);

        double cos = cosine(v128, v256);
        System.out.println("cosine(128-trunc, 256-trunc) on short text = " + cos);
        // Short text fits in both windows → identical vectors
        assertEquals(1.0, cos, 1e-4, "short text should have identical embeddings at 128 and 256");
    }
}
