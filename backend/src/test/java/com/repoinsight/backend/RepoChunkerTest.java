package com.repoinsight.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class RepoChunkerTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static final AnalysisProperties ANALYSIS_PROPS = new Binder(
            new MapConfigurationPropertySource(Map.of("analysis.weights-config", "../config/weights.json")))
            .bindOrCreate("analysis", AnalysisProperties.class);

    @TempDir Path root;

    private static final Path WEIGHTS = Path.of("../config/weights.json");

    private static TestPathRule rule() throws IOException {
        return TestPathRule.load(WEIGHTS, JSON);
    }

    private static RepoChunker chunker(long maxFileBytes) throws IOException {
        return new RepoChunker(new IndexingProperties(true, 200, 2, Duration.ofMinutes(30), maxFileBytes, 32), rule());
    }

    private void write(String rel, String content) throws IOException {
        Path p = root.resolve(rel);
        Files.createDirectories(p.getParent());
        Files.writeString(p, content);
    }

    private static JsonNode result(String json) {
        return JSON.readTree(json);
    }

    private static List<String> files(RepoChunker.Chunked c) {
        return c.chunks().stream().map(RepoChunker.ChunkRow::file).distinct().collect(Collectors.toList());
    }

    @Test
    void indexesNonTestPythonFilesAndTheRootReadmeOnly() throws Exception {
        write("README.md", "# Demo\n\nA demo project.\n");
        write("docs/README.md", "not the root readme\n");
        write("src/app.py", "def run():\n    return 1\n");
        write("src/test_util.py", "def test_x():\n    pass\n");
        write("src/latest_util.py", "x = 1\n"); // latest_util does NOT start with test_; kept by the config-driven rule
        write("tests/test_a.py", "x = 1\n");
        write("testing/b.py", "x = 1\n");
        write("web/index.js", "console.log(1)\n");
        write(".git/hooks/pre.py", "x = 1\n");

        RepoChunker.Chunked chunked = chunker(1_000_000).chunk(root, result("{\"files\":[]}"));

        assertEquals(List.of("README.md", "src/app.py", "src/latest_util.py"), files(chunked));
        assertEquals(3, chunked.fileCount());
        assertEquals("# Demo\n\nA demo project.\n", chunked.readme());
    }

    /** The same 28 cases search.py is_test_path is checked against (eval/test_path_cases.json). */
    @Test
    void isTestPathMatchesAllSharedCases() throws IOException {
        ScoringConfig cfg = ScoringConfig.load(Path.of("../config/weights.json"), JSON);
        JsonNode cases = JSON.readTree(Path.of("../eval/test_path_cases.json"));
        int count = 0;
        for (JsonNode c : cases.path("cases")) {
            String path = c.path("path").asString();
            boolean expectedSkip = "skip".equals(c.path("expected").asString());
            assertEquals(expectedSkip, RepoChunker.isTestPath(path, cfg),
                    path + " (" + c.path("why").asString() + ")");
            count++;
        }
        assertEquals(28, count);
    }

    @Test
    void testPathRuleMatchesTheSharedCases() throws Exception {
        JsonNode cases = JSON.readTree(Files.readString(Path.of("../eval/test_path_cases.json")));
        RepoChunker c = chunker(1_000_000);
        int n = 0;
        for (JsonNode k : cases.path("cases")) {
            boolean skip = "skip".equals(k.path("expected").asString());
            assertEquals(skip, c.isTestPath(k.path("path").asString()),
                    k.path("path").asString() + ": " + k.path("why").asString());
            n++;
        }
        assertEquals(28, n);
    }

    @Test
    void copiesTheFilesRiskMetadataFromTheScoredResult() throws Exception {
        write("src/app.py", "def run():\n    return 1\n");
        write("src/other.py", "x = 1\n");
        JsonNode scored = result("""
                {"files":[{"path":"src/app.py","riskScore":72.5,"riskLevel":"high",
                  "ownership":[{"author":"Ann","percent":60},{"author":"Bob","percent":25},{"author":"Others","percent":15}],
                  "coChanged":["src/b.py","src/c.py"]}]}""");

        List<RepoChunker.ChunkRow> rows = chunker(1_000_000).chunk(root, scored).chunks();

        RepoChunker.ChunkRow app = rows.stream().filter(r -> r.file().equals("src/app.py")).findFirst().orElseThrow();
        assertEquals(72.5, app.riskScore());
        assertEquals("HIGH", app.riskLevel()); // the result is lowercase, code_chunks stores uppercase
        assertEquals("Ann", app.topOwner());
        assertEquals(List.of("src/b.py", "src/c.py"), app.coChanged());
        assertEquals(1, app.startLine());
        assertEquals(0, app.chunkId());

        RepoChunker.ChunkRow other = rows.stream().filter(r -> r.file().equals("src/other.py")).findFirst().orElseThrow();
        assertNull(other.riskScore());
        assertNull(other.riskLevel());
        assertNull(other.topOwner());
        assertEquals(List.of(), other.coChanged());
    }

    @Test
    void topOwnerSkipsBotsOthersAndTheBotsOnlyPlaceholder() {
        assertEquals("Bob", RepoChunker.topOwner(result(
                "{\"ownership\":[{\"author\":\"dependabot[bot]\",\"percent\":70},{\"author\":\"Bob\",\"percent\":30}]}")));
        assertNull(RepoChunker.topOwner(result("{\"ownership\":[{\"author\":\"(bots only)\",\"percent\":100}]}")));
        assertNull(RepoChunker.topOwner(result("{\"ownership\":[{\"author\":\"Others\",\"percent\":100}]}")));
        assertNull(RepoChunker.topOwner(result("{\"ownership\":[]}")));
        assertNull(RepoChunker.topOwner(null));
    }

    @Test
    void keepsOnlyTenCoChangedPartners() throws Exception {
        write("a.py", "x = 1\n");
        StringBuilder partners = new StringBuilder();
        for (int i = 0; i < 14; i++) {
            partners.append(i == 0 ? "" : ",").append("\"p").append(i).append(".py\"");
        }
        JsonNode scored = result("{\"files\":[{\"path\":\"a.py\",\"riskScore\":1,\"riskLevel\":\"low\",\"ownership\":[],"
                + "\"coChanged\":[" + partners + "]}]}");

        assertEquals(10, chunker(1_000_000).chunk(root, scored).chunks().get(0).coChanged().size());
    }

    @Test
    void skipsOversizedFilesAndWhitespaceOnlyFiles() throws Exception {
        write("big.py", "x = 1\n".repeat(100));
        write("blank.py", "\n\n   \n");
        write("small.py", "x = 1\n");

        RepoChunker.Chunked chunked = chunker(50).chunk(root, result("{}"));

        assertEquals(List.of("small.py"), files(chunked));
        assertEquals(1, chunked.fileCount());
    }

    @Test
    void doesNotFollowSymlinks() throws Exception {
        Path outside = Files.createTempFile("outside", ".py");
        try {
            Files.writeString(outside, "secret = 1\n");
            try {
                Files.createSymbolicLink(root.resolve("link.py"), outside);
            } catch (UnsupportedOperationException | IOException | SecurityException e) {
                Assumptions.abort("cannot create symlinks here: " + e);
            }
            write("real.py", "x = 1\n");

            assertEquals(List.of("real.py"), files(chunker(1_000_000).chunk(root, result("{}"))));
        } finally {
            Files.deleteIfExists(outside);
        }
    }

    @Test
    void decodesLikeChunkPyReadSource() {
        byte[] bom = {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF, 'a', '=', '1'};
        assertEquals("a=1", RepoChunker.decode(bom)); // the BOM is not part of the text

        byte[] latin1 = "# -*- coding: latin-1 -*-\nname = 'café'\n".getBytes(StandardCharsets.ISO_8859_1);
        assertTrue(RepoChunker.decode(latin1).contains("café"));

        byte[] utf8 = "name = 'café'\n".getBytes(StandardCharsets.UTF_8);
        assertEquals("name = 'café'\n", RepoChunker.decode(utf8));

        byte[] bad = {'x', '=', '\'', (byte) 0xFF, '\''};
        assertTrue(RepoChunker.decode(bad).contains("�")); // replaced, not an exception
    }
}
