package com.repoinsight.backend;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class PullRequestPublishersTest {

    private static final RepoUrl REPO = new RepoUrl("a", "b");
    private static final WebhookEvents.PullRequestEvent EVENT =
            new WebhookEvents.PullRequestEvent("synchronize", "a/b", 7, "abcdef1", 99, "octo");

    private GitHubInstallationClient github;

    @BeforeEach
    void setUp() {
        github = mock(GitHubInstallationClient.class);
    }

    private static PullRequestReview review(String level, boolean reliable) {
        return new PullRequestReview("a/b", 7, "b".repeat(40), 65,
                List.of(new PullRequestReview.FileReview("a.py", 90, level, reliable, "Ann", List.of(), false)),
                List.of(), List.of());
    }

    @Test
    void postsANewCommentWhenThereIsNone() {
        when(github.findComment(99, REPO, 7, ReviewMarkdown.MARKER)).thenReturn(Optional.empty());

        new PullRequestCommentPoster(github).postComments(EVENT, review("HIGH", true));

        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        verify(github).createComment(eq(99L), eq(REPO), eq(7L), body.capture());
        assertTrue(body.getValue().startsWith(ReviewMarkdown.MARKER));
        verify(github, never()).updateComment(anyLong(), any(), anyLong(), anyString());
    }

    @Test
    void editsTheExistingCommentInsteadOfPostingAnother() {
        when(github.findComment(99, REPO, 7, ReviewMarkdown.MARKER)).thenReturn(Optional.of(
                new GitHubInstallationClient.IssueComment(42, ReviewMarkdown.MARKER, new GitHubInstallationClient.CommentUser("Bot"))));

        new PullRequestCommentPoster(github).postComments(EVENT, review("HIGH", true));

        verify(github).updateComment(eq(99L), eq(REPO), eq(42L), anyString());
        verify(github, never()).createComment(anyLong(), any(), anyLong(), anyString());
    }

    private void existing(String body) {
        when(github.findComment(99, REPO, 7, ReviewMarkdown.MARKER)).thenReturn(Optional.of(
                new GitHubInstallationClient.IssueComment(42, body, new GitHubInstallationClient.CommentUser("Bot"))));
    }

    private static String markerFor(String sha) {
        return ReviewMarkdown.marker(sha) + "\nold";
    }

    @Test
    void newCommentsRecordTheHeadShaInTheMarker() {
        when(github.findComment(99, REPO, 7, ReviewMarkdown.MARKER)).thenReturn(Optional.empty());

        new PullRequestCommentPoster(github).postComments(EVENT, review("HIGH", true));

        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        verify(github).createComment(eq(99L), eq(REPO), eq(7L), body.capture());
        assertTrue(body.getValue().startsWith("<!-- repoinsight:risk-review sha=abcdef1 -->"));
    }

    @Test
    void skipsTheUpdateWhenTheExistingCommentIsForANewerCommit() {
        existing(markerFor("1234567"));
        when(github.compareStatus(99, REPO, "1234567", "abcdef1")).thenReturn("behind");

        new PullRequestCommentPoster(github).postComments(EVENT, review("HIGH", true));

        verify(github, never()).updateComment(anyLong(), any(), anyLong(), anyString());
        verify(github, never()).createComment(anyLong(), any(), anyLong(), anyString());
    }

    @Test
    void updatesWhenTheExistingCommentIsForAnOlderCommit() {
        existing(markerFor("1234567"));
        when(github.compareStatus(99, REPO, "1234567", "abcdef1")).thenReturn("ahead");

        new PullRequestCommentPoster(github).postComments(EVENT, review("HIGH", true));

        verify(github).updateComment(eq(99L), eq(REPO), eq(42L), anyString());
    }

    @Test
    void updatesAfterAForcePushAndForTheSameCommit() {
        existing(markerFor("1234567"));
        when(github.compareStatus(99, REPO, "1234567", "abcdef1")).thenReturn("diverged");
        new PullRequestCommentPoster(github).postComments(EVENT, review("HIGH", true));
        verify(github).updateComment(eq(99L), eq(REPO), eq(42L), anyString());

        existing(markerFor("abcdef1"));
        new PullRequestCommentPoster(github).postComments(EVENT, review("HIGH", true));
        verify(github, times(2)).updateComment(eq(99L), eq(REPO), eq(42L), anyString());
        verify(github, times(1)).compareStatus(anyLong(), any(), anyString(), anyString());
    }

    @Test
    void updatesACommentWithoutAShaAndWhenTheComparisonFails() {
        existing(ReviewMarkdown.MARKER + " -->\nold");
        new PullRequestCommentPoster(github).postComments(EVENT, review("HIGH", true));
        verify(github, never()).compareStatus(anyLong(), any(), anyString(), anyString());
        verify(github).updateComment(eq(99L), eq(REPO), eq(42L), anyString());

        existing(markerFor("1234567"));
        when(github.compareStatus(99, REPO, "1234567", "abcdef1"))
                .thenThrow(new AnalysisException(ErrorCode.REPO_NOT_FOUND, "gone"));
        new PullRequestCommentPoster(github).postComments(EVENT, review("HIGH", true));
        verify(github, times(2)).updateComment(eq(99L), eq(REPO), eq(42L), anyString());
    }

    @Test
    void unavailableCheckIsNeutralWithASafeMessage() {
        new RiskCheckRunPublisher(github).createUnavailableCheckRun(EVENT);

        ArgumentCaptor<String> summary = ArgumentCaptor.forClass(String.class);
        verify(github).createCheckRun(eq(99L), eq(REPO), eq("abcdef1"), eq("RepoInsight risk check"),
                eq("neutral"), eq("Could not analyse this PR"), summary.capture());
        assertTrue(summary.getValue().contains("not a risk finding"));
    }

    @Test
    void checkRunIsPostedOnTheHeadShaAndIsRedForAReliableHighFile() {
        new RiskCheckRunPublisher(github).createCheckRun(EVENT, review("HIGH", true));

        verify(github).createCheckRun(eq(99L), eq(REPO), eq("abcdef1"), eq("RepoInsight risk check"),
                eq("failure"), anyString(), anyString());
    }

    @Test
    void checkRunStaysGreenForALimitedHistoryHighFile() {
        new RiskCheckRunPublisher(github).createCheckRun(EVENT, review("HIGH", false));

        verify(github).createCheckRun(eq(99L), eq(REPO), eq("abcdef1"), eq("RepoInsight risk check"),
                eq("success"), anyString(), anyString());
    }
}
