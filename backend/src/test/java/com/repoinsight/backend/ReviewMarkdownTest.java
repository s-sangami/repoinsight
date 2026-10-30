package com.repoinsight.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

class ReviewMarkdownTest {

    private static final String SHA = "0123456789abcdef0123456789abcdef01234567";

    private static PullRequestReview.FileReview file(String path, double score, String level, boolean reliable,
                                                     String owner, boolean muted) {
        return new PullRequestReview.FileReview(path, score, level, reliable, owner, List.of(), muted);
    }

    private static PullRequestReview review(List<PullRequestReview.FileReview> files, List<String> partners,
                                            List<String> reviewers) {
        return new PullRequestReview("a/b", 7, SHA, 65, files, partners, reviewers);
    }

    private static final String HEAD = "fedcba9876543210fedcba9876543210fedcba98";

    private static String comment(PullRequestReview review) {
        return ReviewMarkdown.comment(review, HEAD);
    }

    @Test
    void markerCarriesTheHeadShaAndRoundTrips() {
        String md = comment(review(List.of(), List.of(), List.of()));

        assertTrue(md.startsWith("<!-- repoinsight:risk-review sha=" + HEAD + " -->\n"));
        assertEquals(HEAD, ReviewMarkdown.markerSha(md));
        assertTrue(md.contains(ReviewMarkdown.MARKER));
    }

    @Test
    void aMarkerWithoutAShaOrWithJunkYieldsNone() {
        assertEquals(null, ReviewMarkdown.markerSha("<!-- repoinsight:risk-review -->\nold comment"));
        assertEquals(null, ReviewMarkdown.markerSha(null));
        assertEquals("<!-- repoinsight:risk-review -->", ReviewMarkdown.marker("not hex -->"));
        assertEquals("<!-- repoinsight:risk-review -->", ReviewMarkdown.marker(null));
    }

    @Test
    void commentHasMarkerTableFooterWithShaAndThreshold() {
        String md = comment(review(List.of(
                file("src/app.py", 79.1, "HIGH", true, "Ann", false),
                file("src/util.py", 9.8, "LOW", true, null, false)), List.of(), List.of()));

        assertTrue(md.startsWith(ReviewMarkdown.MARKER));
        assertTrue(md.contains("| file | score | level | top owner |"));
        assertTrue(md.contains("| `src/app.py` | 79.1 | HIGH | `Ann` |"));
        assertTrue(md.contains("| `src/util.py` | 9.8 | LOW | - |"));
        assertTrue(md.contains("Scored against `0123456"));
        assertFalse(md.contains(SHA));
        assertTrue(md.contains("HIGH at 65 and above"));
        assertFalse(md.contains("muted"));
    }

    @Test
    void limitedHistoryFilesGetANote() {
        String md = comment(review(List.of(
                file("a.py", 70.0, "HIGH", false, "Ann", false)), List.of(), List.of()));

        assertTrue(md.contains("| HIGH (limited history) |"));
    }

    @Test
    void mutedFilesAreNotInTheTableButAreCounted() {
        String md = comment(review(List.of(
                file("shown.py", 50.0, "MEDIUM", true, "Ann", false),
                file("hidden1.py", 90.0, "HIGH", true, "Bob", true),
                file("hidden2.py", 90.0, "HIGH", true, "Bob", true)), List.of(), List.of()));

        assertTrue(md.contains("shown.py"));
        assertFalse(md.contains("hidden"));
        assertTrue(md.contains("2 muted files not shown"));
    }

    @Test
    void partnersAndReviewersAreListedWhenPresent() {
        String md = comment(review(List.of(file("a.py", 90.0, "HIGH", true, "Ann", false)),
                List.of("b.py", "c.py"), List.of("Bob", "Cy")));

        assertTrue(md.contains("**Missing co-change partners**"));
        assertTrue(md.contains("- `b.py`\n- `c.py`"));
        assertTrue(md.contains("**Suggested reviewers** (top owner of each HIGH file): `Bob`, `Cy`"));
    }

    @Test
    void emptySectionsAreOmittedAndAnEmptyReviewSaysSo() {
        String md = comment(review(List.of(), List.of(), List.of()));

        assertTrue(md.contains("No scored source files in this pull request."));
        assertFalse(md.contains("| file |"));
        assertFalse(md.contains("Missing co-change"));
        assertFalse(md.contains("Suggested reviewers"));
    }

    @Test
    void namesAndPathsCannotMentionAnyoneOrBreakTheTable() {
        String md = comment(review(List.of(
                file("odd|path`.py", 90.0, "HIGH", true, "@octocat\nteam", false)), List.of(), List.of("@octocat")));

        assertTrue(md.contains("`odd\\|path'.py`"));
        assertTrue(md.contains("`@octocat team`"));
        assertTrue(md.contains(": `@octocat`"));
        assertFalse(md.contains(" @octocat"));
        assertEquals(1, md.lines().filter(l -> l.startsWith("| `odd")).count());
    }

    @Test
    void longTablesAreCappedAndTheCommentStaysUnderTheLimit() {
        List<PullRequestReview.FileReview> files = new ArrayList<>();
        for (int i = 0; i < 400; i++) {
            files.add(file("dir/" + "x".repeat(300) + i + ".py", 50.0, "MEDIUM", true, "Ann", false));
        }
        String md = comment(review(files, List.of(), List.of()));

        assertTrue(md.contains("...and 300 more files not shown."));
        assertTrue(md.length() <= ReviewMarkdown.MAX_COMMENT_CHARS + 50);
    }

    @Test
    void checkIsRedOnlyForReliableHighFiles() {
        PullRequestReview red = review(List.of(file("a.py", 90.0, "HIGH", true, "Ann", false)), List.of(), List.of());
        PullRequestReview mutedHigh = review(List.of(file("a.py", 90.0, "HIGH", true, "Ann", true)), List.of(), List.of());
        PullRequestReview limited = review(List.of(file("a.py", 90.0, "HIGH", false, "Ann", false)), List.of(), List.of());
        PullRequestReview medium = review(List.of(file("a.py", 60.0, "MEDIUM", true, "Ann", false)), List.of(), List.of());

        assertEquals("failure", ReviewMarkdown.checkConclusion(red));
        assertEquals("success", ReviewMarkdown.checkConclusion(mutedHigh));
        assertEquals("success", ReviewMarkdown.checkConclusion(limited));
        assertEquals("success", ReviewMarkdown.checkConclusion(medium));
        assertEquals("success", ReviewMarkdown.checkConclusion(review(List.of(), List.of(), List.of())));
    }

    @Test
    void checkTextNamesTheFilesTheNoteTheThresholdAndTheMutedCount() {
        PullRequestReview r = review(List.of(
                file("a.py", 90.0, "HIGH", true, "Ann", false),
                file("b.py", 80.0, "HIGH", false, "Ann", false),
                file("c.py", 80.0, "HIGH", true, "Ann", true)), List.of(), List.of());

        String summary = ReviewMarkdown.checkSummary(r);
        assertEquals("1 HIGH-risk file", ReviewMarkdown.checkTitle(r));
        assertTrue(summary.contains("- `a.py` (90.0)"));
        assertFalse(summary.contains("b.py"));
        assertTrue(summary.contains("1 HIGH file has limited history and does not count."));
        assertTrue(summary.contains("HIGH at 65 and above"));
        assertTrue(summary.contains("1 muted files not shown"));
        assertEquals("RepoInsight risk check", ReviewMarkdown.CHECK_NAME);
    }
}
