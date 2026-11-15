package com.repoinsight.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.sql.Connection;
import java.sql.DriverManager;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * The index tables against the local PostgreSQL (port 5433, the pgvector image). Skipped when the
 * database is not reachable, and the chunk tests are skipped when the pgvector extension is missing.
 * Every row belongs to a repo named dbtest/*, cleared before and after each test.
 */
@SpringBootTest
class IndexStoreDbTest {

    private static final String REPO = "dbtest/index";
    private static final String SHA1 = "1".repeat(40);
    private static final String SHA2 = "2".repeat(40);
    private static final String SHA3 = "3".repeat(40);
    private static final String SHA4 = "4".repeat(40);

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

    @Autowired CodeChunkStore chunks;
    @Autowired IndexStatusStore status;
    @Autowired IndexSchemaInitializer schema;
    @Autowired JdbcTemplate jdbc;

    @BeforeEach
    @AfterEach
    void clean() {
        jdbc.update("delete from repo_index_status where repo like 'dbtest/%'");
        if (schema.chunkTableReady()) {
            jdbc.update("delete from code_chunks where repo like 'dbtest/%'");
        }
    }

    private static float[] unit(int axis) {
        float[] v = new float[384];
        v[axis] = 1f;
        return v;
    }

    private static String literal(float[] v) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < v.length; i++) {
            sb.append(i == 0 ? "" : ",").append(v[i]);
        }
        return sb.append(']').toString();
    }

    private static RepoChunker.ChunkRow row(String file, int id, String text) {
        return new RepoChunker.ChunkRow(file, id, 1, 3, text, 72.5, "HIGH", "Ann", List.of("b.py", "c.py"));
    }

    private int count(String sha) {
        return chunks.count(REPO, sha);
    }

    // ---- code_chunks ----------------------------------------------------------------------------

    @Test
    void storesChunksWithMetadataAndAVectorThatCosineSearchCanUse() {
        assumeTrue(schema.chunkTableReady(), "pgvector is not installed in this database");

        chunks.replaceForCommit(REPO, SHA1,
                List.of(row("a.py", 0, "def a(): ..."), new RepoChunker.ChunkRow("b.py", 0, 5, 9, "x = 1☃", null,
                        null, null, List.of())),
                List.of(unit(0), unit(1)));

        assertEquals(2, count(SHA1));
        assertEquals("HIGH", jdbc.queryForObject(
                "select risk_level from code_chunks where repo = ? and file = 'a.py'", String.class, REPO));
        assertEquals(72.5, jdbc.queryForObject(
                "select risk_score from code_chunks where repo = ? and file = 'a.py'", Double.class, REPO), 1e-6);
        assertEquals("Ann", jdbc.queryForObject(
                "select top_owner from code_chunks where repo = ? and file = 'a.py'", String.class, REPO));
        // co_changed is real jsonb, not an encoded string
        assertEquals("c.py", jdbc.queryForObject(
                "select co_changed->>1 from code_chunks where repo = ? and file = 'a.py'", String.class, REPO));
        assertEquals("x = 1☃", jdbc.queryForObject(
                "select text from code_chunks where repo = ? and file = 'b.py'", String.class, REPO));
        assertEquals(null, jdbc.queryForObject(
                "select risk_level from code_chunks where repo = ? and file = 'b.py'", String.class, REPO));

        // the retrieval query from docs/chat-api.md section 6: nearest first by cosine distance
        List<String> nearest = jdbc.queryForList("""
                select file from code_chunks where repo = ? and commit_sha = ?
                order by embedding <=> ?::vector, id limit 2""", String.class, REPO, SHA1, literal(unit(1)));
        assertEquals(List.of("b.py", "a.py"), nearest);
    }

    @Test
    void replacingACommitSwapsAllItsChunksAndLeavesOtherCommitsAlone() {
        assumeTrue(schema.chunkTableReady(), "pgvector is not installed in this database");
        chunks.replaceForCommit(REPO, SHA1, List.of(row("a.py", 0, "one"), row("a.py", 1, "two")),
                List.of(unit(0), unit(1)));
        chunks.replaceForCommit(REPO, SHA2, List.of(row("a.py", 0, "other")), List.of(unit(2)));

        chunks.replaceForCommit(REPO, SHA1, List.of(row("z.py", 0, "new")), List.of(unit(3)));

        assertEquals(1, count(SHA1));
        assertEquals(1, count(SHA2));
        assertEquals("z.py", jdbc.queryForObject(
                "select file from code_chunks where repo = ? and commit_sha = ?", String.class, REPO, SHA1));
    }

    @Test
    void aFailedReplaceRollsBackAndKeepsTheOldChunks() {
        assumeTrue(schema.chunkTableReady(), "pgvector is not installed in this database");
        chunks.replaceForCommit(REPO, SHA1, List.of(row("a.py", 0, "keep me")), List.of(unit(0)));
        RepoChunker.ChunkRow bad = new RepoChunker.ChunkRow("b.py", 0, 0, 0, "bad lines", null, null, null, List.of());

        assertThrows(RuntimeException.class, () -> chunks.replaceForCommit(REPO, SHA1,
                List.of(row("c.py", 0, "fine"), bad), List.of(unit(1), unit(2)))); // start_line >= 1 is checked

        assertEquals(1, count(SHA1));
        assertEquals("keep me", jdbc.queryForObject(
                "select text from code_chunks where repo = ? and commit_sha = ?", String.class, REPO, SHA1));
    }

    @Test
    void storesManyChunksAcrossBatches() {
        assumeTrue(schema.chunkTableReady(), "pgvector is not installed in this database");
        List<RepoChunker.ChunkRow> rows = new java.util.ArrayList<>();
        List<float[]> vectors = new java.util.ArrayList<>();
        for (int i = 0; i < 1203; i++) { // more than two insert batches
            rows.add(row("big.py", i, "chunk " + i));
            vectors.add(unit(i % 384));
        }

        chunks.replaceForCommit(REPO, SHA1, rows, vectors);

        assertEquals(1203, count(SHA1));
    }

    @Test
    void deleteCommitsRemovesOnlyThoseCommits() {
        assumeTrue(schema.chunkTableReady(), "pgvector is not installed in this database");
        chunks.replaceForCommit(REPO, SHA1, List.of(row("a.py", 0, "1")), List.of(unit(0)));
        chunks.replaceForCommit(REPO, SHA2, List.of(row("a.py", 0, "2")), List.of(unit(0)));

        chunks.deleteCommits(REPO, List.of(SHA1));

        assertEquals(0, count(SHA1));
        assertEquals(1, count(SHA2));
    }

    // ---- repo_index_status ----------------------------------------------------------------------

    @Test
    void aCommitIsClaimedOnceAndOnlyAFailedOneCanBeClaimedAgain() {
        assertTrue(status.begin(REPO, SHA1, "all-MiniLM-L6-v2"));
        assertFalse(status.begin(REPO, SHA1, "all-MiniLM-L6-v2")); // pending

        status.markFailed(REPO, SHA1, "Indexing failed unexpectedly.");
        IndexStatusStore.IndexStatus failed = status.find(REPO, SHA1).orElseThrow();
        assertEquals(IndexStatusStore.State.FAILED, failed.state());
        assertEquals("Indexing failed unexpectedly.", failed.errorMessage());

        assertTrue(status.begin(REPO, SHA1, "all-MiniLM-L6-v2")); // a failed run is retried
        assertEquals(IndexStatusStore.State.PENDING, status.find(REPO, SHA1).orElseThrow().state());
        assertEquals(null, status.find(REPO, SHA1).orElseThrow().errorMessage());

        status.markReady(REPO, SHA1, 12, 345);
        IndexStatusStore.IndexStatus ready = status.find(REPO, SHA1).orElseThrow();
        assertEquals(IndexStatusStore.State.READY, ready.state());
        assertEquals(12, ready.fileCount());
        assertEquals(345, ready.chunkCount());
        assertFalse(status.begin(REPO, SHA1, "all-MiniLM-L6-v2")); // ready stays ready
    }

    @Test
    void theOverviewIsStoredWithTheModelThatWroteIt() {
        status.begin(REPO, SHA1, "all-MiniLM-L6-v2");
        status.markReady(REPO, SHA1, 1, 1);

        status.setOverview(REPO, SHA1, "A demo ☃ project.", "gemini-2.0-flash");

        IndexStatusStore.IndexStatus s = status.find(REPO, SHA1).orElseThrow();
        assertEquals("A demo ☃ project.", s.overview());
        assertEquals("gemini-2.0-flash", s.overviewModel());
        assertNotNull(s.requestedAt());
    }

    @Test
    void latestReadyIgnoresPendingAndFailedCommits() throws Exception {
        assertEquals(Optional.empty(), status.latestReady(REPO));
        status.begin(REPO, SHA1, "m");
        status.markReady(REPO, SHA1, 1, 1);
        Thread.sleep(20);
        status.begin(REPO, SHA2, "m"); // newer, but still pending

        assertEquals(SHA1, status.latestReady(REPO).orElseThrow().commitSha());

        status.markFailed(REPO, SHA2, "x");
        assertEquals(SHA1, status.latestReady(REPO).orElseThrow().commitSha());
    }

    @Test
    void retentionKeepsPendingTheNewestReadyAndTheNewestRowOfAnyState() throws Exception {
        // oldest to newest: ready1, ready2, ready3, pending4, then a newest failed row 5
        String[] shas = {SHA1, SHA2, SHA3, SHA4, "5".repeat(40)};
        for (int i = 0; i < shas.length; i++) {
            status.begin(REPO, shas[i], "m");
            if (i < 3) {
                status.markReady(REPO, shas[i], 1, 1);
            }
            Thread.sleep(20);
        }
        status.markFailed(REPO, shas[4], "boom"); // row 5 failed, so it is not protected
        status.begin(REPO, "6".repeat(40), "m");
        status.markFailed(REPO, "6".repeat(40), "boom");

        List<String> dropped = status.dropOlder(REPO, 2);

        // kept: the 2 newest ready (SHA2, SHA3), the pending SHA4, and the newest row overall (the failed 6)
        assertEquals(List.of(SHA1, "5".repeat(40)).stream().sorted().toList(), dropped.stream().sorted().toList());
        assertTrue(status.find(REPO, SHA2).isPresent());
        assertTrue(status.find(REPO, SHA3).isPresent());
        assertTrue(status.find(REPO, SHA4).isPresent());
        assertTrue(status.find(REPO, "6".repeat(40)).isPresent());
        assertFalse(status.find(REPO, SHA1).isPresent());
    }
}
