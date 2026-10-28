package com.repoinsight.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import tools.jackson.databind.json.JsonMapper;

/**
 * The Java scorer against risk.py's output for black, flask and requests, each at the commit the
 * reference JSON was produced from (parity/&lt;repo&gt;/snapshot.txt), and for "nonascii", a small repo
 * whose paths are non-ASCII, mixed case and above U+FFFF, with risk.py's own output as the reference.
 * Tolerances from the contract: +-0.1 on scores, +-0.001 on shares and signals, exact on counts.
 *
 * <p>Order of the returned files (docs/scoring-method.md 8.3): riskScore, then churn, then path by
 * code point. The reference files follow it, so the order is compared as it is.
 */
class ScoringParityTest {

    private static final double SCORE_TOLERANCE = 0.1 + 1e-9;
    private static final double SHARE_TOLERANCE = 0.001 + 1e-9;

    private static ScoringConfig config;

    @BeforeAll
    static void loadConfig() throws IOException {
        config = ScoringConfig.load(Path.of("../config/weights.json"), JsonMapper.builder().build());
    }

    @ParameterizedTest
    @CsvSource({"black,psf/black", "flask,pallets/flask", "requests,psf/requests", "nonascii,"})
    void frontendJsonMatchesRiskPy(String name, String repo) throws Exception {
        FixtureHistorySource source = new FixtureHistorySource(name);
        Map<String, Object> actual = FrontendResultBuilder.build(
                FileScorer.score(source.read(), config), config, repo, 12, Instant.EPOCH);
        Map<?, ?> expected = source.expected("expected_frontend.json");

        assertEquals(expected.get("repo"), actual.get("repo"));
        assertSummary((Map<?, ?>) expected.get("summary"), (Map<?, ?>) actual.get("summary"), -1);

        List<Map<?, ?>> expectedFiles = list(expected.get("files"));
        List<Map<?, ?>> actualFiles = list(actual.get("files"));
        assertEquals(paths(expectedFiles), paths(actualFiles), name + ": returned files and their order");

        for (int i = 0; i < expectedFiles.size(); i++) {
            Map<?, ?> e = expectedFiles.get(i);
            Map<?, ?> a = actualFiles.get(i);
            String path = (String) e.get("path");
            assertClose((Number) e.get("riskScore"), (Number) a.get("riskScore"), SCORE_TOLERANCE, path + " riskScore");
            assertEquals(e.get("riskLevel"), a.get("riskLevel"), path + " riskLevel");
            assertEquals(e.get("reliable"), a.get("reliable"), path + " reliable");
            assertEquals(e.get("reasons"), a.get("reasons"), path + " reasons");
            assertEquals(e.get("churnHistory"), a.get("churnHistory"), path + " churnHistory");
            assertEquals(e.get("coChanged"), a.get("coChanged"), path + " coChanged");
            List<Map<?, ?>> eo = list(e.get("ownership"));
            List<Map<?, ?>> ao = list(a.get("ownership"));
            assertEquals(eo.size(), ao.size(), path + " ownership size");
            for (int k = 0; k < eo.size(); k++) {
                assertEquals(eo.get(k).get("author"), ao.get(k).get("author"), path + " owner " + k);
                assertClose((Number) eo.get(k).get("percent"), (Number) ao.get(k).get("percent"),
                        SCORE_TOLERANCE, path + " owner percent " + k);
            }
        }
    }

    /** The --json shape carries what the frontend shape does not: churn, partners, signals and shares. */
    @ParameterizedTest
    @CsvSource({"black", "flask", "requests", "nonascii"})
    void signalsSharesAndCountsMatchRiskPy(String name) throws Exception {
        FixtureHistorySource source = new FixtureHistorySource(name);
        FileScorer.Result result = FileScorer.score(source.read(), config);
        Map<?, ?> expected = source.expected("expected_files.json");

        assertEquals(((Number) ((Map<?, ?>) expected.get("meta")).get("filesScored")).intValue(), result.files().size());
        Map<String, FileScorer.ScoredFile> byPath = new HashMap<>();
        result.files().forEach(f -> byPath.put(f.path(), f));

        for (Map<?, ?> e : list(expected.get("files"))) {
            String path = (String) e.get("path");
            FileScorer.ScoredFile a = byPath.get(path);
            assertTrue(a != null, "scored by Java: " + path);
            assertClose((Number) e.get("risk"), a.risk(), SCORE_TOLERANCE, path + " risk");
            assertEquals(((Number) e.get("churn")).intValue(), a.churn(), path + " churn");
            assertEquals(((Number) e.get("partners")).intValue(), a.partners(), path + " partners");
            assertEquals(e.get("reliable"), a.reliable(), path + " reliable");

            Map<?, ?> signals = (Map<?, ?>) e.get("signals");
            assertClose((Number) signals.get("churn"), a.churnScore(), SHARE_TOLERANCE, path + " churn signal");
            assertClose((Number) signals.get("ownership"), a.ownershipScore(), SHARE_TOLERANCE, path + " ownership signal");
            assertClose((Number) signals.get("coupling"), a.couplingScore(), SHARE_TOLERANCE, path + " coupling signal");

            Map<?, ?> topOwner = (Map<?, ?>) e.get("topOwner");
            if (topOwner == null) {
                assertEquals(FileScorer.BOTS_ONLY, a.topOwner(), path + " bots only");
            } else {
                assertEquals(topOwner.get("name"), a.topOwner(), path + " top owner");
                assertClose((Number) topOwner.get("share"), a.topShare(), SHARE_TOLERANCE, path + " top share");
            }
            List<Map<?, ?>> owners = list(e.get("owners"));
            assertEquals(owners.size(), a.owners().size(), path + " owners size");
            for (int k = 0; k < owners.size(); k++) {
                assertEquals(owners.get(k).get("name"), a.owners().get(k).name(), path + " owner name " + k);
                assertEquals(((Number) owners.get(k).get("commits")).intValue(), a.owners().get(k).commits(),
                        path + " owner commits " + k);
            }
        }
    }

    /** The known rename limitation (CLAUDE.md): models.py keeps only the 735 commits after its split from core.py. */
    @Test
    void renameLimitationIsKept() throws Exception {
        FileScorer.Result result = FileScorer.score(new FixtureHistorySource("requests").read(), config);
        FileScorer.ScoredFile models = result.files().stream()
                .filter(f -> f.path().equals("src/requests/models.py")).findFirst().orElseThrow();
        assertEquals(735, models.churn());
    }

    /**
     * Tie at the cutoff, on real data: black has two files at 20.3 (ranges.py, churn 19, and output.py,
     * churn 11) in positions 24 and 25. Cutting at 24 keeps exactly one of them, and churn decides which:
     * ranges.py. The path alone would have kept output.py.
     */
    @Test
    void tieAtTheCutoffKeepsTheFileWithMoreChurn() throws Exception {
        FixtureHistorySource source = new FixtureHistorySource("black");
        ScoringHistory history = source.read();
        Map<?, ?> expected = source.expected("expected_frontend.json");
        List<String> referencePaths = paths(list(expected.get("files")));
        assertEquals("src/black/ranges.py", referencePaths.get(23), "the reference has the tie at 24 and 25");
        assertEquals("src/black/output.py", referencePaths.get(24));

        ScoringConfig cut = config.withMaxFilesReturned(24);
        Map<String, Object> body = FrontendResultBuilder.build(FileScorer.score(history, cut), cut,
                "psf/black", 12, Instant.EPOCH);

        List<String> kept = paths(list(body.get("files")));
        assertEquals(referencePaths.subList(0, 24), kept);
        assertTrue(kept.contains("src/black/ranges.py"));
        assertFalse(kept.contains("src/black/output.py"));
        // the summary still covers every scored file; only filesReturned follows the cut
        assertSummary((Map<?, ?>) expected.get("summary"), (Map<?, ?>) body.get("summary"), 24);
    }

    /**
     * The worked example of docs/scoring-method.md 8.3: five files, maxFilesReturned = 3. Three tie at
     * 52.0, so churn decides (Z.py and a.py, 30, before c.py, 12); Z.py and a.py tie again and the path
     * decides by code point (Z, U+005A, before a, U+0061). d.py has the most commits but the lowest
     * risk, so it is cut with c.py. The summary still covers all five files.
     */
    @Test
    void sortRuleExampleFromTheMethodDoc() {
        List<FileScorer.ScoredFile> files = List.of(
                scored("src/b.py", 61.2, 40), scored("src/Z.py", 52.0, 30), scored("src/a.py", 52.0, 30),
                scored("src/c.py", 52.0, 12), scored("src/d.py", 30.4, 90));
        ScoringConfig cut = config.withMaxFilesReturned(3);

        Map<String, Object> body = FrontendResultBuilder.build(new FileScorer.Result(files, "2026-10"), cut,
                "o/r", 12, Instant.EPOCH);

        assertEquals(List.of("src/b.py", "src/Z.py", "src/a.py"), paths(list(body.get("files"))));
        Map<?, ?> summary = (Map<?, ?>) body.get("summary");
        assertEquals(5, summary.get("filesScored"));
        assertEquals(3, summary.get("filesReturned"));
        assertEquals(0, summary.get("high"));
        assertEquals(4, summary.get("medium"));
        assertEquals(1, summary.get("low"));
        assertEquals(49.5, (Double) summary.get("averageRisk"), 1e-9); // mean of all five: 247.6 / 5 = 49.52
    }

    // --- helpers

    /** @param filesReturned the expected filesReturned, or -1 to take it from the reference */
    private static void assertSummary(Map<?, ?> expected, Map<?, ?> actual, int filesReturned) {
        for (String key : List.of("filesScored", "high", "medium", "low", "unreliable")) {
            assertEquals(expected.get(key), actual.get(key), "summary." + key);
        }
        assertEquals(filesReturned >= 0 ? filesReturned : expected.get("filesReturned"), actual.get("filesReturned"),
                "summary.filesReturned");
        assertClose((Number) expected.get("averageRisk"), (Number) actual.get("averageRisk"), SCORE_TOLERANCE,
                "summary.averageRisk");
    }

    private static void assertClose(Number expected, Number actual, double tolerance, String what) {
        assertEquals(expected.doubleValue(), actual.doubleValue(), tolerance, what);
    }

    private static FileScorer.ScoredFile scored(String path, double risk, int churn) {
        return new FileScorer.ScoredFile(path, risk, risk, churn, "Ann", 1.0, 0, 0, 0, 0, true,
                List.of(), List.of(), Map.of(), List.of());
    }

    private static List<String> paths(List<Map<?, ?>> files) {
        return files.stream().map(f -> (String) f.get("path")).toList();
    }

    @SuppressWarnings("unchecked")
    private static List<Map<?, ?>> list(Object o) {
        return (List<Map<?, ?>>) o;
    }
}
