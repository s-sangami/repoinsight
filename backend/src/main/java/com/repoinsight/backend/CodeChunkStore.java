package com.repoinsight.backend;

import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.List;

import org.springframework.jdbc.core.BatchPreparedStatementSetter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionTemplate;

import com.pgvector.PGvector;

import tools.jackson.databind.json.JsonMapper;

/** Reads and writes code_chunks (docs/chat-api.md section 6). Plain JDBC: Hibernate has no vector type. */
@Repository
public class CodeChunkStore {

    private static final int BATCH = 500;

    private static final String INSERT = """
            INSERT INTO code_chunks (repo, commit_sha, file, chunk_id, start_line, end_line, text,
                                     risk_score, risk_level, top_owner, co_changed, embedding)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?)""";

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final JsonMapper json;

    public CodeChunkStore(JdbcTemplate jdbc, TransactionTemplate tx, JsonMapper json) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.json = json;
    }

    /**
     * Replaces every chunk of (repo, sha) in one transaction, so readers see all of them or none.
     * {@code rows} and {@code embeddings} are parallel lists.
     */
    public void replaceForCommit(String repo, String sha, List<RepoChunker.ChunkRow> rows, List<float[]> embeddings) {
        if (rows.size() != embeddings.size()) {
            throw new IllegalArgumentException("rows and embeddings differ in length");
        }
        tx.executeWithoutResult(status -> {
            jdbc.update("DELETE FROM code_chunks WHERE repo = ? AND commit_sha = ?", repo, sha);
            for (int from = 0; from < rows.size(); from += BATCH) {
                int start = from;
                int end = Math.min(from + BATCH, rows.size());
                jdbc.batchUpdate(INSERT, new BatchPreparedStatementSetter() {
                    @Override
                    public void setValues(PreparedStatement ps, int i) throws SQLException {
                        RepoChunker.ChunkRow r = rows.get(start + i);
                        ps.setString(1, repo);
                        ps.setString(2, sha);
                        ps.setString(3, r.file());
                        ps.setInt(4, r.chunkId());
                        ps.setInt(5, r.startLine());
                        ps.setInt(6, r.endLine());
                        ps.setString(7, r.text());
                        if (r.riskScore() == null) {
                            ps.setNull(8, java.sql.Types.REAL);
                        } else {
                            ps.setFloat(8, r.riskScore().floatValue());
                        }
                        ps.setString(9, r.riskLevel());
                        ps.setString(10, r.topOwner());
                        ps.setString(11, json.writeValueAsString(r.coChanged()));
                        ps.setObject(12, new PGvector(embeddings.get(start + i)));
                    }

                    @Override
                    public int getBatchSize() {
                        return end - start;
                    }
                });
            }
        });
    }

    public int count(String repo, String sha) {
        Integer n = jdbc.queryForObject(
                "SELECT count(*) FROM code_chunks WHERE repo = ? AND commit_sha = ?", Integer.class, repo, sha);
        return n == null ? 0 : n;
    }

    /**
     * Every chunk of (repo, sha) in index order: files by code point (COLLATE "C" compares UTF-8 bytes,
     * which sorts like code points, as chunk.py and search.py do), then chunk_id. Search ties keep this order.
     */
    public List<ChunkSearcher.Chunk> load(String repo, String sha) {
        return jdbc.query("""
                SELECT file, chunk_id, start_line, end_line, text, risk_level, top_owner, embedding::text AS embedding
                  FROM code_chunks WHERE repo = ? AND commit_sha = ?
                 ORDER BY file COLLATE "C", chunk_id""", (rs, row) ->
                new ChunkSearcher.Chunk(rs.getString("file"), rs.getInt("chunk_id"), rs.getInt("start_line"),
                        rs.getInt("end_line"), rs.getString("text"), rs.getString("risk_level"),
                        rs.getString("top_owner"), parseVector(rs.getString("embedding"))), repo, sha);
    }

    /** pgvector's text form, "[0.1,0.2,...]". */
    static float[] parseVector(String text) {
        String body = text.trim();
        if (body.startsWith("[")) {
            body = body.substring(1, body.length() - 1);
        }
        String[] parts = body.split(",");
        float[] out = new float[parts.length];
        for (int i = 0; i < parts.length; i++) {
            out[i] = Float.parseFloat(parts[i].trim());
        }
        return out;
    }

    /** Deletes the chunks of the given commits (the ones dropped by retention). */
    public void deleteCommits(String repo, List<String> shas) {
        for (String sha : shas) {
            jdbc.update("DELETE FROM code_chunks WHERE repo = ? AND commit_sha = ?", repo, sha);
        }
    }
}
