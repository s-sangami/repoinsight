package com.repoinsight.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class PullRequestReviewServiceTest {

    private static final String SHA = "a".repeat(40);
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private JavaScorer scorer;
    private PullRequestReviewService service;

    @BeforeEach
    void setUp() {
        scorer = mock(JavaScorer.class);
        when(scorer.highRisk()).thenReturn(65.0);
        when(scorer.mediumRisk()).thenReturn(40.0);
        service = new PullRequestReviewService(mock(GitHubInstallationClient.class), mock(ScoredResultService.class),
                mock(SettingsProvider.class), scorer);
    }

    private static String file(String path, double score, String level, boolean reliable, String owners,
                               String coChanged) {
        return "{\"path\":\"" + path + "\",\"riskScore\":" + score + ",\"riskLevel\":\"" + level
                + "\",\"reliable\":" + reliable + ",\"ownership\":[" + owners + "],\"coChanged\":[" + coChanged + "]}";
    }

    private static String owner(String name) {
        return "{\"author\":\"" + name + "\",\"percent\":50.0}";
    }

    private static ScoredResultService.ScoredResult scored(String... files) {
        JsonNode result = JSON.readTree("{\"repo\":\"a/b\",\"files\":[" + String.join(",", files) + "]}");
        return new ScoredResultService.ScoredResult("a/b", SHA, "weights-v0.1", Instant.EPOCH, result);
    }

    private static WebhookEvents.PullRequestEvent event(String author) {
        return new WebhookEvents.PullRequestEvent("opened", "a/b", 7, "h".repeat(40), 99, author);
    }

    private static GitHubInstallationClient.PrFile changed(String name) {
        return new GitHubInstallationClient.PrFile(name, "modified", null);
    }

    private PullRequestReview run(String author, RepoSettings settings, ScoredResultService.ScoredResult scored,
                                  GitHubInstallationClient.PrFile... files) {
        return service.build(event(author), List.of(files), scored, settings);
    }

    @Test
    void keepsOnlyTouchedFilesInScoreOrderAndRecordsTheScoredSha() {
        PullRequestReview review = run("octo", RepoSettings.DEFAULTS, scored(
                file("a.py", 80, "high", true, owner("Ann"), ""),
                file("b.py", 50, "medium", true, owner("Bob"), ""),
                file("c.py", 10, "low", true, owner("Cy"), "")), changed("c.py"), changed("a.py"), changed("docs.md"));

        assertEquals(List.of("a.py", "c.py"), review.files().stream().map(PullRequestReview.FileReview::path).toList());
        assertEquals(SHA, review.baseSha());
        assertEquals(65, review.highThreshold());
    }

    @Test
    void deletedFilesAreSkippedAndARenamedFileCountsUnderItsNewName() {
        PullRequestReview review = run("octo", RepoSettings.DEFAULTS, scored(
                file("gone.py", 80, "high", true, owner("Ann"), ""),
                file("new.py", 70, "high", true, owner("Bob"), "")),
                new GitHubInstallationClient.PrFile("gone.py", "removed", null),
                new GitHubInstallationClient.PrFile("new.py", "renamed", "old.py"));

        assertEquals(List.of("new.py"), review.files().stream().map(PullRequestReview.FileReview::path).toList());
    }

    @Test
    void atTheConfigThresholdTheStoredLevelIsUsed() {
        // 65.0 is the rounded score of an unrounded 64.96, which the scorer stored as medium
        PullRequestReview review = run("octo", RepoSettings.DEFAULTS, scored(
                file("a.py", 65.0, "medium", true, owner("Ann"), "")), changed("a.py"));

        assertEquals("MEDIUM", review.files().get(0).level());
    }

    @Test
    void aCustomThresholdRecomputesTheLevel() {
        ScoredResultService.ScoredResult scored = scored(
                file("a.py", 79.1, "high", true, owner("Ann"), ""),
                file("b.py", 55.0, "medium", true, owner("Bob"), ""),
                file("c.py", 41.0, "medium", true, owner("Cy"), ""),
                file("d.py", 20.0, "low", true, owner("Di"), ""));
        var files = new GitHubInstallationClient.PrFile[] {changed("a.py"), changed("b.py"), changed("c.py"), changed("d.py")};

        PullRequestReview strict = run("octo", new RepoSettings(80, Set.of()), scored, files);
        assertEquals(List.of("MEDIUM", "MEDIUM", "MEDIUM", "LOW"),
                strict.files().stream().map(PullRequestReview.FileReview::level).toList());
        assertEquals(80, strict.highThreshold());

        PullRequestReview lax = run("octo", new RepoSettings(50, Set.of()), scored, files);
        assertEquals(List.of("HIGH", "HIGH", "MEDIUM", "LOW"),
                lax.files().stream().map(PullRequestReview.FileReview::level).toList());
    }

    @Test
    void mutedFilesStayInTheOutputFlaggedAndDropOutOfEverythingElse() {
        PullRequestReview review = run("octo", new RepoSettings(65, Set.of("a.py", "partner.py")), scored(
                file("a.py", 90, "high", true, owner("Ann"), "\"partner.py\""),
                file("b.py", 70, "high", true, owner("Bob"), "\"partner.py\",\"other.py\"")),
                changed("a.py"), changed("b.py"));

        assertEquals(2, review.files().size());
        assertTrue(review.files().get(0).isMuted());
        assertFalse(review.files().get(1).isMuted());
        assertEquals(1, review.mutedCount());
        assertEquals(List.of("b.py"), review.shownFiles().stream().map(PullRequestReview.FileReview::path).toList());
        assertEquals(List.of("b.py"), review.blockingFiles().stream().map(PullRequestReview.FileReview::path).toList());
        assertEquals(List.of("Bob"), review.reviewers());
        assertEquals(List.of("other.py"), review.missingPartners());
    }

    @Test
    void aHighFileWithLimitedHistoryDoesNotBlock() {
        PullRequestReview review = run("octo", RepoSettings.DEFAULTS, scored(
                file("a.py", 90, "high", false, owner("Ann"), "")), changed("a.py"));

        assertTrue(review.blockingFiles().isEmpty());
        assertEquals(1, review.limitedHistoryHighFiles().size());
        assertTrue(review.reviewers().isEmpty());
    }

    @Test
    void partnersExcludeEverythingThePrTouchesIncludingRenamedAwayPaths() {
        PullRequestReview review = service.build(event("octo"), List.of(
                changed("a.py"),
                new GitHubInstallationClient.PrFile("b.py", "renamed", "was_b.py"),
                new GitHubInstallationClient.PrFile("c.py", "removed", null)),
                scored(file("a.py", 90, "high", true, owner("Ann"), "\"b.py\",\"was_b.py\",\"c.py\",\"x.py\",\"x.py\"")),
                RepoSettings.DEFAULTS);

        assertEquals(List.of("x.py"), review.missingPartners());
    }

    @Test
    void partnersAreCapped() {
        StringBuilder partners = new StringBuilder();
        for (int i = 0; i < 25; i++) {
            partners.append(i == 0 ? "" : ",").append("\"p").append(i).append(".py\"");
        }
        PullRequestReview review = run("octo", RepoSettings.DEFAULTS, scored(
                file("a.py", 90, "high", true, owner("Ann"), partners.toString())), changed("a.py"));

        assertEquals(PullRequestReviewService.MAX_PARTNERS, review.missingPartners().size());
        assertEquals("p0.py", review.missingPartners().get(0));
    }

    @Test
    void reviewersAreDeduplicatedCaseInsensitivelyAndCappedAtThree() {
        PullRequestReview review = run("someone-else", RepoSettings.DEFAULTS, scored(
                file("a.py", 90, "high", true, owner("Ann"), ""),
                file("b.py", 88, "high", true, owner("ANN"), ""),
                file("c.py", 86, "high", true, owner("Bob"), ""),
                file("d.py", 84, "high", true, owner("Cy"), ""),
                file("e.py", 82, "high", true, owner("Di"), ""),
                file("f.py", 80, "high", true, owner("Ed"), "")),
                changed("a.py"), changed("b.py"), changed("c.py"), changed("d.py"), changed("e.py"), changed("f.py"));

        assertEquals(List.of("Ann", "Bob", "Cy"), review.reviewers());
    }

    @Test
    void thePrAuthorIsLeftOutWhenTheLoginMatchesAnOwnerName() {
        PullRequestReview review = run("ANN", RepoSettings.DEFAULTS, scored(
                file("a.py", 90, "high", true, owner("Ann"), ""),
                file("b.py", 80, "high", true, owner("Bob"), "")), changed("a.py"), changed("b.py"));

        assertEquals(List.of("Bob"), review.reviewers());
    }

    @Test
    void anUnmatchedAuthorStillGetsBotsExcludedAndTheCap() {
        PullRequestReview review = run("octo", RepoSettings.DEFAULTS, scored(
                file("a.py", 90, "high", true, owner("dependabot[bot]"), ""),
                file("b.py", 88, "high", true, owner("Ann"), ""),
                file("c.py", 86, "high", true, owner("Bob"), ""),
                file("d.py", 84, "high", true, owner("Cy"), ""),
                file("e.py", 82, "high", true, owner("Di"), "")),
                changed("a.py"), changed("b.py"), changed("c.py"), changed("d.py"), changed("e.py"));

        assertEquals(List.of("Ann", "Bob", "Cy"), review.reviewers());
        assertNull(review.files().get(0).topOwner());
    }

    @Test
    void topOwnerSkipsOthersAndBots() {
        JsonNode ownership = JSON.readTree("[{\"author\":\"Renovate[Bot]\"},{\"author\":\"Others\"},{\"author\":\"Ann\"}]");
        assertEquals("Ann", PullRequestReviewService.topOwner(ownership));
        assertNull(PullRequestReviewService.topOwner(JSON.readTree("[]")));
    }

    @Test
    void aFailingSettingsReadFailsTheReviewInsteadOfUsingDefaults() {
        GitHubInstallationClient github = mock(GitHubInstallationClient.class);
        ScoredResultService results = mock(ScoredResultService.class);
        SettingsProvider settings = mock(SettingsProvider.class);
        try {
            when(results.scoreIfMissing(org.mockito.ArgumentMatchers.any())).thenReturn(scored());
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
        when(settings.forRepo("a/b")).thenThrow(new IllegalStateException("db down"));

        assertThrows(IllegalStateException.class, () -> new PullRequestReviewService(github, results, settings, scorer)
                .review(event("octo")));
    }
}
