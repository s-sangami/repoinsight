package com.repoinsight.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import tools.jackson.databind.json.JsonMapper;

/**
 * Ordering of the returned files when everything but the path is equal. Each history below has
 * several files that change together in the same six commits by the same author, so they get the
 * same churn, partners, owners and risk, and only the path order is left to decide.
 *
 * <p>The black/flask/requests fixtures have no mixed-case paths and none above U+FFFF, so these cases
 * are synthetic.
 */
class ScoringOrderTest {

    private static ScoringConfig config;

    @BeforeAll
    static void loadConfig() throws IOException {
        config = ScoringConfig.load(Path.of("../config/weights.json"), JsonMapper.builder().build());
    }

    @Test
    void tieAtTheCutoffIsDecidedByPathAlone() {
        List<String> all = List.of("src/d.py", "src/b.py", "src/c.py", "src/a.py");
        ScoringConfig cut = config.withMaxFilesReturned(2);

        Map<String, Object> body = build(all, cut);

        assertEquals(List.of("src/a.py", "src/b.py"), returnedPaths(body));
        Map<?, ?> summary = (Map<?, ?>) body.get("summary");
        assertEquals(4, summary.get("filesScored"));
        assertEquals(2, summary.get("filesReturned"));
    }

    @Test
    void equalRiskIsOrderedByChurnBeforePath() {
        FileScorer.ScoredFile fewer = scored("src/a.py", 50.0, 5);
        FileScorer.ScoredFile more = scored("src/b.py", 50.0, 9);
        FileScorer.ScoredFile higher = scored("src/z.py", 60.0, 1);

        List<String> order = new ArrayList<>(List.of(fewer, more, higher)).stream()
                .sorted(FrontendResultBuilder.RETURN_ORDER).map(FileScorer.ScoredFile::path).toList();

        assertEquals(List.of("src/z.py", "src/b.py", "src/a.py"), order);
    }

    @Test
    void mixedCasePathsSortUppercaseFirst() {
        List<String> all = List.of("src/a.py", "src/B.py", "src/Z/m.py", "src/b.py");

        Map<String, Object> body = build(all, config);

        // code points: 'B' (66) < 'Z' (90) < 'a' (97) < 'b' (98); a case-insensitive order would start with a
        List<String> expected = List.of("src/B.py", "src/Z/m.py", "src/a.py", "src/b.py");
        assertEquals(expected, returnedPaths(body));
        // coChanged ties (same Jaccard, same commits together) are broken by the same order
        assertEquals(List.of("src/B.py", "src/Z/m.py", "src/b.py"), coChanged(body, "src/a.py"));
    }

    @Test
    void characterAboveFFFFSortsAfterOneBelowIt() {
        String emoji = "src/a😀.py";   // U+1F600, a surrogate pair in UTF-16
        String fullwidthTilde = "src/a～.py"; // U+FF5E
        String eAcute = "src/aé.py";
        // the trap: UTF-16 code units put the surrogate pair (D83D) before U+FF5E
        assertTrue(emoji.compareTo(fullwidthTilde) < 0, "String.compareTo orders by UTF-16 unit");

        Map<String, Object> body = build(List.of(emoji, fullwidthTilde, "src/a.py", eAcute), config);

        assertEquals(List.of("src/a.py", eAcute, fullwidthTilde, emoji), returnedPaths(body));
        assertEquals(List.of(eAcute, fullwidthTilde, emoji), coChanged(body, "src/a.py"));
    }

    // --- helpers

    private static Map<String, Object> build(List<String> paths, ScoringConfig cfg) {
        List<ScoringHistory.CommitEntry> commits = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            commits.add(new ScoringHistory.CommitEntry("c" + i, "Ann", "ann@example.com",
                    1_700_000_000L + i * 86_400L, paths));
        }
        ScoringHistory history = new ScoringHistory(commits, List.of(), Map.of(), new HashSet<>(paths));
        return FrontendResultBuilder.build(FileScorer.score(history, cfg), cfg, "o/r", 12, Instant.EPOCH);
    }

    private static List<String> returnedPaths(Map<String, Object> body) {
        return files(body).stream().map(f -> (String) f.get("path")).toList();
    }

    private static List<String> coChanged(Map<String, Object> body, String path) {
        return files(body).stream().filter(f -> f.get("path").equals(path)).findFirst().orElseThrow()
                .get("coChanged") instanceof List<?> l ? l.stream().map(String.class::cast).toList() : List.of();
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> files(Map<String, Object> body) {
        return (List<Map<String, Object>>) body.get("files");
    }

    private static FileScorer.ScoredFile scored(String path, double risk, int churn) {
        return new FileScorer.ScoredFile(path, risk, risk, churn, "Ann", 1.0, 0, 0, 0, 0, true,
                List.of(), List.of(), Map.of(), List.of());
    }
}
