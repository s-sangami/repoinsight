package com.repoinsight.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

/** The small pieces of the chat endpoint: startup check, index cache, citation rewrite, BM25 tokens. */
class ChatSupportTest {

    private static ChatProperties props(String key, List<String> models) {
        return new ChatProperties(true, key, "http://localhost/", models, Duration.ofSeconds(5), 4096, 5, 2, 0.5, 100, 3, 10);
    }

    // --- startup check ---

    @Test
    void startupFailsWithAClearMessageWhenTheKeyIsMissing() {
        for (String key : new String[] {"", "   ", null}) {
            IllegalStateException e = assertThrows(IllegalStateException.class,
                    () -> new ChatStartupCheck(props(key, List.of("m"))).check());
            assertTrue(e.getMessage().contains("GEMINI_API_KEY"));
        }
    }

    @Test
    void startupPassesWithAKeyAndModels() {
        new ChatStartupCheck(props("placeholder", List.of("m"))).check();
        assertThrows(IllegalStateException.class, () -> new ChatStartupCheck(props("placeholder", List.of())).check());
    }

    @Test
    void thePropertiesNeverPrintTheKey() {
        assertFalse(props("super-secret-placeholder", List.of("m")).toString().contains("super-secret-placeholder"));
    }

    // --- index cache ---

    private static ChunkSearcher.Index index() {
        return new ChunkSearcher.Index(List.of());
    }

    @Test
    void cacheLoadsOncePerKeyAndDropsOlderCommitsOfTheSameRepo() {
        ChatIndexCache cache = new ChatIndexCache(3);
        AtomicInteger loads = new AtomicInteger();
        ChunkSearcher.Index first = cache.get("a/b", "sha1", () -> { loads.incrementAndGet(); return index(); });
        assertSame(first, cache.get("a/b", "sha1", () -> { loads.incrementAndGet(); return index(); }));
        assertEquals(1, loads.get());
        cache.get("a/b", "sha2", () -> { loads.incrementAndGet(); return index(); });
        assertEquals(1, cache.size(), "the new commit replaces the old one");
        assertEquals(2, loads.get());
    }

    @Test
    void cacheEvictsTheLeastRecentlyUsedRepoWhenFull() {
        ChatIndexCache cache = new ChatIndexCache(2);
        AtomicInteger loads = new AtomicInteger();
        for (String repo : new String[] {"r1", "r2"}) {
            cache.get(repo, "s", () -> { loads.incrementAndGet(); return index(); });
        }
        cache.get("r1", "s", () -> { loads.incrementAndGet(); return index(); }); // r1 is now the newest
        cache.get("r3", "s", () -> { loads.incrementAndGet(); return index(); }); // evicts r2
        assertEquals(2, cache.size());
        assertEquals(3, loads.get());
        cache.get("r2", "s", () -> { loads.incrementAndGet(); return index(); });
        assertEquals(4, loads.get(), "r2 had been evicted");
    }

    // --- citations and tokens ---

    @Test
    void citationsInTheModelsOwnStyleBecomePlainBrackets() {
        assertEquals("a[1] b[2] c[3] d[4] e[5]",
                PromptBuilder.normalizeCitations("a【1†L5-L9】 b【2】 c【 3 † x 】 d[4†L1-2] e[5]"));
        assertEquals("plain [1][3] stays", PromptBuilder.normalizeCitations("plain [1][3] stays"));
    }

    @Test
    void tokensKeepTheWholeIdentifierAndItsParts() {
        assertEquals(List.of("get_active", "get", "active", "fixturedef", "fixture", "def", "name"),
                Bm25.tokenize("get_active FixtureDef name"));
        assertEquals(List.of("fixtures", "resolved"), Bm25.queryTerms("How are the fixtures resolved? a"));
    }
}
