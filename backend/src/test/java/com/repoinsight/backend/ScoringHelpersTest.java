package com.repoinsight.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import tools.jackson.databind.json.JsonMapper;

class ScoringHelpersTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    // --- CodePointOrder

    @Test
    void codePointOrderIsCaseSensitiveAndPrefixFirst() {
        assertTrue(CodePointOrder.compare("B", "a") < 0);
        assertTrue(CodePointOrder.compare("a", "ab") < 0);
        assertTrue(CodePointOrder.compare("ab", "a") > 0);
        assertEquals(0, CodePointOrder.compare("same", "same"));
        assertEquals(0, CodePointOrder.compare("", ""));
        assertTrue(CodePointOrder.compare("", "a") < 0);
    }

    @Test
    void codePointOrderDiffersFromStringCompareToAboveFFFF() {
        String bmp = "～";             // U+FF5E
        String supplementary = "😀"; // U+1F600
        assertTrue(supplementary.compareTo(bmp) < 0);
        assertTrue(CodePointOrder.compare(supplementary, bmp) > 0);
        // same first code unit, different second: still by code point
        assertTrue(CodePointOrder.compare("😀", "😁") < 0);
    }

    @Test
    void codePointOrderIgnoresLocaleAndNormalization() {
        // "e" + combining acute is not folded into "é"; plain code point comparison decides
        assertTrue(CodePointOrder.compare("é", "é") < 0);
        List<String> sorted = new ArrayList<>(List.of("b", "A", "a", "B"));
        sorted.sort(CodePointOrder.INSTANCE);
        assertEquals(List.of("A", "B", "a", "b"), sorted);
    }

    // --- PyRound: Python's round() and format() round the exact binary value, ties to even

    @Test
    void roundTiesGoToEven() {
        assertEquals("30", PyRound.fixed0(30.5));
        assertEquals("32", PyRound.fixed0(31.5));
        assertEquals(0.2, PyRound.round(0.25, 1));
        assertEquals(0.12, PyRound.round(0.125, 2)); // exact tie: to even, not up
        assertEquals(0.38, PyRound.round(0.375, 2)); // exact tie: to even (8)
        assertEquals(0.3, PyRound.round(0.35, 1));   // 0.35 is stored just below 0.35
        assertEquals(2.67, PyRound.round(2.675, 2)); // 2.675 is stored just below 2.675
    }

    @Test
    void percentileIndexTruncates() {
        assertEquals(21, PyRound.percentileIndex(95, 24)); // int(0.95 * 23) = int(21.85)
        assertEquals(0, PyRound.percentileIndex(95, 1));
    }

    // --- ScoringConfig

    @Test
    void realConfigLoads() throws IOException {
        ScoringConfig c = ScoringConfig.load(Path.of("../config/weights.json"), JSON);
        assertEquals("weights-v0.1", c.version());
        assertEquals(0.4, c.churnWeight());
        assertEquals(65.0, c.highRisk());
        assertEquals(200, c.maxFilesReturned());
        assertTrue(c.sourceExtensions().contains(".py"));
        assertTrue(c.excludedDirs().contains("tests"));
    }

    @Test
    void missingKeyFailsLoading(@TempDir Path dir) throws IOException {
        String json = Files.readString(Path.of("../config/weights.json")).replace("\"maxFilesPerCommit\"", "\"renamed\"");
        Path file = dir.resolve("weights.json");
        Files.writeString(file, json);
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> ScoringConfig.load(file, JSON));
        assertTrue(e.getMessage().contains("maxFilesPerCommit"), e.getMessage());
    }

    @Test
    void scopeRulesComeFromTheConfig() throws IOException {
        ScoringConfig c = ScoringConfig.load(Path.of("../config/weights.json"), JSON);
        assertTrue(FileScorer.inScope("src/flask/app.py", c));
        assertTrue(!FileScorer.inScope("tests/test_app.py", c));      // dir
        assertTrue(!FileScorer.inScope("src/Tests/helper.py", c));    // dir, case-insensitive
        assertTrue(!FileScorer.inScope("src/test_app.py", c));        // prefix
        assertTrue(!FileScorer.inScope("src/app_test.py", c));        // suffix
        assertTrue(!FileScorer.inScope("src/conftest.py", c));        // file name
        assertTrue(!FileScorer.inScope("README.md", c));              // extension
        assertTrue(!FileScorer.inScope("src/.py", c));                // a leading dot is not an extension
        assertTrue(FileScorer.inScope("src/APP.PY", c));              // extension is lower-cased
    }
}
