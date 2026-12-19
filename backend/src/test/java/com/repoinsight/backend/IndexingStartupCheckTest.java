package com.repoinsight.backend;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.Test;

class IndexingStartupCheckTest {

    private static final ChatProperties CHAT = new ChatProperties(false, "", "http://x", List.of("m"),
            Duration.ofSeconds(45), 4096, 5, 2, 0.5, 20000, 3, 10);

    private static IndexingProperties props(int embedMaxSeqLength) {
        return new IndexingProperties(true, 200, 2, Duration.ofMinutes(30), 1048576, 32, embedMaxSeqLength,
                List.of(".py"), List.of("node_modules"), 200_000, 100, 5000, Duration.ofMinutes(15));
    }

    @Test
    void rejectsEmbedMaxSeqLengthBelowOne() {
        for (int bad : new int[] {0, -1}) {
            IllegalStateException e = assertThrows(IllegalStateException.class,
                    () -> new IndexingStartupCheck(props(bad), CHAT).check());
            assertTrue(e.getMessage().contains("app.index.embed-max-seq-length"));
        }
    }

    @Test
    void rejectsEmbedMaxSeqLengthAbove510() {
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> new IndexingStartupCheck(props(511), CHAT).check());
        assertTrue(e.getMessage().contains("app.index.embed-max-seq-length"));
    }

    @Test
    void acceptsValidBoundaryValues() {
        assertDoesNotThrow(() -> new IndexingStartupCheck(props(1), CHAT).check());
        assertDoesNotThrow(() -> new IndexingStartupCheck(props(510), CHAT).check());
    }
}
