package com.repoinsight.backend;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import jakarta.annotation.PreDestroy;
import tools.jackson.databind.JsonNode;

/** In-memory job store plus the background executor that runs the analyses. */
@Service
public class AnalysisJobService {

    private static final Logger log = LoggerFactory.getLogger(AnalysisJobService.class);

    private final AnalysisProperties props;
    private final AnalysisRunner runner;
    private final ScoredResultService scoredResults;
    private final JavaScorer scorer;
    private final RepoIndexer indexer;
    private final ThreadPoolExecutor executor;

    private final Map<String, AnalysisJob> jobs = new ConcurrentHashMap<>();
    private final Map<String, String> activeByRepo = new HashMap<>(); // lockKey -> jobId, guarded by this

    public AnalysisJobService(AnalysisProperties props, AnalysisRunner runner, ScoredResultService scoredResults,
                              JavaScorer scorer, RepoIndexer indexer) {
        this.props = props;
        this.runner = runner;
        this.scoredResults = scoredResults;
        this.scorer = scorer;
        this.indexer = indexer;
        AtomicInteger n = new AtomicInteger();
        this.executor = new ThreadPoolExecutor(
                props.maxConcurrentJobs(), props.maxConcurrentJobs(),
                0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(props.queueCapacity()),
                r -> {
                    Thread t = new Thread(r, "analysis-" + n.incrementAndGet());
                    t.setDaemon(true);
                    return t;
                });
    }

    @PreDestroy
    void shutdown() {
        executor.shutdownNow();
    }

    /** The queued or running job for this repo, if any. */
    public synchronized AnalysisJob findActive(RepoUrl repo) {
        String id = activeByRepo.get(repo.lockKey());
        return id == null ? null : jobs.get(id);
    }

    /** Starts a job, or returns the one already queued or running for the same repo. */
    public synchronized AnalysisJob submit(RepoUrl repo) {
        evictExpired();
        AnalysisJob existing = findActive(repo);
        if (existing != null) {
            return existing;
        }
        AnalysisJob job = new AnalysisJob(UUID.randomUUID().toString(), repo);
        jobs.put(job.id(), job);
        activeByRepo.put(repo.lockKey(), job.id());
        try {
            executor.execute(() -> execute(job));
        } catch (RejectedExecutionException e) {
            jobs.remove(job.id());
            activeByRepo.remove(repo.lockKey());
            throw new AnalysisException(ErrorCode.INTERNAL_ERROR,
                    "Too many analyses are queued. Try again later.");
        }
        return job;
    }

    /** Runs a task on the job executor, e.g. webhook work. Throws if the queue is full. */
    public void submitTask(Runnable task) {
        try {
            executor.execute(task);
        } catch (RejectedExecutionException e) {
            throw new AnalysisException(ErrorCode.INTERNAL_ERROR, "Too many tasks are queued. Try again later.");
        }
    }

    public AnalysisJob get(String jobId) {
        evictExpired();
        AnalysisJob job = jobs.get(jobId);
        if (job == null) {
            throw new AnalysisException(ErrorCode.JOB_NOT_FOUND, "No analysis job with id '" + jobId + "'.");
        }
        return job;
    }

    private void execute(AnalysisJob job) {
        job.markRunning();
        log.info("Analysis started for {} (job {})", job.repo().key(), job.id());
        try {
            AnalysisRunner.Outcome outcome = runner.run(job);
            boolean stored = persist(job, outcome);
            job.markDone(outcome.result());
            log.info("Analysis finished for {} (job {})", job.repo().key(), job.id());
            if (stored) {
                indexer.requestIndex(job.repo(), outcome.headSha(), outcome.result());
            }
        } catch (AnalysisException e) {
            job.markFailed(e.code(), e.getMessage());
            log.warn("Analysis failed for {} (job {}): {} - {}",
                    job.repo().key(), job.id(), e.code(), e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            job.markFailed(ErrorCode.INTERNAL_ERROR, "Analysis was interrupted.");
        } catch (Exception e) {
            log.error("Analysis crashed for {} (job {})", job.repo().key(), job.id(), e);
            job.markFailed(ErrorCode.INTERNAL_ERROR, "Analysis failed unexpectedly.");
        } finally {
            release(job);
        }
    }

    /**
     * Stores the scored result under (repo, commit, config version) so it outlives the in-memory job.
     * Best effort: the caller still gets the result if the database is unavailable, and indexing is
     * skipped because it reads the stored result's commit.
     */
    private boolean persist(AnalysisJob job, AnalysisRunner.Outcome outcome) {
        try {
            scoredResults.save(job.repo().fullName(), outcome.headSha(), scorer.configVersion(), outcome.result());
            return true;
        } catch (RuntimeException e) {
            log.error("Could not store the scored result for {} (job {}); skipping indexing",
                    job.repo().key(), job.id(), e);
            return false;
        }
    }

    private synchronized void release(AnalysisJob job) {
        activeByRepo.remove(job.repo().lockKey(), job.id());
    }

    private void evictExpired() {
        Instant cutoff = Instant.now().minus(props.jobTtl());
        jobs.values().removeIf(j -> j.finishedAt() != null && j.finishedAt().isBefore(cutoff));
    }
}
