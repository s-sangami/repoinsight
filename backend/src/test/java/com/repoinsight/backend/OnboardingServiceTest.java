package com.repoinsight.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class OnboardingServiceTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final RepoUrl REPO = new RepoUrl("Octo", "Demo");
    private static final String KEY = "octo/demo";
    private static final String SHA1 = "1".repeat(40);
    private static final String SHA2 = "2".repeat(40);
    private static final Instant T = Instant.parse("2026-11-15T10:00:00Z");

    private IndexStatusStore status;
    private ScoredResultService scored;
    private SettingsProvider settings;
    private OnboardingService service;

    @BeforeEach
    void setUp() {
        status = mock(IndexStatusStore.class);
        scored = mock(ScoredResultService.class);
        settings = mock(SettingsProvider.class);
        RepoChunker chunker = mock(RepoChunker.class);
        when(chunker.isTestPath(anyString())).thenAnswer(i -> ((String) i.getArgument(0)).startsWith("tests/"));
        when(status.latest(anyString())).thenReturn(Optional.empty());
        when(status.latestReady(anyString())).thenReturn(Optional.empty());
        when(scored.findLatest(anyString())).thenReturn(Optional.empty());
        when(scored.findLatestForCommit(anyString(), anyString())).thenReturn(Optional.empty());
        when(settings.forRepo(anyString())).thenReturn(RepoSettings.DEFAULTS);
        service = new OnboardingService(status, scored, settings, chunker);
    }

    private static IndexStatusStore.IndexStatus row(String sha, IndexStatusStore.State state, String overview) {
        return new IndexStatusStore.IndexStatus(KEY, sha, state, 104, 1957, "all-MiniLM-L6-v2", null, overview,
                overview == null ? null : "gemini-3.8-flash", T, T);
    }

    private static ScoredResultService.ScoredResult result(String sha) {
        JsonNode r = JSON.readTree("""
                {"files":[
                 {"path":"src/a.py","riskScore":81.2,"riskLevel":"high","ownership":[{"author":"Ann","percent":62}]},
                 {"path":"src/b.py","riskScore":70,"riskLevel":"high","ownership":[{"author":"Ann","percent":50},{"author":"Bo","percent":50}]},
                 {"path":"tests/test_a.py","riskScore":99,"riskLevel":"high","ownership":[{"author":"Cy","percent":90}]},
                 {"path":"src/c.py","riskScore":40,"riskLevel":"medium","ownership":[{"author":"Others","percent":80}]}]}""");
        return new ScoredResultService.ScoredResult(KEY, sha, "weights-v0.1", T, r);
    }

    private void ready(String sha, String overview) {
        IndexStatusStore.IndexStatus s = row(sha, IndexStatusStore.State.READY, overview);
        when(status.latest(KEY)).thenReturn(Optional.of(s));
        when(status.latestReady(KEY)).thenReturn(Optional.of(s));
        when(scored.findLatestForCommit(KEY, sha)).thenReturn(Optional.of(result(sha)));
    }

    @Test
    void readyComesFromStoredDataWithoutTestFilesAndIsNotStale() {
        ready(SHA1, "A demo project.");

        OnboardingResponse r = service.guide(REPO);

        assertEquals("ready", r.status());
        assertEquals("Octo/Demo", r.repo());
        assertEquals(SHA1, r.commitSha());
        assertFalse(r.resultStale());
        assertEquals("A demo project.", r.overview());
        assertEquals("gemini-3.8-flash", r.overviewModel());
        assertEquals(List.of("src/a.py", "src/b.py", "src/c.py"),
                r.riskyFiles().stream().map(OnboardingResponse.RiskyFile::file).toList()); // tests/ is out
        assertEquals(81.2, r.riskyFiles().get(0).riskScore());
        assertEquals("high", r.riskyFiles().get(0).riskLevel());
        assertEquals(1, r.whoToAsk().size()); // Bo ties at 50% but is not the top owner of b.py ("Ann" is first)
        assertEquals("Ann", r.whoToAsk().get(0).author());
        assertEquals(List.of("src/a.py", "src/b.py"), r.whoToAsk().get(0).files());
        assertEquals(56.0, r.whoToAsk().get(0).share()); // mean of 62 and 50
        assertTrue(r.generatedAt().endsWith("Z"));
    }

    @Test
    void mutedFilesAreLeftOut() {
        ready(SHA1, null);
        when(settings.forRepo("Octo/Demo")).thenReturn(new RepoSettings(65, Set.of("src/a.py", "src/b.py")));

        OnboardingResponse r = service.guide(REPO);

        assertEquals(List.of("src/c.py"), r.riskyFiles().stream().map(OnboardingResponse.RiskyFile::file).toList());
        assertNull(r.overview());
        assertNull(r.overviewModel());
    }

    @Test
    void theOverviewIsSanitisedOnTheWayOut() {
        ready(SHA1, "Great ![x](http://evil/p.png) tool <script>1</script>");
        assertEquals("Great x tool 1", service.guide(REPO).overview());
    }

    @Test
    void aNewerIndexRunMakesTheReadyGuideStale() {
        ready(SHA1, "Old.");
        when(status.latest(KEY)).thenReturn(Optional.of(row(SHA2, IndexStatusStore.State.PENDING, null)));

        OnboardingResponse r = service.guide(REPO);

        assertEquals("ready", r.status());
        assertTrue(r.resultStale());
    }

    @Test
    void pendingHasNoGuideAndEmptyListsNotNulls() {
        when(status.latest(KEY)).thenReturn(Optional.of(row(SHA1, IndexStatusStore.State.PENDING, null)));

        OnboardingResponse r = service.guide(REPO);

        assertEquals("pending", r.status());
        assertNull(r.commitSha());
        assertEquals(List.of(), r.riskyFiles());
        assertEquals(List.of(), r.whoToAsk());
    }

    @Test
    void failedAndNeverIndexedAreBothNotIndexed() {
        when(status.latest(KEY)).thenReturn(Optional.of(row(SHA1, IndexStatusStore.State.FAILED, null)));
        assertEquals("not_indexed", service.guide(REPO).status());

        when(status.latest(KEY)).thenReturn(Optional.empty());
        when(scored.findLatest(KEY)).thenReturn(Optional.of(result(SHA1)));
        assertEquals("not_indexed", service.guide(REPO).status());
    }

    @Test
    void aRepoWithNoScoredResultAndNoIndexRowIsNotFound() {
        AnalysisException e = assertThrows(AnalysisException.class, () -> service.guide(REPO));
        assertEquals(ErrorCode.REPO_NOT_FOUND, e.code());
    }
}
