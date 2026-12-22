package com.repoinsight.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class RepoChunkerTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @TempDir Path root;

    private static final Path WEIGHTS = Path.of("../config/weights.json");

    private static TestPathRule rule() throws IOException {
        return TestPathRule.load(WEIGHTS, JSON);
    }

    static IndexingProperties defaultProps(long maxFileBytes) {
        return new IndexingProperties(true, 200, 2, Duration.ofMinutes(30), maxFileBytes, 32, 256,
                List.of(".py"), List.of("node_modules", "dist", "build", "target", "vendor", ".venv", "venv",
                ".next", "out", "coverage", ".gradle", ".idea", "__pycache__"),
                200_000, 100, 5000, Duration.ofMinutes(15));
    }

    private static RepoChunker chunker(long maxFileBytes) throws IOException {
        return new RepoChunker(defaultProps(maxFileBytes), rule());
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
        write("src/latest_util.py", "x = 1\n"); // "latest_util" contains "test_", so search.py's rule calls it a test file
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
    void readmeOverMaxFileBytesIsSkipped() throws Exception {
        write("README.md", "x".repeat(200));
        write("small.py", "x = 1\n");

        RepoChunker.Chunked chunked = chunker(100).chunk(root, result("{\"files\":[]}"));

        assertEquals(List.of("small.py"), files(chunked));
        assertNull(chunked.readme());
    }

    @Test
    void generatedAtInLine1DoesNotExcludeTheFile() throws Exception {
        IndexingProperties props = defaultProps(1_000_000);
        props = new IndexingProperties(props.enabled(), props.maxChunkTokens(), props.keepCommits(),
                props.stalePendingAfter(), props.maxFileBytes(), props.embedBatchSize(), props.embedMaxSeqLength(),
                List.of(".py", ".go"), props.excludeDirs(),
                props.maxNonPythonFileBytes(), props.nonPythonChunkTokens(), props.maxChunks(), props.timeout());
        RepoChunker c = new RepoChunker(props, rule());

        write("lib/stamp.go", "package lib\n\nvar generatedAt = time.Now()\n");
        write("lib/proto.go", "// Code generated by protoc. DO NOT EDIT.\npackage lib\n");

        RepoChunker.Chunked chunked = c.chunk(root, result("{\"files\":[]}"));

        List<String> indexed = files(chunked);
        assertTrue(indexed.contains("lib/stamp.go"), "generatedAt in code should not exclude the file");
        assertFalse(indexed.contains("lib/proto.go"), "real generated header should exclude the file");
    }

    @Test
    void chunkCapLogsWarningWhenNonPyCapReached() throws Exception {
        IndexingProperties props = new IndexingProperties(true, 200, 2, java.time.Duration.ofMinutes(30), 1_000_000, 32, 256,
                List.of(".py", ".js"), List.of("node_modules", "dist", "build", "target", "vendor", ".venv", "venv",
                ".next", "out", "coverage", ".gradle", ".idea", "__pycache__"),
                200_000, 100, 2, java.time.Duration.ofMinutes(15)); // maxChunks=2
        RepoChunker c = new RepoChunker(props, rule());

        write("README.md", "# Hello\n");
        write("a.py", "x = 1\n");
        write("b.js", "var y = 2;\n");
        write("c.js", "var z = 3;\n");
        write("d.js", "var w = 4;\n");

        ch.qos.logback.classic.Logger logger =
                (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(RepoChunker.class);
        ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent> logs =
                new ch.qos.logback.core.read.ListAppender<>();
        logs.start();
        logger.addAppender(logs);
        try {
            RepoChunker.Chunked chunked = c.chunk(root, result("{\"files\":[]}"));

            long pyAndReadme = chunked.chunks().stream()
                    .filter(r -> r.file().endsWith(".py") || r.file().equals("README.md")).count();
            long jsCount = chunked.chunks().stream().filter(r -> r.file().endsWith(".js")).count();
            assertEquals(2, pyAndReadme, "README and Python must be kept");
            assertTrue(jsCount <= 2, "JS capped at 2, got " + jsCount);
            assertTrue(logs.list.stream().anyMatch(e ->
                    e.getLevel() == ch.qos.logback.classic.Level.WARN
                    && e.getFormattedMessage().contains("cap reached")));
        } finally {
            logger.detachAppender(logs);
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
