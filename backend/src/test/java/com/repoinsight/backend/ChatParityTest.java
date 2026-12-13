package com.repoinsight.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Java retrieval and prompt against the Python reference on pytest (docs/chat-api.md section 7).
 * eval/make_chat_parity.py wrote chat-parity-pytest.json from search.py and ask.py: for the 10
 * holdout questions the cosine of the question with each of the 5431 chunks, and the top 5 that
 * search.py picks (BM25 + hybrid + per-file cap, tests excluded). This test gives the Java port the
 * same cosines and requires the same 5 chunks in the same order. The embedding model itself is not
 * compared: that needs the ONNX model and gives slightly different vectors.
 *
 * <p>No LLM and no key: only retrieval and prompt text.
 */
class ChatParityTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Path CHUNKS = Path.of("../pytest_chunks.json");
    private static final Path WEIGHTS = Path.of("../config/weights.json");

    private static JsonNode golden() throws Exception {
        try (var in = ChatParityTest.class.getResourceAsStream("/chat-parity-pytest.json")) {
            return JSON.readTree(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    private static ChunkSearcher.Chunk chunk(JsonNode c) {
        return new ChunkSearcher.Chunk(c.path("file").asString(), c.path("chunk_id").asInt(),
                c.path("startLine").asInt(), c.path("endLine").asInt(), c.path("text").asString(),
                c.path("riskLevel").isNull() ? null : c.path("riskLevel").asString(),
                c.path("topOwner").isNull() ? null : c.path("topOwner").asString(), new float[0]);
    }

    @Test
    void retrievalPicksTheSameChunksAsSearchPy() throws Exception {
        Assumptions.assumeTrue(Files.exists(CHUNKS), "pytest_chunks.json not found");
        JsonNode g = golden();
        JsonNode all = JSON.readTree(Files.readString(CHUNKS, StandardCharsets.UTF_8));
        assertEquals(g.path("chunks").asInt(), all.size());

        TestPathRule rule = TestPathRule.load(WEIGHTS, JSON);
        List<ChunkSearcher.Chunk> kept = new ArrayList<>();
        List<Integer> keptAt = new ArrayList<>();
        for (int i = 0; i < all.size(); i++) {
            ChunkSearcher.Chunk c = chunk(all.get(i));
            if (!rule.isTest(c.file())) {
                kept.add(c);
                keptAt.add(i);
            }
        }
        assertEquals(1940, kept.size(), "chunks left after the test filter (docs/chat-api.md section 7)");
        ChunkSearcher.Index index = new ChunkSearcher.Index(kept);

        int k = g.path("k").asInt();
        int maxPerFile = g.path("maxPerFile").asInt();
        double weight = g.path("bm25Weight").asDouble();
        for (JsonNode c : g.path("cases")) {
            double[] cosine = new double[kept.size()];
            for (int i = 0; i < cosine.length; i++) {
                cosine[i] = c.path("cosines").get(keptAt.get(i)).asDouble();
            }
            List<ChunkSearcher.Hit> hits = ChunkSearcher.search(index, cosine, c.path("question").asString(), k, maxPerFile, weight);
            List<String> got = hits.stream()
                    .map(h -> h.chunk().file() + ":" + h.chunk().startLine() + "-" + h.chunk().endLine()).toList();
            List<String> want = new ArrayList<>();
            for (JsonNode t : c.path("top")) {
                want.add(t.path("file").asString() + ":" + t.path("startLine").asInt() + "-" + t.path("endLine").asInt());
            }
            assertEquals(k, want.size(), c.path("id").asString() + ": the golden file lists k chunks");
            assertEquals(want, got, c.path("id").asString() + ": " + c.path("question").asString());
        }
    }

    @Test
    void promptTextMatchesAskPyCharacterForCharacter() throws Exception {
        JsonNode p = golden().path("prompt");
        List<ChunkSearcher.Chunk> chunks = new ArrayList<>();
        for (JsonNode c : p.path("chunks")) {
            chunks.add(chunk(c));
        }
        assertEquals(p.path("system").asString(), PromptBuilder.SYSTEM);
        assertEquals(p.path("user").asString(), PromptBuilder.userMessage(p.path("question").asString(), chunks));
    }
}
