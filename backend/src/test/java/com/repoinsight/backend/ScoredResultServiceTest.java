package com.repoinsight.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The store's logic against an in-memory stand-in for the repository, so no database is needed:
 * keys, SHA handling, retention, and the score-if-missing flow. The SQL itself (jsonb, the unique
 * constraint, the advisory lock, rollback) is in ScoredResultStoreDbTest.
 */
class ScoredResultServiceTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String V1 = "weights-v0.1";
    private static final String SHA_A = "a".repeat(40);
    private static final String SHA_B = "b".repeat(40);
    private static final String SHA_C = "c".repeat(40);
    private static final String SHA_D = "d".repeat(40);

    private final List<ScoredResultEntity> rows = new ArrayList<>();
    private long nextId = 1;
    private Instant now = Instant.parse("2026-01-01T00:00:00Z");

    private ScoredResultRepository repository;
    private AnalysisRunner runner;
    private JavaScorer scorer;
    private GithubRepoInfoClient githubInfo;
    private AnalysisProperties props;
    private ScoredResultService service;

    @BeforeEach
    void setUp() {
        repository = mock(ScoredResultRepository.class);
        when(repository.findByRepoAndCommitShaAndConfigVersion(anyString(), anyString(), anyString()))
                .thenAnswer(inv -> rows.stream()
                        .filter(r -> r.getRepo().equals(inv.getArgument(0))
                                && r.getCommitSha().equals(inv.getArgument(1))
                                && r.getConfigVersion().equals(inv.getArgument(2)))
                        .findFirst());
        when(repository.saveAndFlush(any())).thenAnswer(inv -> {
            ScoredResultEntity e = inv.getArgument(0);
            ReflectionTestUtils.setField(e, "id", nextId++);
            rows.add(e);
            return e;
        });
        when(repository.findIdsNewestFirst(anyString())).thenAnswer(inv -> rows.stream()
                .filter(r -> r.getRepo().equals(inv.getArgument(0)))
                .sorted(Comparator.comparing(ScoredResultEntity::getScoredAt)
                        .thenComparing(ScoredResultEntity::getId).reversed())
                .map(ScoredResultEntity::getId)
                .toList());
        org.mockito.Mockito.doAnswer(inv -> {
            Iterable<Long> ids = inv.getArgument(0);
            ids.forEach(id -> rows.removeIf(r -> r.getId().equals(id)));
            return null;
        }).when(repository).deleteAllById(any());

        runner = mock(AnalysisRunner.class);
        scorer = mock(JavaScorer.class);
        when(scorer.configVersion()).thenReturn(V1);
        githubInfo = mock(GithubRepoInfoClient.class);
        props = props(Map.of());

        PlatformTransactionManager txManager = mock(PlatformTransactionManager.class);
        when(txManager.getTransaction(any())).thenReturn(mock(TransactionStatus.class));
        Clock clock = new Clock() {
            @Override public java.time.ZoneId getZone() { return ZoneOffset.UTC; }
            @Override public Clock withZone(java.time.ZoneId zone) { return this; }
            @Override public Instant instant() { return now; }
        };
        service = new ScoredResultService(repository, runner, scorer, githubInfo, props, JSON,
                new TransactionTemplate(txManager), clock);
    }

    private static AnalysisProperties props(Map<String, String> overrides) {
        return new Binder(new MapConfigurationPropertySource(overrides))
                .bindOrCreate("analysis", AnalysisProperties.class);
    }

    private static JsonNode result(String marker) {
        return JSON.createObjectNode().put("repo", "psf/black").put("marker", marker);
    }

    private void saveAt(String repo, String sha, String version, String when) {
        now = Instant.parse(when);
        service.save(repo, sha, version, result(sha));
    }

    // ---- keys and SHA handling ----

    @Test
    void findForHeadMissesOnAnEmptyStore() {
        assertTrue(service.findForHead("psf/black", SHA_A, V1).isEmpty());
    }

    @Test
    void saveThenFindReturnsTheStoredResult() {
        service.save("psf/black", SHA_A, V1, result("one"));

        ScoredResultService.ScoredResult found = service.findForHead("psf/black", SHA_A, V1).orElseThrow();

        assertEquals("one", found.result().get("marker").asString());
        assertEquals(SHA_A, found.commitSha());
        assertEquals(V1, found.configVersion());
        assertEquals(now, found.scoredAt());
    }

    @Test
    void repoIsCaseInsensitiveAndShaIsNormalized() {
        service.save("PSF/Black", SHA_A.toUpperCase(), V1, result("one"));

        assertEquals("psf/black", rows.get(0).getRepo());
        assertEquals(SHA_A, rows.get(0).getCommitSha());
        assertTrue(service.findForHead("psf/BLACK", " " + SHA_A + " ", V1).isPresent());
    }

    @Test
    void anotherConfigVersionIsAnotherKey() {
        service.save("psf/black", SHA_A, V1, result("one"));

        assertTrue(service.findForHead("psf/black", SHA_A, "weights-v0.2").isEmpty());
        service.save("psf/black", SHA_A, "weights-v0.2", result("two"));
        assertEquals(2, rows.size());
    }

    @Test
    void savingTheSameKeyAgainKeepsTheFirstRow() {
        ScoredResultService.ScoredResult first = service.save("psf/black", SHA_A, V1, result("one"));
        now = now.plusSeconds(60);
        ScoredResultService.ScoredResult second = service.save("psf/black", SHA_A, V1, result("two"));

        assertEquals(1, rows.size());
        assertEquals("one", second.result().get("marker").asString());
        assertEquals(first.scoredAt(), second.scoredAt());
    }

    @Test
    void rejectsBadInput() {
        for (String sha : new String[] {null, "", "abc123", "g".repeat(40), SHA_A + "0"}) {
            AnalysisException e = assertThrows(AnalysisException.class, () -> service.findForHead("psf/black", sha, V1));
            assertEquals(ErrorCode.BAD_PARAMETER, e.code(), "sha: " + sha);
        }
        assertEquals(ErrorCode.BAD_PARAMETER,
                assertThrows(AnalysisException.class, () -> service.findForHead(" ", SHA_A, V1)).code());
        assertEquals(ErrorCode.BAD_PARAMETER,
                assertThrows(AnalysisException.class, () -> service.findForHead("psf/black", SHA_A, " ")).code());
        assertEquals(ErrorCode.BAD_PARAMETER,
                assertThrows(AnalysisException.class, () -> service.save("psf/black", SHA_A, V1, null)).code());
        assertEquals(ErrorCode.BAD_PARAMETER, assertThrows(AnalysisException.class,
                () -> service.save("psf/black", SHA_A, V1, JSON.createArrayNode())).code());
        assertTrue(rows.isEmpty());
    }

    @Test
    void anOversizedResultIsNotStored() {
        service = new ScoredResultService(repository, runner, scorer, githubInfo,
                props(Map.of("analysis.max-result-bytes", "10")), JSON, noTx(), Clock.systemUTC());

        AnalysisException e = assertThrows(AnalysisException.class,
                () -> service.save("psf/black", SHA_A, V1, result("one")));

        assertEquals(ErrorCode.INTERNAL_ERROR, e.code());
        assertTrue(rows.isEmpty());
    }

    private TransactionTemplate noTx() {
        PlatformTransactionManager txManager = mock(PlatformTransactionManager.class);
        when(txManager.getTransaction(any())).thenReturn(mock(TransactionStatus.class));
        return new TransactionTemplate(txManager);
    }

    // ---- retention ----

    @Test
    void keepsTheNewestThreePerRepo() {
        saveAt("psf/black", SHA_A, V1, "2026-01-01T00:00:00Z");
        saveAt("psf/black", SHA_B, V1, "2026-01-02T00:00:00Z");
        saveAt("psf/black", SHA_C, V1, "2026-01-03T00:00:00Z");
        assertEquals(3, rows.size());

        saveAt("psf/black", SHA_D, V1, "2026-01-04T00:00:00Z");

        assertEquals(List.of(SHA_B, SHA_C, SHA_D), rows.stream().map(ScoredResultEntity::getCommitSha).toList());
        assertTrue(service.findForHead("psf/black", SHA_A, V1).isEmpty());
    }

    @Test
    void retentionIsPerRepo() {
        saveAt("psf/black", SHA_A, V1, "2026-01-01T00:00:00Z");
        saveAt("pallets/flask", SHA_A, V1, "2026-01-01T00:00:00Z");
        saveAt("psf/black", SHA_B, V1, "2026-01-02T00:00:00Z");
        saveAt("psf/black", SHA_C, V1, "2026-01-03T00:00:00Z");
        saveAt("psf/black", SHA_D, V1, "2026-01-04T00:00:00Z");

        assertEquals(3, rows.stream().filter(r -> r.getRepo().equals("psf/black")).count());
        assertTrue(service.findForHead("pallets/flask", SHA_A, V1).isPresent());
    }

    @Test
    void retentionCountsAcrossConfigVersionsAndCanEvictTheCurrentOne() {
        saveAt("psf/black", SHA_A, "weights-v0.2", "2026-01-01T00:00:00Z"); // current config, oldest
        saveAt("psf/black", SHA_B, V1, "2026-01-02T00:00:00Z");
        saveAt("psf/black", SHA_C, V1, "2026-01-03T00:00:00Z");
        saveAt("psf/black", SHA_D, V1, "2026-01-04T00:00:00Z");

        assertTrue(service.findForHead("psf/black", SHA_A, "weights-v0.2").isEmpty());
        assertEquals(3, rows.size());
    }

    @Test
    void sameTimestampFallsBackToInsertOrder() {
        for (String sha : List.of(SHA_A, SHA_B, SHA_C, SHA_D)) {
            saveAt("psf/black", sha, V1, "2026-01-01T00:00:00Z");
        }

        assertEquals(List.of(SHA_B, SHA_C, SHA_D), rows.stream().map(ScoredResultEntity::getCommitSha).toList());
    }

    @Test
    void aDuplicateSaveDoesNotTrimAnything() {
        saveAt("psf/black", SHA_A, V1, "2026-01-01T00:00:00Z");
        saveAt("psf/black", SHA_B, V1, "2026-01-02T00:00:00Z");
        saveAt("psf/black", SHA_C, V1, "2026-01-03T00:00:00Z");

        service.save("psf/black", SHA_A, V1, result("again"));

        assertEquals(3, rows.size());
        verify(repository, never()).deleteAllById(any());
    }

    // ---- score if missing ----

    private void cloneAt(String headSha, GitHistorySource history) throws Exception {
        when(runner.withFreshClone(any(), any())).thenAnswer(inv -> {
            AnalysisRunner.CloneAction<?> action = inv.getArgument(1);
            return action.apply(new AnalysisRunner.FreshClone(headSha, history));
        });
    }

    @Test
    void scoreIfMissingScoresAndStoresUnderTheRealHead() throws Exception {
        RepoUrl repo = RepoUrl.parse("https://github.com/Psf/Black");
        GitHistorySource history = mock(GitHistorySource.class);
        cloneAt(SHA_B, history);
        when(scorer.score(repo, history)).thenReturn(result("fresh"));

        ScoredResultService.ScoredResult scored = service.scoreIfMissing(repo);

        assertEquals(SHA_B, scored.commitSha());
        assertEquals(V1, scored.configVersion());
        assertEquals("fresh", scored.result().get("marker").asString());
        assertEquals(1, rows.size());
        assertEquals("psf/black", rows.get(0).getRepo());
        assertEquals(SHA_B, rows.get(0).getCommitSha());
    }

    @Test
    void scoreIfMissingReturnsTheStoredResultWithoutScoring() throws Exception {
        RepoUrl repo = RepoUrl.parse("https://github.com/psf/black");
        service.save("psf/black", SHA_B, V1, result("stored"));
        cloneAt(SHA_B, mock(GitHistorySource.class));

        ScoredResultService.ScoredResult scored = service.scoreIfMissing(repo);

        assertEquals("stored", scored.result().get("marker").asString());
        verify(scorer, never()).score(any(), any());
        assertEquals(1, rows.size());
    }

    @Test
    void aStoredResultForAnotherShaOrConfigDoesNotCount() throws Exception {
        RepoUrl repo = RepoUrl.parse("https://github.com/psf/black");
        service.save("psf/black", SHA_A, V1, result("old head"));
        service.save("psf/black", SHA_B, "weights-v0.0", result("old config"));
        GitHistorySource history = mock(GitHistorySource.class);
        cloneAt(SHA_B, history);
        when(scorer.score(repo, history)).thenReturn(result("fresh"));

        ScoredResultService.ScoredResult scored = service.scoreIfMissing(repo);

        assertEquals("fresh", scored.result().get("marker").asString());
        assertEquals(3, rows.size());
    }

    @Test
    void scoreIfMissingChecksTheRepoSizeBeforeAnyGitWork() throws Exception {
        RepoUrl repo = RepoUrl.parse("https://github.com/psf/black");
        when(githubInfo.sizeKb(repo)).thenReturn(500L * 1024 + 1);

        AnalysisException e = assertThrows(AnalysisException.class, () -> service.scoreIfMissing(repo));

        assertEquals(ErrorCode.REPO_TOO_LARGE, e.code());
        verify(runner, never()).withFreshClone(any(), any());
        assertTrue(rows.isEmpty());
    }

    @Test
    void scoreIfMissingAcceptsARepoExactlyAtTheLimit() throws Exception {
        RepoUrl repo = RepoUrl.parse("https://github.com/psf/black");
        when(githubInfo.sizeKb(repo)).thenReturn(500L * 1024);
        GitHistorySource history = mock(GitHistorySource.class);
        cloneAt(SHA_A, history);
        when(scorer.score(repo, history)).thenReturn(result("fresh"));

        assertEquals(SHA_A, service.scoreIfMissing(repo).commitSha());
    }

    @Test
    void aCloneFailureStoresNothing() throws Exception {
        RepoUrl repo = RepoUrl.parse("https://github.com/psf/black");
        AnalysisException failure = new AnalysisException(ErrorCode.INTERNAL_ERROR, "Fetching the repository failed.");
        when(runner.withFreshClone(any(), any())).thenThrow(failure);

        assertSame(failure, assertThrows(AnalysisException.class, () -> service.scoreIfMissing(repo)));
        assertTrue(rows.isEmpty());
        verify(scorer, never()).score(any(), any());
    }

    @Test
    void aScoringFailureStoresNothing() throws Exception {
        RepoUrl repo = RepoUrl.parse("https://github.com/psf/black");
        GitHistorySource history = mock(GitHistorySource.class);
        cloneAt(SHA_A, history);
        when(scorer.score(repo, history))
                .thenThrow(new AnalysisException(ErrorCode.INTERNAL_ERROR, "Scoring the repository failed."));

        assertThrows(AnalysisException.class, () -> service.scoreIfMissing(repo));
        assertTrue(rows.isEmpty());
    }

    @Test
    void aMissingScoringConfigFailsBeforeAnyGitWork() throws Exception {
        RepoUrl repo = RepoUrl.parse("https://github.com/psf/black");
        when(scorer.configVersion())
                .thenThrow(new AnalysisException(ErrorCode.INTERNAL_ERROR, "Scoring configuration is not available."));

        AnalysisException e = assertThrows(AnalysisException.class, () -> service.scoreIfMissing(repo));

        assertEquals(ErrorCode.INTERNAL_ERROR, e.code());
        verify(runner, never()).withFreshClone(any(), any());
        assertFalse(service.findForHead("psf/black", SHA_A, V1).isPresent());
    }
}
