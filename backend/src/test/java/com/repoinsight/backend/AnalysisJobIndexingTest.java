package com.repoinsight.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The analyze job stores the scored result and then asks for the index (docs: scoring first, indexing after). */
class AnalysisJobIndexingTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final JsonNode RESULT = JSON.readTree("{\"files\":[]}");
    private static final String SHA = "b".repeat(40);
    private static final RepoUrl REPO = new RepoUrl("acme", "widget");

    private AnalysisRunner runner;
    private ScoredResultService scoredResults;
    private JavaScorer scorer;
    private RepoIndexer indexer;
    private AnalysisJobService jobs;

    @BeforeEach
    void setUp() throws Exception {
        AnalysisProperties props = new AnalysisProperties("python", "r", "e", "git", "repos", "repos/_work", 500,
                15000, Duration.ofMinutes(1), 1, 5, Duration.ofHours(1), 1_000_000L, 12,
                AnalysisProperties.Scorer.PYTHON, "w", 5);
        runner = mock(AnalysisRunner.class);
        scoredResults = mock(ScoredResultService.class);
        scorer = mock(JavaScorer.class);
        when(scorer.configVersion()).thenReturn("weights-v0.1");
        indexer = mock(RepoIndexer.class);
        when(runner.run(any())).thenReturn(new AnalysisRunner.Outcome(RESULT, SHA));
        jobs = new AnalysisJobService(props, runner, scoredResults, scorer, indexer);
    }

    private AnalysisJob finished(AnalysisJob job) throws InterruptedException {
        for (int i = 0; i < 200 && job.finishedAt() == null; i++) {
            Thread.sleep(25);
        }
        return job;
    }

    @Test
    void storesTheResultAtItsCommitThenRequestsIndexing() throws Exception {
        AnalysisJob job = finished(jobs.submit(REPO));

        assertEquals(AnalysisJob.Status.DONE, job.status());
        InOrder order = inOrder(scoredResults, indexer);
        order.verify(scoredResults).save("acme/widget", SHA, "weights-v0.1", RESULT);
        order.verify(indexer, org.mockito.Mockito.timeout(2000)).requestIndex(eq(REPO), eq(SHA), eq(RESULT));
    }

    @Test
    void aStorageFailureStillReturnsTheResultButSkipsIndexing() throws Exception {
        when(scoredResults.save(any(), any(), any(), any())).thenThrow(new IllegalStateException("db down"));

        AnalysisJob job = finished(jobs.submit(REPO));

        assertEquals(AnalysisJob.Status.DONE, job.status());
        verify(indexer, never()).requestIndex(any(), any(), any());
    }

    @Test
    void aFailedAnalysisStoresAndIndexesNothing() throws Exception {
        when(runner.run(any())).thenThrow(new AnalysisException(ErrorCode.REPO_NOT_FOUND, "nope"));

        AnalysisJob job = finished(jobs.submit(REPO));

        assertEquals(AnalysisJob.Status.FAILED, job.status());
        verify(scoredResults, never()).save(any(), any(), any(), any());
        verify(indexer, never()).requestIndex(any(), any(), any());
    }
}
