package com.repoinsight.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.List;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Runs the real in-process model (loaded once, a few seconds). */
class MiniLmEmbedderTest {

    /**
     * The ONNX runtime is a native library. If it cannot load here the model tests are skipped with
     * that reason rather than reported as code failures. On Windows the usual cause is a JDK that
     * bundles a VC++ runtime older than 14.40 (bin\msvcp140.dll); use Temurin 21, see the README.
     */
    @BeforeAll
    static void requireNativeRuntime() {
        try {
            new MiniLmEmbedder().embed(List.of("warm up"));
        } catch (LinkageError e) {
            Assumptions.abort("the ONNX native runtime does not load on this JVM: " + e.getMessage());
        }
    }

    private static double dot(float[] a, float[] b) {
        double s = 0;
        for (int i = 0; i < a.length; i++) {
            s += (double) a[i] * b[i];
        }
        return s;
    }

    @Test
    void producesUnitVectorsOfTheColumnWidthAndRanksRelatedTextHigher() {
        MiniLmEmbedder embedder = new MiniLmEmbedder();
        List<float[]> v = embedder.embed(List.of(
                "how are fixtures resolved",
                "def resolve_fixture(request, name):\n    return request._fixturemanager.getfixturedefs(name)",
                "The quick brown fox jumps over the lazy dog while eating lunch on the sunny beach."));

        assertEquals(3, v.size());
        for (float[] vec : v) {
            assertEquals(embedder.dimension(), vec.length);
            assertEquals(1.0, Math.sqrt(dot(vec, vec)), 1e-4);
        }
        assertTrue(dot(v.get(0), v.get(1)) > dot(v.get(0), v.get(2)),
                "the question should be closer to the fixture code than to the fox sentence");
    }

    @Test
    void normalizeScalesToUnitLengthAndLeavesZeroAlone() {
        float[] n = MiniLmEmbedder.normalize(new float[] {3f, 4f});
        assertEquals(0.6f, n[0], 1e-6);
        assertEquals(0.8f, n[1], 1e-6);
        float[] zero = {0f, 0f};
        assertEquals(zero, MiniLmEmbedder.normalize(zero));
    }

    @Test
    void anEmptyListEmbedsToNothing() {
        assertEquals(List.of(), new MiniLmEmbedder().embed(List.of()));
    }

    @Test
    void patchMaxLengthSetsTheValueInTheJsonTree() {
        byte[] tokenizer = "{\"truncation\":{\"max_length\":128,\"strategy\":\"LongestFirst\"}}".getBytes(StandardCharsets.UTF_8);
        byte[] patched = MiniLmEmbedder.patchMaxLength(tokenizer, 256);
        String json = new String(patched, StandardCharsets.UTF_8);
        assertTrue(json.contains("\"max_length\":256") || json.contains("\"max_length\" : 256"),
                "patched JSON must contain max_length 256: " + json);
    }

    @Test
    void repeatedEmbedCallsReuseTheBoundedThreadPool() {
        MiniLmEmbedder embedder = new MiniLmEmbedder();
        // warm up — first call creates the thread pool
        embedder.embed(List.of("warm up"));

        int before = Thread.getAllStackTraces().size();
        for (int i = 0; i < 100; i++) {
            embedder.embed(List.of("batch " + i));
        }
        int after = Thread.getAllStackTraces().size();
        int growth = after - before;
        System.out.println("Thread count: before=" + before + " after=" + after + " growth=" + growth);
        // The wrapper's executor is a ThreadPoolExecutor with availableProcessors() core threads
        // and allowCoreThreadTimeOut(true). With caching, no new threads are created per call.
        assertTrue(growth <= 2,
                "thread count grew by " + growth + " over 100 embed calls — the wrapper's executor "
                + "(ThreadPoolExecutor, core=availableProcessors, allowCoreThreadTimeOut=true) "
                + "should be reused, not recreated per call");
    }

    @Test
    void patchMaxLengthThrowsWhenTruncationNodeIsMissing() {
        byte[] noTruncation = "{\"model\":{\"type\":\"BPE\"}}".getBytes(StandardCharsets.UTF_8);
        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> MiniLmEmbedder.patchMaxLength(noTruncation, 256));
        assertTrue(ex.getMessage().contains("truncation.max_length"),
                "error must name the missing node: " + ex.getMessage());
        assertTrue(ex.getMessage().contains("embed-max-seq-length"),
                "error must name the property: " + ex.getMessage());
    }
}
