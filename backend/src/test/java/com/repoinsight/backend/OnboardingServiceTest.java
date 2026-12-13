package com.repoinsight.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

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
    private static final Instant T = Instant.parse("2026-11-15T10:00:00.789Z");

    private IndexStatusStore status;
    private ScoredResultService scored;
    private SettingsProvider settings;
    private OnboardingService service;

    @BeforeEach
    void setUp() {
        status = mock(IndexStatusStore.class);
        scored = mock(ScoredResultService.class);
        when(status.latest(anyString())).thenReturn(Optional.empty());
        when(status.latestReady(anyString())).thenReturn(Optional.empty());
        when(scored.findLatest(anyString())).thenReturn(Optional.empty());
        when(scored.findLatestForCommit(anyString(), anyString())).thenReturn(Optional.empty());
        settings = mock(SettingsProvider.class);
        when(settings.forRepo(anyString())).thenReturn(RepoSettings.DEFAULTS);
        RepoChunker chunker = mock(RepoChunker.class);
        when(chunker.isTestPath(anyString())).thenAnswer(i -> ((String) i.getArgument(0)).startsWith("tests/"));
        service = new OnboardingService(status, scored, settings, chunker);
    }

    @Test
    void mutedFilesAreLeftOutOfTheRiskyListAndTheOwnerList() {
        IndexStatusStore.IndexStatus ready = row(SHA1, IndexStatusStore.State.READY, null, "Overview.");
        when(status.latest(KEY)).thenReturn(Optional.of(ready));
        when(status.latestReady(KEY)).thenReturn(Optional.of(ready));
        when(scored.findLatestForCommit(KEY, SHA1)).thenReturn(Optional.of(result(SHA1)));
        when(settings.forRepo("Octo/Demo")).thenReturn(new RepoSettings(65, java.util.Set.of("src/a.py", "src/b.py")));

        OnboardingResponse r = service.guide(REPO);

        assertEquals(List.of(), r.riskyFiles());
        assertEquals(List.of(), r.whoToAsk());
        assertFalse(r.guide().contains("src/a.py"));
    }

    @Test
    void theOverviewIsSanitisedOnTheWayOutEvenIfStoredRaw() {
        IndexStatusStore.IndexStatus ready = row(SHA1, IndexStatusStore.State.READY, null,
                "Great ![x](http://evil/p.png) tool, see [docs](http://evil) <script>1</script>.");
        when(status.latest(KEY)).thenReturn(Optional.of(ready));
        when(status.latestReady(KEY)).thenReturn(Optional.of(ready));
        when(scored.findLatestForCommit(KEY, SHA1)).thenReturn(Optional.of(result(SHA1)));

        OnboardingResponse r = service.guide(REPO);

        assertEquals("Great x tool, see docs 1.", r.overview());
        assertFalse(r.guide().contains("evil"));
    }

    private static IndexStatusStore.IndexStatus row(String sha, IndexStatusStore.State state, String error,
                                                    String overview) {
        return new IndexStatusStore.IndexStatus(KEY, sha, state, 104, 1957, "all-MiniLM-L6-v2", error, overview,
                overview == null ? null : "gemini-3.8-flash", T, T);
    }

    private static ScoredResultService.ScoredResult result(String sha) {
        JsonNode r = JSON.readTree("""
                {"files":[{"path":"src/a.py","riskScore":81.2,"riskLevel":"high","reliable":true,"reasons":["r"],
                  "ownership":[{"author":"Ann","percent":62}],"coChanged":["src/b.py"]}]}""");
        return new ScoredResultService.ScoredResult(KEY, sha, "weights-v0.1", T, r);
    }

    @Test
    void readyGuideComesFromStoredDataAndIsNotStale() {
        IndexStatusStore.IndexStatus ready = row(SHA1, IndexStatusStore.State.READY, null, "A demo project.");
        when(status.latest(KEY)).thenReturn(Optional.of(ready));
        when(status.latestReady(KEY)).thenReturn(Optional.of(ready));
        when(scored.findLatestForCommit(KEY, SHA1)).thenReturn(Optional.of(result(SHA1)));

        OnboardingResponse r = service.guide(REPO);

        assertEquals("Octo/Demo", r.repo());
        assertEquals(SHA1, r.commitSha());
        assertFalse(r.resultStale());
        assertEquals("ready", r.indexStatus().state());
        assertEquals(104, r.indexStatus().fileCount());
        assertEquals(1957, r.indexStatus().chunkCount());
        assertEquals("2026-11-15T10:00:00Z", r.indexStatus().updatedAt()); // whole seconds
        assertEquals("A demo project.", r.overview());
        assertEquals("gemini-3.8-flash", r.overviewModel());
        assertEquals("src/a.py", r.riskyFiles().get(0).path());
        assertEquals("Ann", r.whoToAsk().get(0).author());
        assertTrue(r.guide().contains("A demo project."));
        assertTrue(r.guide().contains("`src/a.py` - risk 81.2 (high)"));
        assertNotNull(r.note());
        verify(scored, never()).findLatest(anyString()); // the commit's own result was found
    }

    @Test
    void aReadyIndexWithoutAnOverviewStillGivesTheGuide() {
        IndexStatusStore.IndexStatus ready = row(SHA1, IndexStatusStore.State.READY, null, null);
        when(status.latest(KEY)).thenReturn(Optional.of(ready));
        when(status.latestReady(KEY)).thenReturn(Optional.of(ready));
        when(scored.findLatestForCommit(KEY, SHA1)).thenReturn(Optional.of(result(SHA1)));

        OnboardingResponse r = service.guide(REPO);

        assertNull(r.overview());
        assertNull(r.overviewModel());
        assertTrue(r.guide().contains("_No overview is available for this repository yet._"));
        assertEquals(1, r.riskyFiles().size());
    }

    @Test
    void anEvictedResultFallsBackToTheNewestOneAndIsMarkedStale() {
        IndexStatusStore.IndexStatus ready = row(SHA1, IndexStatusStore.State.READY, null, "Overview.");
        when(status.latest(KEY)).thenReturn(Optional.of(ready));
        when(status.latestReady(KEY)).thenReturn(Optional.of(ready));
        when(scored.findLatest(KEY)).thenReturn(Optional.of(result(SHA2))); // SHA1's result was evicted

        OnboardingResponse r = service.guide(REPO);

        assertEquals(SHA2, r.commitSha()); // the data really is from SHA2
        assertEquals(SHA1, r.indexStatus().commitSha());
        assertTrue(r.resultStale());
        assertEquals(1, r.riskyFiles().size());
    }

    @Test
    void aNewerCommitStillIndexingKeepsServingTheReadyGuideButMarksItStale() {
        IndexStatusStore.IndexStatus ready = row(SHA1, IndexStatusStore.State.READY, null, "Overview.");
        IndexStatusStore.IndexStatus pending = row(SHA2, IndexStatusStore.State.PENDING, null, null);
        when(status.latest(KEY)).thenReturn(Optional.of(pending));
        when(status.latestReady(KEY)).thenReturn(Optional.of(ready));
        when(scored.findLatestForCommit(KEY, SHA1)).thenReturn(Optional.of(result(SHA1)));

        OnboardingResponse r = service.guide(REPO);

        assertEquals("pending", r.indexStatus().state()); // the newest row, so the UI can say "updating"
        assertEquals(SHA2, r.indexStatus().commitSha());
        assertEquals(SHA1, r.commitSha());
        assertTrue(r.resultStale());
        assertNotNull(r.guide());
        assertEquals("Overview.", r.overview());
    }

    @Test
    void aNewerFailedIndexAlsoMarksTheOlderReadyGuideStale() {
        IndexStatusStore.IndexStatus ready = row(SHA1, IndexStatusStore.State.READY, null, "Overview.");
        IndexStatusStore.IndexStatus failed = row(SHA2, IndexStatusStore.State.FAILED, "Indexing failed unexpectedly.", null);
        when(status.latest(KEY)).thenReturn(Optional.of(failed));
        when(status.latestReady(KEY)).thenReturn(Optional.of(ready));
        when(scored.findLatestForCommit(KEY, SHA1)).thenReturn(Optional.of(result(SHA1)));

        OnboardingResponse r = service.guide(REPO);

        assertEquals("failed", r.indexStatus().state());
        assertEquals("Indexing failed unexpectedly.", r.indexStatus().error());
        assertTrue(r.resultStale());
        assertNotNull(r.guide());
    }

    @Test
    void aReadyIndexWhoseResultsAreAllGoneGivesAnEmptyStaleGuide() {
        IndexStatusStore.IndexStatus ready = row(SHA1, IndexStatusStore.State.READY, null, "Overview.");
        when(status.latest(KEY)).thenReturn(Optional.of(ready));
        when(status.latestReady(KEY)).thenReturn(Optional.of(ready));

        OnboardingResponse r = service.guide(REPO);

        assertEquals(List.of(), r.riskyFiles());
        assertEquals(List.of(), r.whoToAsk());
        assertTrue(r.resultStale());
        assertEquals("Overview.", r.overview());
    }

    @Test
    void pendingHasNoGuideButEmptyListsNotNulls() {
        when(status.latest(KEY)).thenReturn(Optional.of(row(SHA1, IndexStatusStore.State.PENDING, null, null)));

        OnboardingResponse r = service.guide(REPO);

        assertEquals("pending", r.indexStatus().state());
        assertEquals(SHA1, r.indexStatus().commitSha());
        assertNull(r.guide());
        assertNull(r.overview());
        assertNull(r.commitSha());
        assertFalse(r.resultStale());
        assertEquals(List.of(), r.riskyFiles());
        assertEquals(List.of(), r.whoToAsk());
    }

    @Test
    void failedReportsTheStoredMessage() {
        when(status.latest(KEY)).thenReturn(Optional.of(
                row(SHA1, IndexStatusStore.State.FAILED, "No Python files or README were found to index.", null)));

        OnboardingResponse r = service.guide(REPO);

        assertEquals("failed", r.indexStatus().state());
        assertEquals("No Python files or README were found to index.", r.indexStatus().error());
        assertNull(r.guide());
    }

    @Test
    void analysedButNeverIndexedIsNotIndexedButStillListsRiskyFilesAndOwners() {
        when(scored.findLatest(KEY)).thenReturn(Optional.of(result(SHA1)));

        OnboardingResponse r = service.guide(REPO);

        assertEquals("not_indexed", r.indexStatus().state());
        assertNull(r.indexStatus().commitSha());
        assertNull(r.overview());
        assertNull(r.overviewModel());
        assertEquals(SHA1, r.commitSha());
        assertFalse(r.resultStale());
        assertEquals("src/a.py", r.riskyFiles().get(0).path());
        assertEquals("Ann", r.whoToAsk().get(0).author());
        assertTrue(r.guide().contains("not indexed yet"));
        assertTrue(r.guide().contains("src/a.py"));
    }

    @Test
    void testPathsAreLeftOutOfTheRiskyList() {
        JsonNode j = JSON.readTree("""
                {"files":[{"path":"tests/test_a.py","riskScore":99,"riskLevel":"high","ownership":[]},
                          {"path":"src/a.py","riskScore":10,"riskLevel":"low","ownership":[]}]}""");
        when(scored.findLatest(KEY)).thenReturn(Optional.of(new ScoredResultService.ScoredResult(KEY, SHA1, "w", T, j)));

        assertEquals(List.of("src/a.py"),
                service.guide(REPO).riskyFiles().stream().map(OnboardingResponse.RiskyFile::path).toList());
    }

    @Test
    void theOverviewInTheGuideIsSanitisedToo() {
        IndexStatusStore.IndexStatus ready = row(SHA1, IndexStatusStore.State.READY, null,
                "Nice <img src=x onerror=alert(1)> tool [click](javascript:alert(1)) https://evil.example/p done.");
        when(status.latest(KEY)).thenReturn(Optional.of(ready));
        when(status.latestReady(KEY)).thenReturn(Optional.of(ready));
        when(scored.findLatestForCommit(KEY, SHA1)).thenReturn(Optional.of(result(SHA1)));

        OnboardingResponse r = service.guide(REPO);

        for (String text : List.of(r.overview(), r.guide())) {
            assertFalse(text.contains("<img") || text.contains("javascript:") || text.contains("evil.example"), text);
        }
        assertTrue(r.guide().contains("Nice  tool click (link removed) done."));
    }

    @Test
    void aRepoThatWasNeverAnalysedIsNotFound() {
        AnalysisException e = assertThrows(AnalysisException.class, () -> service.guide(REPO));

        assertEquals(ErrorCode.REPO_NOT_FOUND, e.code());
        assertTrue(e.getMessage().contains("Octo/Demo"));
    }

    @Test
    void theRepoIsLookedUpCaseInsensitively() {
        IndexStatusStore.IndexStatus pending = row(SHA1, IndexStatusStore.State.PENDING, null, null);
        when(status.latest("octo/demo")).thenReturn(Optional.of(pending));

        OnboardingResponse r = service.guide(new RepoUrl("OCTO", "DeMo"));

        assertEquals("pending", r.indexStatus().state());
        assertEquals("OCTO/DeMo", r.repo()); // echoed as asked, looked up lower-case
        verify(status).latest("octo/demo");
    }

    @Test
    void aTruncatedStoredOverviewIsServedEndingAtAFullSentenceInBothOverviewAndGuide() {
        IndexStatusStore.IndexStatus ready = row(SHA1, IndexStatusStore.State.READY, null,
                "Pytest is a testing framework. It supports auto-discovery of test modules and functions");
        when(status.latest(KEY)).thenReturn(Optional.of(ready));
        when(status.latestReady(KEY)).thenReturn(Optional.of(ready));
        when(scored.findLatestForCommit(KEY, SHA1)).thenReturn(Optional.of(result(SHA1)));

        OnboardingResponse r = service.guide(REPO);

        assertEquals("Pytest is a testing framework.", r.overview());
        assertTrue(r.guide().contains("Pytest is a testing framework."));
        assertFalse(r.guide().contains("auto-discovery"));
    }

    @Test
    void readyWithANullOverviewWorksAndTheGuideNeverSaysNull() {
        IndexStatusStore.IndexStatus ready = row(SHA1, IndexStatusStore.State.READY, null, null);
        when(status.latest(KEY)).thenReturn(Optional.of(ready));
        when(status.latestReady(KEY)).thenReturn(Optional.of(ready));
        when(scored.findLatestForCommit(KEY, SHA1)).thenReturn(Optional.of(result(SHA1)));

        OnboardingResponse r = service.guide(REPO);

        assertEquals("ready", r.indexStatus().state());
        assertNull(r.overview());
        assertNull(r.overviewModel());
        assertFalse(r.guide().toLowerCase().contains("null"));
        assertTrue(r.guide().contains("No overview is available"));
    }
}
