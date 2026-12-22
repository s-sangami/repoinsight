package com.repoinsight.backend;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import jakarta.annotation.PreDestroy;
import tools.jackson.databind.JsonNode;

/**
 * Builds the RAG index of one scored commit: chunk its files, embed the chunks, store them, then ask
 * Gemini for the overview paragraph. It runs after the scored result is stored, on its own single
 * thread, so a slow embedding run never holds up the analysis jobs.
 *
 * <p>The checkout is held only while the files are read; embedding and the database writes work from
 * the chunks in memory. Status goes pending, then ready (all chunks stored in one transaction) or
 * failed. The overview is added after ready, and its failure never changes the status.
 */
@Service
public class RepoIndexer {

    private static final Logger log = LoggerFactory.getLogger(RepoIndexer.class);
    private static final int QUEUE_CAPACITY = 50;

    private final IndexingProperties props;
    private final IndexSchemaInitializer schema;
    private final IndexStatusStore status;
    private final AnalysisRunner runner;
    private final RepoChunker chunker;
    private final ChunkEmbedder embedder;
    private final CodeChunkStore chunks;
    private final OverviewGenerator overview;
    private final ThreadPoolExecutor executor;

    public RepoIndexer(IndexingProperties props, IndexSchemaInitializer schema, IndexStatusStore status,
                       AnalysisRunner runner, RepoChunker chunker, ChunkEmbedder embedder, CodeChunkStore chunks,
                       OverviewGenerator overview) {
        this.props = props;
        this.schema = schema;
        this.status = status;
        this.runner = runner;
        this.chunker = chunker;
        this.embedder = embedder;
        this.chunks = chunks;
        this.overview = overview;
        this.executor = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(QUEUE_CAPACITY), r -> {
                    Thread t = new Thread(r, "indexer");
                    t.setDaemon(true);
                    return t;
                });
    }

    @PreDestroy
    void shutdown() {
        executor.shutdownNow();
    }

    /**
     * Starts indexing commit {@code sha} of the repo unless it is already pending or ready. Returns at
     * once and never throws: a problem here must not fail the analysis that triggered it.
     *
     * @return true if a run was started
     */
    public boolean requestIndex(RepoUrl repo, String sha, JsonNode scoredResult) {
        try {
            if (!props.enabled()) {
                return false;
            }
            if (!schema.chunkTableReady()) {
                log.warn("Not indexing {}: the code_chunks table is not available (pgvector missing?)", repo.key());
                return false;
            }
            String key = ScoredResultService.repoKey(repo.fullName());
            if (!status.begin(key, sha, embedder.modelName())) {
                log.info("Index of {} at {} is already pending or ready", key, sha);
                return false;
            }
            try {
                executor.execute(() -> index(repo, key, sha, scoredResult));
            } catch (RejectedExecutionException e) {
                status.markFailed(key, sha, "Too many indexing runs are queued. Try again later.");
                return false;
            }
            return true;
        } catch (RuntimeException e) {
            log.error("Could not request indexing for {}", repo.key(), e);
            return false;
        }
    }

    void index(RepoUrl repo, String key, String sha, JsonNode result) {
        log.info("Indexing {} at {}", key, sha);
        long deadline = System.nanoTime() + props.timeout().toNanos();
        try {
            RepoChunker.Chunked chunked = runner.withPinnedCheckout(repo, sha, root -> chunker.chunk(root, result));
            List<RepoChunker.ChunkRow> rows = chunked.chunks();
            if (rows.isEmpty()) {
                status.markFailed(key, sha, noFilesMessage());
                return;
            }
            checkDeadline(deadline);
            List<float[]> vectors = embedAll(rows, deadline);
            checkDeadline(deadline);
            chunks.replaceForCommit(key, sha, rows, vectors);
            checkDeadline(deadline);
            Optional<OverviewGenerator.Overview> ov = generateOverview(key, chunked.readme(), result);
            status.markReady(key, sha, chunked.fileCount(), rows.size(),
                    ov.map(OverviewGenerator.Overview::text).orElse(null),
                    ov.map(OverviewGenerator.Overview::model).orElse(null));
            log.info("Indexed {} at {}: {} chunks from {} files", key, sha, rows.size(), chunked.fileCount());
            retire(key);
        } catch (IndexingTimeoutException e) {
            log.warn("Indexing timed out for {} at {} after {}", key, sha, props.timeout());
            status.markFailed(key, sha, "Indexing timed out after " + props.timeout().toSeconds() + "s.");
        } catch (AnalysisException e) {
            log.warn("Indexing failed for {} at {}: {} - {}", key, sha, e.code(), e.getMessage());
            status.markFailed(key, sha, e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            status.markFailed(key, sha, "Indexing was interrupted.");
        } catch (Exception | LinkageError e) { // LinkageError: the ONNX or tokenizer native library did not load
            log.error("Indexing crashed for {} at {}", key, sha, e);
            status.markFailed(key, sha, "Indexing failed unexpectedly.");
        }
    }

    static void checkDeadline(long deadlineNanos) {
        if (System.nanoTime() - deadlineNanos >= 0) {
            throw new IndexingTimeoutException();
        }
    }

    static final class IndexingTimeoutException extends RuntimeException {
        IndexingTimeoutException() { super("indexing timeout"); }
    }

    private List<float[]> embedAll(List<RepoChunker.ChunkRow> rows, long deadline) {
        List<float[]> out = new ArrayList<>(rows.size());
        int batch = Math.max(1, props.embedBatchSize());
        for (int from = 0; from < rows.size(); from += batch) {
            checkDeadline(deadline);
            List<String> texts = new ArrayList<>();
            for (RepoChunker.ChunkRow r : rows.subList(from, Math.min(from + batch, rows.size()))) {
                texts.add(r.text());
            }
            out.addAll(embedder.embed(texts));
        }
        return out;
    }

    /** Keeps the newest few indexed commits of the repo; retrieval only reads the newest. */
    private void retire(String key) {
        try {
            chunks.deleteCommits(key, status.dropOlder(key, Math.max(1, props.keepCommits())));
        } catch (RuntimeException e) {
            log.warn("Could not remove old index data for {}", key, e);
        }
    }

    String noFilesMessage() {
        List<String> exts = props.extensions();
        return "No " + String.join(", ", exts) + " files or README were found to index.";
    }

    /** Empty if Gemini is not configured, failed or timed out; never throws. */
    private Optional<OverviewGenerator.Overview> generateOverview(String key, String readme, JsonNode result) {
        try {
            return overview.generate(key, readme, result);
        } catch (RuntimeException e) {
            log.warn("Overview for {} was not generated; indexing continues without it", key, e);
            return Optional.empty();
        }
    }
}
