package com.repoinsight.backend;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** repo_index_status: whether the RAG index of one commit is pending, ready or failed. */
@Repository
public class IndexStatusStore {

    public enum State {
        PENDING, READY, FAILED;

        String wire() { return name().toLowerCase(java.util.Locale.ROOT); }

        static State of(String s) { return valueOf(s.toUpperCase(java.util.Locale.ROOT)); }
    }

    public record IndexStatus(String repo, String commitSha, State state, Integer fileCount, Integer chunkCount,
                              String embeddingModel, String errorMessage, String overview, String overviewModel,
                              Instant requestedAt, Instant updatedAt) {}

    private final JdbcTemplate jdbc;

    public IndexStatusStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Claims the index of (repo, sha): inserts a pending row, or resets a failed one. Returns false when
     * the commit is already pending or ready, so two triggers for the same commit start only one run.
     */
    public boolean begin(String repo, String sha, String embeddingModel) {
        return jdbc.update("""
                INSERT INTO repo_index_status (repo, commit_sha, status, embedding_model, requested_at, updated_at)
                VALUES (?, ?, 'pending', ?, now(), now())
                ON CONFLICT (repo, commit_sha) DO UPDATE
                   SET status = 'pending', error_message = NULL, embedding_model = EXCLUDED.embedding_model,
                       requested_at = now(), updated_at = now()
                 WHERE repo_index_status.status = 'failed'""", repo, sha, embeddingModel) > 0;
    }

    public void markReady(String repo, String sha, int files, int chunks) {
        markReady(repo, sha, files, chunks, null, null);
    }

    /** Ready and the overview in one UPDATE, so a reader never sees ready without the overview that was generated. */
    public void markReady(String repo, String sha, int files, int chunks, String overview, String overviewModel) {
        jdbc.update("""
                UPDATE repo_index_status SET status = 'ready', file_count = ?, chunk_count = ?,
                       error_message = NULL, overview = ?, overview_model = ?, updated_at = now()
                 WHERE repo = ? AND commit_sha = ?""", files, chunks, overview, overviewModel, repo, sha);
    }

    /** {@code message} is shown to API callers, so it must not carry provider or path detail. */
    public void markFailed(String repo, String sha, String message) {
        jdbc.update("""
                UPDATE repo_index_status SET status = 'failed', error_message = ?, updated_at = now()
                 WHERE repo = ? AND commit_sha = ?""", message, repo, sha);
    }

    public void setOverview(String repo, String sha, String overview, String model) {
        jdbc.update("""
                UPDATE repo_index_status SET overview = ?, overview_model = ?, updated_at = now()
                 WHERE repo = ? AND commit_sha = ?""", overview, model, repo, sha);
    }

    public Optional<IndexStatus> find(String repo, String sha) {
        return jdbc.query(SELECT + " WHERE repo = ? AND commit_sha = ?", this::map, repo, sha).stream().findFirst();
    }

    /** True when the repo has any index row, ready or not (it has been analysed and indexing was at least requested). */
    public boolean hasAny(String repo) {
        Boolean found = jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM repo_index_status WHERE repo = ?)", Boolean.class, repo);
        return Boolean.TRUE.equals(found);
    }

    /** The newest row of the repo in any state: what the onboarding endpoint reports as the index status. */
    public Optional<IndexStatus> latest(String repo) {
        return jdbc.query(SELECT + " WHERE repo = ? ORDER BY requested_at DESC, commit_sha LIMIT 1",
                this::map, repo).stream().findFirst();
    }

    /** The newest commit of the repo whose index is ready: what retrieval reads. */
    public Optional<IndexStatus> latestReady(String repo) {
        return jdbc.query(SELECT + " WHERE repo = ? AND status = 'ready' ORDER BY requested_at DESC, commit_sha LIMIT 1",
                this::map, repo).stream().findFirst();
    }

    /**
     * Retention: keeps every pending row, the newest {@code keep} ready rows and the newest row of any
     * state (so a latest failure stays visible and never evicts the last good index). Deletes the rest
     * and returns the commits dropped so their chunks can go too.
     */
    public List<String> dropOlder(String repo, int keep) {
        return jdbc.queryForList("""
                DELETE FROM repo_index_status
                 WHERE repo = ? AND status <> 'pending'
                   AND commit_sha NOT IN (SELECT commit_sha FROM repo_index_status
                                           WHERE repo = ? AND status = 'ready'
                                           ORDER BY requested_at DESC, commit_sha LIMIT ?)
                   AND commit_sha NOT IN (SELECT commit_sha FROM repo_index_status
                                           WHERE repo = ? ORDER BY requested_at DESC, commit_sha LIMIT 1)
                RETURNING commit_sha""", String.class, repo, repo, keep, repo);
    }

    private static final String SELECT = """
            SELECT repo, commit_sha, status, file_count, chunk_count, embedding_model, error_message,
                   overview, overview_model, requested_at, updated_at
              FROM repo_index_status""";

    private IndexStatus map(java.sql.ResultSet rs, int row) throws java.sql.SQLException {
        return new IndexStatus(rs.getString("repo"), rs.getString("commit_sha"), State.of(rs.getString("status")),
                (Integer) rs.getObject("file_count"), (Integer) rs.getObject("chunk_count"),
                rs.getString("embedding_model"), rs.getString("error_message"), rs.getString("overview"),
                rs.getString("overview_model"), instant(rs.getTimestamp("requested_at")),
                instant(rs.getTimestamp("updated_at")));
    }

    private static Instant instant(Timestamp t) {
        return t == null ? null : t.toInstant();
    }
}
