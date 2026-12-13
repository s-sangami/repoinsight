package com.repoinsight.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.sql.Connection;
import java.sql.DriverManager;
import java.util.Optional;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The onboarding lookups and the whole OnboardingService against the local PostgreSQL (port 5433).
 * Skipped when it is not reachable. Every row belongs to a repo named dbtest/*, cleared before and after.
 */
@SpringBootTest
class OnboardingStoreDbTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String V1 = "weights-v0.1";
    private static final String V2 = "weights-v0.2";
    private static final String REPO = "dbtest/onboarding";
    private static final RepoUrl URL = new RepoUrl("dbtest", "onboarding");
    private static final String SHA1 = "1".repeat(40);
    private static final String SHA2 = "2".repeat(40);

    @BeforeAll
    static void requireDatabase() {
        boolean up;
        try (Connection ignored = DriverManager.getConnection(
                "jdbc:postgresql://localhost:5433/repoinsight", "postgres", "postgres")) {
            up = true;
        } catch (Exception e) {
            up = false;
        }
        assumeTrue(up, "PostgreSQL is not reachable on localhost:5433");
    }

    @Autowired ScoredResultService scored;
    @Autowired IndexStatusStore status;
    @Autowired OnboardingService onboarding;
    @Autowired JdbcTemplate jdbc;

    @BeforeEach
    @AfterEach
    void clean() {
        jdbc.update("delete from scored_results where repo like 'dbtest/%'");
        jdbc.update("delete from repo_index_status where repo like 'dbtest/%'");
    }

    private static JsonNode result(String marker) {
        return JSON.readTree("{\"files\":[{\"path\":\"" + marker + ".py\",\"riskScore\":77.5,\"riskLevel\":\"high\","
                + "\"reliable\":true,\"reasons\":[\"r\"],\"ownership\":[{\"author\":\"Ann ☃\",\"percent\":70}],"
                + "\"coChanged\":[\"x.py\"]}]}");
    }

    @Test
    void latestStatusIsTheNewestRowOfAnyState() throws Exception {
        assertEquals(Optional.empty(), status.latest(REPO));
        status.begin(REPO, SHA1, "m");
        status.markReady(REPO, SHA1, 1, 1);
        Thread.sleep(20);
        status.begin(REPO, SHA2, "m");

        assertEquals(SHA2, status.latest(REPO).orElseThrow().commitSha());
        assertEquals(IndexStatusStore.State.PENDING, status.latest(REPO).orElseThrow().state());
        assertEquals(SHA1, status.latestReady(REPO).orElseThrow().commitSha());
    }

    @Test
    void findsTheNewestStoredResultOfACommitUnderAnyConfigVersion() throws Exception {
        scored.save(REPO, SHA1, V1, result("old"));
        Thread.sleep(20);
        scored.save(REPO, SHA1, V2, result("new"));
        Thread.sleep(20);
        scored.save(REPO, SHA2, V1, result("other"));

        assertEquals("new.py", scored.findLatestForCommit(REPO, SHA1).orElseThrow().result()
                .path("files").path(0).path("path").asString());
        assertEquals(SHA2, scored.findLatest(REPO).orElseThrow().commitSha());
        assertEquals(Optional.empty(), scored.findLatestForCommit(REPO, "3".repeat(40)));
        assertEquals(Optional.empty(), scored.findLatest("dbtest/nothing"));
        assertTrue(scored.findLatestForCommit("DBTEST/Onboarding", SHA1).isPresent()); // case-insensitive
    }

    @Test
    void theWholeGuideIsBuiltFromRealRows() {
        scored.save(REPO, SHA1, V1, result("fixtures"));
        status.begin(REPO, SHA1, "all-MiniLM-L6-v2");
        status.markReady(REPO, SHA1, 3, 40);
        status.setOverview(REPO, SHA1, "A demo ☃ project.", "gemini-3.8-flash");

        OnboardingResponse r = onboarding.guide(URL);

        assertEquals("ready", r.indexStatus().state());
        assertEquals(40, r.indexStatus().chunkCount());
        assertEquals(SHA1, r.commitSha());
        assertFalse(r.resultStale());
        assertEquals("A demo ☃ project.", r.overview());
        assertEquals("fixtures.py", r.riskyFiles().get(0).path());
        assertEquals(77.5, r.riskyFiles().get(0).riskScore());
        assertEquals("Ann ☃", r.whoToAsk().get(0).author());
        assertTrue(r.guide().contains("A demo ☃ project."));
    }

    @Test
    void notIndexedPendingAndUnknownRepos() {
        assertThrows(AnalysisException.class, () -> onboarding.guide(URL)); // nothing stored at all

        scored.save(REPO, SHA1, V1, result("a"));
        OnboardingResponse notIndexed = onboarding.guide(URL);
        assertEquals("not_indexed", notIndexed.indexStatus().state());
        assertEquals("a.py", notIndexed.riskyFiles().get(0).path()); // from scored_results
        assertNull(notIndexed.overview());

        status.begin(REPO, SHA1, "m");
        OnboardingResponse pending = onboarding.guide(URL);
        assertEquals("pending", pending.indexStatus().state());
        assertNull(pending.guide());

        status.markFailed(REPO, SHA1, "Indexing failed unexpectedly.");
        assertEquals("failed", onboarding.guide(URL).indexStatus().state());
    }
}
