package com.repoinsight.backend;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;

import org.junit.jupiter.api.Test;

class IndexingStartupCheckTest {

    private static IndexingProperties props(int embedMaxSeqLength) {
        return new IndexingProperties(true, 200, 2, Duration.ofMinutes(30), 1048576, 32, embedMaxSeqLength);
    }

    @Test
    void rejectsEmbedMaxSeqLengthBelowOne() {
        for (int bad : new int[] {0, -1}) {
            IllegalStateException e = assertThrows(IllegalStateException.class,
                    () -> new IndexingStartupCheck(props(bad)).check());
            assertTrue(e.getMessage().contains("app.index.embed-max-seq-length"));
        }
    }

    @Test
    void rejectsEmbedMaxSeqLengthAbove510() {
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> new IndexingStartupCheck(props(511)).check());
        assertTrue(e.getMessage().contains("app.index.embed-max-seq-length"));
    }

    @Test
    void acceptsValidBoundaryValues() {
        assertDoesNotThrow(() -> new IndexingStartupCheck(props(1)).check());
        assertDoesNotThrow(() -> new IndexingStartupCheck(props(510)).check());
    }
}
