package com.repoinsight.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class PythonChunkerTest {

    private static String joined(List<PythonChunker.Chunk> chunks) {
        StringBuilder sb = new StringBuilder();
        chunks.forEach(c -> sb.append(c.text()));
        return sb.toString();
    }

    @Test
    void countsTokensLikeThePythonRegex() {
        // \w+ is one token, every other non-space character is one
        assertEquals(0, PythonChunker.countTokens("  \n\t"));
        assertEquals(1, PythonChunker.countTokens("hello_world2"));
        assertEquals(6, PythonChunker.countTokens("def f(x):")); // def f ( x ) :
        assertEquals(1, PythonChunker.countTokens("naïve")); // non-ASCII letters are word characters
        assertEquals(2, PythonChunker.countTokens("a b")); // no-break space separates words
    }

    @Test
    void splitsLinesLikePythonSplitlines() {
        assertEquals(List.of("a\r\n", "b\n", "c\r", "d\f", "e"), PythonChunker.splitLines("a\r\nb\nc\rd\fe"));
        assertEquals(List.of(), PythonChunker.splitLines(""));
    }

    @Test
    void emptyFileHasNoChunks() {
        assertEquals(List.of(), PythonChunker.chunk("", 200, true));
    }

    @Test
    void smallFileIsOneChunk() {
        String src = "import os\n\n\ndef f():\n    return os.getcwd()\n";
        List<PythonChunker.Chunk> chunks = PythonChunker.chunk(src, 200, true);
        assertEquals(1, chunks.size());
        assertEquals(1, chunks.get(0).startLine());
        assertEquals(5, chunks.get(0).endLine());
        assertEquals(src, chunks.get(0).text());
    }

    @Test
    void splitsAtFunctionBoundariesAndIncludesDecorators() {
        String src = "import os\n\n"
                + "def a():\n    return 1\n\n"
                + "@decorator(arg)\n@other\ndef b():\n    return 2\n";
        List<PythonChunker.Chunk> chunks = PythonChunker.chunk(src, 20, true);
        assertEquals(src, joined(chunks));
        // the second chunk must start at the first decorator, not at "def b"
        PythonChunker.Chunk last = chunks.get(chunks.size() - 1);
        assertTrue(last.text().startsWith("@decorator(arg)"), last.text());
        assertEquals(6, last.startLine());
        assertEquals(9, last.endLine());
    }

    @Test
    void bigClassIsSplitOnItsMethods() {
        StringBuilder sb = new StringBuilder("class Big:\n    \"\"\"doc\"\"\"\n\n");
        for (int i = 0; i < 4; i++) {
            sb.append("    def m").append(i).append("(self):\n");
            sb.append("        return ").append(i).append(" + 1 + 2 + 3\n\n");
        }
        String src = sb.toString();
        List<PythonChunker.Chunk> chunks = PythonChunker.chunk(src, 16, true);
        assertEquals(src, joined(chunks));
        assertTrue(chunks.size() >= 3, "expected the class to be cut at methods, got " + chunks.size());
        for (PythonChunker.Chunk c : chunks) {
            assertTrue(PythonChunker.countTokens(c.text()) <= 16, c.text());
        }
    }

    @Test
    void stringsAndBracketsDoNotFakeBoundaries() {
        // "def" at column 0 inside a triple-quoted string and a multi-line call are not blocks
        String src = "TEXT = \"\"\"\ndef not_a_function():\n    pass\n\"\"\"\n\nvalue = call(\n1,\n2,\n)\n\n"
                + "def real():\n    return 1\n";
        List<PythonChunker.Chunk> chunks = PythonChunker.chunk(src, 12, true);
        assertEquals(src, joined(chunks));
        for (PythonChunker.Chunk c : chunks) {
            // no chunk may begin inside the string or the call
            assertTrue(!c.text().startsWith("def not_a_function") && !c.text().startsWith("1,"), c.text());
        }
    }

    @Test
    void oneLongLineStaysWhole() {
        String src = "x = [" + "1, ".repeat(300) + "1]\n";
        List<PythonChunker.Chunk> chunks = PythonChunker.chunk(src, 50, true);
        assertEquals(1, chunks.size());
        assertEquals(src, chunks.get(0).text());
    }

    @Test
    void unbalancedSourceFallsBackToLineSplitting() {
        String src = "def a(:\n    x = (1,\n" + "    y = 2\n".repeat(30);
        List<PythonChunker.Chunk> chunks = PythonChunker.chunk(src, 20, true);
        assertEquals(src, joined(chunks));
        assertTrue(chunks.size() > 1);
    }

    @Test
    void plainTextIsSplitByLinesAndRebuilds() {
        String readme = "# Title\n\n" + "Some words on a line here.\n".repeat(60);
        List<PythonChunker.Chunk> chunks = PythonChunker.chunk(readme, 40, false);
        assertEquals(readme, joined(chunks));
        assertTrue(chunks.size() > 1);
        assertEquals(1, chunks.get(0).startLine());
    }

    /**
     * The chunks Python's chunk.py wrote for pytest (pytest_chunks.json at the repo root) are the
     * reference. Each file is rebuilt from its chunks (they are exact slices) and chunked again here;
     * every chunk's lines and text must match.
     */
    @Test
    void matchesChunkPyOnPytest() throws Exception {
        Path golden = Path.of("../pytest_chunks.json");
        Assumptions.assumeTrue(Files.isRegularFile(golden), "pytest_chunks.json not found");

        JsonNode all = JsonMapper.builder().build().readTree(golden.toFile());
        Map<String, List<JsonNode>> byFile = new LinkedHashMap<>();
        for (JsonNode c : all) {
            byFile.computeIfAbsent(c.get("file").asString(), k -> new ArrayList<>()).add(c);
        }

        int files = 0;
        int chunks = 0;
        List<String> mismatches = new ArrayList<>();
        for (Map.Entry<String, List<JsonNode>> e : byFile.entrySet()) {
            List<JsonNode> expected = e.getValue();
            expected.sort((a, b) -> Integer.compare(a.get("chunk_id").asInt(), b.get("chunk_id").asInt()));
            StringBuilder source = new StringBuilder();
            expected.forEach(c -> source.append(c.get("text").asString()));

            List<PythonChunker.Chunk> actual = PythonChunker.chunk(source.toString(), 200, true);
            files++;
            chunks += expected.size();
            if (!sameChunks(expected, actual)) {
                mismatches.add(e.getKey() + " (expected " + expected.size() + " chunks, got " + actual.size() + ")");
            }
        }
        assertTrue(mismatches.isEmpty(), mismatches.size() + " of " + files + " files differ from chunk.py ("
                + chunks + " chunks): " + mismatches.subList(0, Math.min(15, mismatches.size())));
    }

    private static boolean sameChunks(List<JsonNode> expected, List<PythonChunker.Chunk> actual) {
        if (expected.size() != actual.size()) {
            return false;
        }
        for (int i = 0; i < expected.size(); i++) {
            JsonNode x = expected.get(i);
            PythonChunker.Chunk a = actual.get(i);
            if (x.get("startLine").asInt() != a.startLine() || x.get("endLine").asInt() != a.endLine()
                    || !x.get("text").asString().equals(a.text())) {
                return false;
            }
        }
        return true;
    }
}
