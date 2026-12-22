package com.repoinsight.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class MultiLanguageIndexerTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Path WEIGHTS = Path.of("../config/weights.json");
    @TempDir Path root;

    private static TestPathRule rule() throws IOException {
        return TestPathRule.load(WEIGHTS, JSON);
    }

    private static JsonNode emptyResult() { return JSON.readTree("{\"files\":[]}"); }

    private void write(String rel, String content) throws IOException {
        Path p = root.resolve(rel);
        Files.createDirectories(p.getParent());
        Files.writeString(p, content);
    }

    private void writeBinary(String rel, byte[] content) throws IOException {
        Path p = root.resolve(rel);
        Files.createDirectories(p.getParent());
        Files.write(p, content);
    }

    private List<String> files(RepoChunker c) throws IOException {
        return c.chunk(root, emptyResult()).chunks().stream()
                .map(RepoChunker.ChunkRow::file).distinct().collect(Collectors.toList());
    }

    // --- Extension allowlist ---

    @Test
    void defaultExtensionIsPyOnly() throws Exception {
        var props = RepoChunkerTest.defaultProps(1_000_000);
        assertEquals(List.of(".py"), props.extensions());
        var chunker = new RepoChunker(props, rule());
        write("app.py", "x = 1\n");
        write("app.js", "x = 1\n");
        assertEquals(List.of("app.py"), files(chunker));
    }

    @Test
    void extensionConfigIncludesNonPyFiles() throws Exception {
        var props = new IndexingProperties(true, 200, 2, Duration.ofMinutes(30), 1_000_000, 32, 256,
                List.of(".py", ".js"), List.of("node_modules"), 200_000, 100, 5000, Duration.ofMinutes(15));
        var chunker = new RepoChunker(props, rule());
        write("app.py", "x = 1\n");
        write("app.js", "var x = 1;\n");
        var f = files(chunker);
        assertTrue(f.contains("app.py"));
        assertTrue(f.contains("app.js"));
    }

    // --- Exclude directories ---

    @Test
    void excludesDirsForNonPyButNotPy() throws Exception {
        var props = new IndexingProperties(true, 200, 2, Duration.ofMinutes(30), 1_000_000, 32, 256,
                List.of(".py", ".js"), List.of("node_modules", "build", "vendor"), 200_000, 100, 5000, Duration.ofMinutes(15));
        var chunker = new RepoChunker(props, rule());
        write("node_modules/pkg/index.js", "module.exports = 1;\n");
        write("build/out.js", "var x=1;\n");
        write("vendor/lib.js", "var y=1;\n");
        write("node_modules/pkg/helper.py", "x = 1\n"); // Python in node_modules still indexed
        write("src/app.js", "var z=1;\n");
        var f = files(chunker);
        assertFalse(f.contains("node_modules/pkg/index.js"));
        assertFalse(f.contains("build/out.js"));
        assertFalse(f.contains("vendor/lib.js"));
        assertTrue(f.contains("node_modules/pkg/helper.py"), "Python in node_modules must still be indexed");
        assertTrue(f.contains("src/app.js"));
    }

    // --- Size cap ---

    @Test
    void nonPySizeCapAppliesToNonPyOnly() throws Exception {
        var props = new IndexingProperties(true, 200, 2, Duration.ofMinutes(30), 1_000_000, 32, 256,
                List.of(".py", ".js"), List.of(), 50, 100, 5000, Duration.ofMinutes(15));
        var chunker = new RepoChunker(props, rule());
        write("big.js", "x".repeat(100) + "\n");
        write("small.js", "y\n");
        write("big.py", "x".repeat(500) + "\n"); // Python uses maxFileBytes (1MB), not 50
        var f = files(chunker);
        assertFalse(f.contains("big.js"));
        assertTrue(f.contains("small.js"));
        assertTrue(f.contains("big.py"), "Python uses maxFileBytes, not maxNonPythonFileBytes");
    }

    // --- Minified ---

    @Test
    void excludesMinifiedFiles() throws Exception {
        var props = new IndexingProperties(true, 200, 2, Duration.ofMinutes(30), 1_000_000, 32, 256,
                List.of(".py", ".js"), List.of(), 200_000, 100, 5000, Duration.ofMinutes(15));
        var chunker = new RepoChunker(props, rule());
        write("app.min.js", "var x=1;\n");
        write("bundle.js", "a".repeat(2001) + "\n");
        write("normal.js", "var x = 1;\n");
        var f = files(chunker);
        assertFalse(f.contains("app.min.js"), ".min. in name");
        assertFalse(f.contains("bundle.js"), "line over 2000 chars");
        assertTrue(f.contains("normal.js"));
    }

    // --- Lockfile ---

    @Test
    void excludesLockfiles() throws Exception {
        var props = new IndexingProperties(true, 200, 2, Duration.ofMinutes(30), 1_000_000, 32, 256,
                List.of(".py", ".json", ".yaml", ".lock"), List.of(), 200_000, 100, 5000, Duration.ofMinutes(15));
        var chunker = new RepoChunker(props, rule());
        write("package-lock.json", "{}\n");
        write("yarn.lock", "# yarn\n");
        write("pnpm-lock.yaml", "lockfileVersion: 1\n");
        write("poetry.lock", "[metadata]\n");
        write("package.json", "{\"name\":\"x\"}\n");
        var f = files(chunker);
        assertFalse(f.contains("package-lock.json"));
        assertFalse(f.contains("yarn.lock"));
        assertFalse(f.contains("pnpm-lock.yaml"));
        assertFalse(f.contains("poetry.lock"));
        assertTrue(f.contains("package.json"));
    }

    // --- Generated ---

    @Test
    void excludesGeneratedCodeByNameAndContent() throws Exception {
        var props = new IndexingProperties(true, 200, 2, Duration.ofMinutes(30), 1_000_000, 32, 256,
                List.of(".py", ".go", ".dart", ".java"), List.of(), 200_000, 100, 5000, Duration.ofMinutes(15));
        var chunker = new RepoChunker(props, rule());
        write("msg.pb.go", "package pb\n");
        write("api.generated.ts", "export {};\n"); // .ts not in extensions, so won't be found
        write("widget.g.dart", "part of 'x';\n");
        write("model_generated.java", "class X {}\n");
        write("src/Auto.java", "// DO NOT EDIT\nclass Auto {}\n");
        write("src/Real.java", "class Real {}\n");
        var f = files(chunker);
        assertFalse(f.contains("msg.pb.go"));
        assertFalse(f.contains("widget.g.dart"));
        assertFalse(f.contains("model_generated.java"));
        assertFalse(f.contains("src/Auto.java"), "generated marker in first 5 lines");
        assertTrue(f.contains("src/Real.java"));
    }

    // --- Binary ---

    @Test
    void excludesBinaryFiles() throws Exception {
        var props = new IndexingProperties(true, 200, 2, Duration.ofMinutes(30), 1_000_000, 32, 256,
                List.of(".py", ".js"), List.of(), 200_000, 100, 5000, Duration.ofMinutes(15));
        var chunker = new RepoChunker(props, rule());
        byte[] binary = new byte[]{0x76, 0x61, 0x72, 0x00, 0x78}; // "var" + NUL + "x"
        writeBinary("compiled.js", binary);
        write("normal.js", "var x = 1;\n");
        var f = files(chunker);
        assertFalse(f.contains("compiled.js"));
        assertTrue(f.contains("normal.js"));
    }

    // --- Non-Python test-like rule ---

    @Test
    void nonPyTestLikeRuleExcludesTestPaths() throws Exception {
        var props = new IndexingProperties(true, 200, 2, Duration.ofMinutes(30), 1_000_000, 32, 256,
                List.of(".py", ".js", ".java"), List.of(), 200_000, 100, 5000, Duration.ofMinutes(15));
        var chunker = new RepoChunker(props, rule());
        write("test/app.js", "test('x');\n");
        write("tests/util.js", "test('y');\n");
        write("__tests__/comp.js", "test('z');\n");
        write("spec/app.js", "test('w');\n");
        write("src/app.test.js", "test('a');\n");
        write("src/app.spec.js", "test('b');\n");
        write("src/app_test.js", "test('c');\n");
        write("src/AppTest.java", "class AppTest {}\n");
        write("src/AppTests.java", "class AppTests {}\n");
        write("src/app.js", "var x = 1;\n");
        var f = files(chunker);
        assertFalse(f.contains("test/app.js"));
        assertFalse(f.contains("tests/util.js"));
        assertFalse(f.contains("__tests__/comp.js"));
        assertFalse(f.contains("spec/app.js"));
        assertFalse(f.contains("src/app.test.js"));
        assertFalse(f.contains("src/app.spec.js"));
        assertFalse(f.contains("src/app_test.js"));
        assertFalse(f.contains("src/AppTest.java"));
        assertFalse(f.contains("src/AppTests.java"));
        assertTrue(f.contains("src/app.js"));
    }

    // --- Python files in excluded dirs are STILL indexed ---

    @Test
    void pythonFilesInExcludedDirsAreStillIndexed() throws Exception {
        var props = new IndexingProperties(true, 200, 2, Duration.ofMinutes(30), 1_000_000, 32, 256,
                List.of(".py", ".js"), List.of("node_modules", "build", "vendor"), 200_000, 100, 5000, Duration.ofMinutes(15));
        var chunker = new RepoChunker(props, rule());
        write("node_modules/pkg/util.py", "x = 1\n");
        write("build/gen.py", "y = 1\n");
        write("vendor/lib.py", "z = 1\n");
        var f = files(chunker);
        assertTrue(f.contains("node_modules/pkg/util.py"));
        assertTrue(f.contains("build/gen.py"));
        assertTrue(f.contains("vendor/lib.py"));
    }

    // --- Total cap truncation order (non-Python only) ---

    @Test
    void totalCapTruncatesNonPyInSortedOrder() throws Exception {
        var props = new IndexingProperties(true, 200, 2, Duration.ofMinutes(30), 1_000_000, 32, 256,
                List.of(".py", ".js"), List.of(), 200_000, 100, 2, Duration.ofMinutes(15)); // cap=2
        var chunker = new RepoChunker(props, rule());
        write("README.md", "# Readme\n");
        write("a.py", "x = 1\n");
        write("b.js", "var y = 1;\n");
        write("c.js", "var z = 1;\n");
        write("d.js", "var w = 1;\n");
        var chunked = chunker.chunk(root, emptyResult());
        var pyAndReadme = chunked.chunks().stream()
                .filter(r -> r.file().endsWith(".py") || r.file().equals("README.md")).count();
        var jsChunks = chunked.chunks().stream().filter(r -> r.file().endsWith(".js")).count();
        assertEquals(2, pyAndReadme, "README and Python must all be kept");
        assertTrue(jsChunks <= 2, "Non-Python chunks capped at 2, got " + jsChunks);
    }

    // --- Timeout ---

    @Test
    void checkDeadlineThrowsWhenPast() {
        long past = System.nanoTime() - 1_000_000_000L;
        assertThrows(RepoIndexer.IndexingTimeoutException.class, () -> RepoIndexer.checkDeadline(past));
    }

    @Test
    void checkDeadlineDoesNotThrowWhenFuture() {
        long future = System.nanoTime() + 60_000_000_000L;
        RepoIndexer.checkDeadline(future); // should not throw
    }

    // --- Startup validations ---

    @Test
    void startupFailsWhenMaxChunksExceedsChatMaxChunks() {
        var indexProps = new IndexingProperties(true, 200, 2, Duration.ofMinutes(30), 1_000_000, 32, 256,
                List.of(".py"), List.of(), 200_000, 100, 25000, Duration.ofMinutes(15));
        var chatProps = new ChatProperties(false, "", "http://x", List.of("m"), Duration.ofSeconds(45),
                4096, 5, 2, 0.5, 20000, 3, 10);
        var check = new IndexingStartupCheck(indexProps, chatProps);
        var ex = assertThrows(IllegalStateException.class, check::check);
        assertTrue(ex.getMessage().contains("25000"));
        assertTrue(ex.getMessage().contains("20000"));
    }

    @Test
    void startupFailsWhenTimeoutNotLessThanStalePendingAfter() {
        var indexProps = new IndexingProperties(true, 200, 2, Duration.ofMinutes(30), 1_000_000, 32, 256,
                List.of(".py"), List.of(), 200_000, 100, 5000, Duration.ofMinutes(30));
        var chatProps = new ChatProperties(false, "", "http://x", List.of("m"), Duration.ofSeconds(45),
                4096, 5, 2, 0.5, 20000, 3, 10);
        var check = new IndexingStartupCheck(indexProps, chatProps);
        assertThrows(IllegalStateException.class, check::check);
    }

    @Test
    void startupRejectsZeroTimeout() {
        var indexProps = new IndexingProperties(true, 200, 2, Duration.ofMinutes(30), 1_000_000, 32, 256,
                List.of(".py"), List.of(), 200_000, 100, 5000, Duration.ZERO);
        var chatProps = new ChatProperties(false, "", "http://x", List.of("m"), Duration.ofSeconds(45),
                4096, 5, 2, 0.5, 20000, 3, 10);
        var ex = assertThrows(IllegalStateException.class, () -> new IndexingStartupCheck(indexProps, chatProps).check());
        assertTrue(ex.getMessage().contains("app.index.timeout"));
    }

    @Test
    void startupRejectsNegativeTimeout() {
        var indexProps = new IndexingProperties(true, 200, 2, Duration.ofMinutes(30), 1_000_000, 32, 256,
                List.of(".py"), List.of(), 200_000, 100, 5000, Duration.ofSeconds(-1));
        var chatProps = new ChatProperties(false, "", "http://x", List.of("m"), Duration.ofSeconds(45),
                4096, 5, 2, 0.5, 20000, 3, 10);
        var ex = assertThrows(IllegalStateException.class, () -> new IndexingStartupCheck(indexProps, chatProps).check());
        assertTrue(ex.getMessage().contains("app.index.timeout"));
    }

    @Test
    void startupRejectsZeroMaxChunks() {
        var indexProps = new IndexingProperties(true, 200, 2, Duration.ofMinutes(30), 1_000_000, 32, 256,
                List.of(".py"), List.of(), 200_000, 100, 0, Duration.ofMinutes(15));
        var chatProps = new ChatProperties(false, "", "http://x", List.of("m"), Duration.ofSeconds(45),
                4096, 5, 2, 0.5, 20000, 3, 10);
        var ex = assertThrows(IllegalStateException.class, () -> new IndexingStartupCheck(indexProps, chatProps).check());
        assertTrue(ex.getMessage().contains("app.index.max-chunks"));
    }

    @Test
    void startupRejectsNegativeMaxChunks() {
        var indexProps = new IndexingProperties(true, 200, 2, Duration.ofMinutes(30), 1_000_000, 32, 256,
                List.of(".py"), List.of(), 200_000, 100, -1, Duration.ofMinutes(15));
        var chatProps = new ChatProperties(false, "", "http://x", List.of("m"), Duration.ofSeconds(45),
                4096, 5, 2, 0.5, 20000, 3, 10);
        var ex = assertThrows(IllegalStateException.class, () -> new IndexingStartupCheck(indexProps, chatProps).check());
        assertTrue(ex.getMessage().contains("app.index.max-chunks"));
    }

    @Test
    void startupAcceptsPositiveTimeoutAndMaxChunks() {
        var indexProps = new IndexingProperties(true, 200, 2, Duration.ofMinutes(30), 1_000_000, 32, 256,
                List.of(".py"), List.of(), 200_000, 100, 1, Duration.ofSeconds(1));
        var chatProps = new ChatProperties(false, "", "http://x", List.of("m"), Duration.ofSeconds(45),
                4096, 5, 2, 0.5, 20000, 3, 10);
        new IndexingStartupCheck(indexProps, chatProps).check(); // should not throw
    }

    @Test
    void startupSucceedsWithValidConfig() {
        var indexProps = RepoChunkerTest.defaultProps(1_000_000);
        var chatProps = new ChatProperties(false, "", "http://x", List.of("m"), Duration.ofSeconds(45),
                4096, 5, 2, 0.5, 20000, 3, 10);
        new IndexingStartupCheck(indexProps, chatProps).check(); // should not throw
    }

    // --- README size cap ---

    @Test
    void readmeLargerThanMaxFileBytesIsSkipped() throws Exception {
        var props = new IndexingProperties(true, 200, 2, Duration.ofMinutes(30), 50, 32, 256,
                List.of(".py"), List.of(), 200_000, 100, 5000, Duration.ofMinutes(15));
        var chunker = new RepoChunker(props, rule());
        write("README.md", "x".repeat(100) + "\n"); // > 50 bytes
        write("small.py", "x = 1\n");
        var f = files(chunker);
        assertFalse(f.contains("README.md"), "README over maxFileBytes must be skipped");
        assertTrue(f.contains("small.py"));
    }

    // --- Generated marker precision ---

    @Test
    void generatedMarkerDoesNotMatchGeneratedAtOrRegenerate() throws Exception {
        var props = new IndexingProperties(true, 200, 2, Duration.ofMinutes(30), 1_000_000, 32, 256,
                List.of(".py", ".js"), List.of(), 200_000, 100, 5000, Duration.ofMinutes(15));
        var chunker = new RepoChunker(props, rule());
        write("metrics.js", "// generatedAt: 2024-01-01\nvar x = 1;\n");
        write("cache.js", "// regenerate cache on deploy\nvar y = 1;\n");
        var f = files(chunker);
        assertTrue(f.contains("metrics.js"), "generatedAt must not trigger exclusion");
        assertTrue(f.contains("cache.js"), "regenerate must not trigger exclusion");
    }

    @Test
    void generatedMarkerMatchesRealProtocHeader() throws Exception {
        var props = new IndexingProperties(true, 200, 2, Duration.ofMinutes(30), 1_000_000, 32, 256,
                List.of(".py", ".go"), List.of(), 200_000, 100, 5000, Duration.ofMinutes(15));
        var chunker = new RepoChunker(props, rule());
        write("api.go", "// Code generated by protoc. DO NOT EDIT.\npackage api\n");
        write("real.go", "package real\n");
        var f = files(chunker);
        assertFalse(f.contains("api.go"), "real protoc header must be excluded");
        assertTrue(f.contains("real.go"));
    }

    // --- Deterministic order: README first, then sorted; tiny cap ---

    @Test
    void tinyCap_readmeAndPyKeptNonPyCutInSortedOrder() throws Exception {
        var props = new IndexingProperties(true, 200, 2, Duration.ofMinutes(30), 1_000_000, 32, 256,
                List.of(".py", ".js"), List.of(), 200_000, 100, 1, Duration.ofMinutes(15)); // cap=1
        var chunker = new RepoChunker(props, rule());
        write("README.md", "# Hi\n");
        write("a.py", "a = 1\n");
        write("b.js", "var b = 1;\n");
        write("c.js", "var c = 1;\n");
        var chunked = chunker.chunk(root, emptyResult());
        var chunkFiles = chunked.chunks().stream().map(RepoChunker.ChunkRow::file).toList();
        assertTrue(chunkFiles.contains("README.md"), "README must be kept");
        assertTrue(chunkFiles.contains("a.py"), "Python must be kept");
        var jsCount = chunkFiles.stream().filter(f -> f.endsWith(".js")).count();
        assertEquals(1, jsCount, "Only 1 JS chunk should survive the cap");
    }

    // --- Chunk cap applies only to non-Python chunks ---

    @Test
    void chunkCapDoesNotTruncatePythonOnlyRepo() throws Exception {
        var props = new IndexingProperties(true, 200, 2, Duration.ofMinutes(30), 1_000_000, 32, 256,
                List.of(".py"), List.of(), 200_000, 100, 2, Duration.ofMinutes(15)); // cap=2
        var chunker = new RepoChunker(props, rule());
        write("a.py", "x = 1\n");
        write("b.py", "y = 2\n");
        write("c.py", "z = 3\n");
        write("d.py", "w = 4\n");
        var chunked = chunker.chunk(root, emptyResult());
        assertEquals(4, chunked.chunks().size(), "Python chunks must never be capped");
    }

    @Test
    void chunkCapTruncatesOnlyNonPythonInMixedInput() throws Exception {
        var props = new IndexingProperties(true, 200, 2, Duration.ofMinutes(30), 1_000_000, 32, 256,
                List.of(".py", ".js"), List.of(), 200_000, 100, 2, Duration.ofMinutes(15)); // cap=2
        var chunker = new RepoChunker(props, rule());
        write("a.py", "x = 1\n");
        write("b.py", "y = 2\n");
        write("c.js", "var a = 1;\n");
        write("d.js", "var b = 2;\n");
        write("e.js", "var c = 3;\n");
        var chunked = chunker.chunk(root, emptyResult());
        var pyCount = chunked.chunks().stream().filter(r -> r.file().endsWith(".py")).count();
        var jsCount = chunked.chunks().stream().filter(r -> r.file().endsWith(".js")).count();
        assertEquals(2, pyCount, "All Python chunks must be kept");
        assertTrue(jsCount <= 2, "Non-Python chunks must be capped at " + 2 + ", got " + jsCount);
    }

    @Test
    void chunkCapTruncatesNonPythonOnlyInput() throws Exception {
        var props = new IndexingProperties(true, 200, 2, Duration.ofMinutes(30), 1_000_000, 32, 256,
                List.of(".py", ".js"), List.of(), 200_000, 100, 2, Duration.ofMinutes(15)); // cap=2
        var chunker = new RepoChunker(props, rule());
        write("a.js", "var a = 1;\n");
        write("b.js", "var b = 2;\n");
        write("c.js", "var c = 3;\n");
        write("d.js", "var d = 4;\n");
        var chunked = chunker.chunk(root, emptyResult());
        assertTrue(chunked.chunks().size() <= 2, "Non-Python-only input must be capped at 2, got " + chunked.chunks().size());
    }

    // --- isTestPath unchanged on corpus ---

    @Test
    void isTestPathResultsUnchangedOnCorpus() throws Exception {
        JsonNode cases = JSON.readTree(Files.readString(Path.of("../eval/test_path_cases.json")));
        var chunker = new RepoChunker(RepoChunkerTest.defaultProps(1_000_000), rule());
        for (JsonNode k : cases.path("cases")) {
            boolean skip = "skip".equals(k.path("expected").asString());
            assertEquals(skip, chunker.isTestPath(k.path("path").asString()),
                    k.path("path").asString());
        }
    }
}
