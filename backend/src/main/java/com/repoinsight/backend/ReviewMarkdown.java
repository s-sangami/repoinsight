package com.repoinsight.backend;

import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Renders a {@link PullRequestReview} as the PR comment and the check run text. Names and paths
 * come from git history, so they go inside code spans: that stops a name such as "@someone" from
 * notifying a real account, and a pipe or newline cannot break the table.
 */
final class ReviewMarkdown {

    /** Hidden marker the comment is found by, so one comment per PR is updated in place. */
    /** Start of the hidden marker; the comment is found by it, whatever SHA follows. */
    static final String MARKER = "<!-- repoinsight:risk-review";
    static final String UNAVAILABLE_TITLE = "Could not analyse this PR";
    static final String UNAVAILABLE_SUMMARY = "RepoInsight could not score this pull request. "
            + "This is not a risk finding. It will be tried again on the next push.";

    private static final Pattern MARKER_SHA = Pattern.compile("<!-- repoinsight:risk-review sha=([0-9a-f]{7,64}) -->");
    private static final Pattern HEX_SHA = Pattern.compile("[0-9a-f]{7,64}");
    static final String CHECK_NAME = "RepoInsight risk check";

    static final int MAX_TABLE_ROWS = 100;
    static final int MAX_COMMENT_CHARS = 60_000; // GitHub's limit is 65,536
    private static final int MAX_CHECK_FILES = 20;

    private ReviewMarkdown() {
    }

    /** The hidden marker, carrying the PR head SHA the comment was built for (left out if it is not hex). */
    static String marker(String headSha) {
        String sha = headSha == null ? "" : headSha.toLowerCase(Locale.ROOT);
        return HEX_SHA.matcher(sha).matches() ? MARKER + " sha=" + sha + " -->" : MARKER + " -->";
    }

    /** The head SHA recorded in a comment's marker, or null for a comment without one. */
    static String markerSha(String commentBody) {
        if (commentBody == null) {
            return null;
        }
        Matcher m = MARKER_SHA.matcher(commentBody);
        return m.find() ? m.group(1) : null;
    }

    static String comment(PullRequestReview review, String headSha) {
        StringBuilder sb = new StringBuilder(marker(headSha)).append("\n### RepoInsight risk review\n\n");
        List<PullRequestReview.FileReview> shown = review.shownFiles();
        if (shown.isEmpty()) {
            sb.append("No scored source files in this pull request.\n");
        } else {
            sb.append("| file | score | level | top owner |\n|---|---|---|---|\n");
            for (PullRequestReview.FileReview f : shown.subList(0, Math.min(shown.size(), MAX_TABLE_ROWS))) {
                sb.append("| ").append(code(f.path()))
                        .append(" | ").append(String.format(Locale.ROOT, "%.1f", f.riskScore()))
                        .append(" | ").append(f.level()).append(f.reliable() ? "" : " (limited history)")
                        .append(" | ").append(f.topOwner() == null ? "-" : code(f.topOwner()))
                        .append(" |\n");
            }
            if (shown.size() > MAX_TABLE_ROWS) {
                sb.append("\n...and ").append(shown.size() - MAX_TABLE_ROWS).append(" more files not shown.\n");
            }
        }

        if (!review.missingPartners().isEmpty()) {
            sb.append("\n**Missing co-change partners** (usually change with a file in this PR):\n\n");
            review.missingPartners().forEach(p -> sb.append("- ").append(code(p)).append('\n'));
        }
        if (!review.reviewers().isEmpty()) {
            sb.append("\n**Suggested reviewers** (top owner of each HIGH file): ");
            sb.append(String.join(", ", review.reviewers().stream().map(ReviewMarkdown::code).toList()));
            sb.append('\n');
        }

        sb.append("\n---\n\nScored against `").append(shortSha(review.baseSha()))
                .append("` (default branch) · HIGH at ").append(review.highThreshold()).append(" and above\n");
        if (review.mutedCount() > 0) {
            sb.append("\n").append(review.mutedCount()).append(" muted files not shown\n");
        }
        return truncate(sb.toString());
    }

    static String checkConclusion(PullRequestReview review) {
        return review.blockingFiles().isEmpty() ? "success" : "failure";
    }

    static String checkSummary(PullRequestReview review) {
        List<PullRequestReview.FileReview> blocking = review.blockingFiles();
        StringBuilder sb = new StringBuilder();
        if (blocking.isEmpty()) {
            sb.append("No HIGH-risk file in this pull request.\n");
        } else {
            sb.append(blocking.size()).append(blocking.size() == 1 ? " HIGH-risk file" : " HIGH-risk files")
                    .append(" in this pull request:\n\n");
            blocking.stream().limit(MAX_CHECK_FILES).forEach(f -> sb.append("- ").append(code(f.path()))
                    .append(" (").append(String.format(Locale.ROOT, "%.1f", f.riskScore())).append(")\n"));
            if (blocking.size() > MAX_CHECK_FILES) {
                sb.append("- ...and ").append(blocking.size() - MAX_CHECK_FILES).append(" more\n");
            }
        }
        int limited = review.limitedHistoryHighFiles().size();
        if (limited > 0) {
            sb.append("\n").append(limited).append(limited == 1 ? " HIGH file has" : " HIGH files have")
                    .append(" limited history and does not count.\n");
        }
        sb.append("\nScored against `").append(shortSha(review.baseSha())).append("` (default branch) · HIGH at ")
                .append(review.highThreshold()).append(" and above");
        if (review.mutedCount() > 0) {
            sb.append("\n\n").append(review.mutedCount()).append(" muted files not shown");
        }
        return sb.toString();
    }

    static String checkTitle(PullRequestReview review) {
        int n = review.blockingFiles().size();
        return n == 0 ? "No HIGH-risk files" : n + (n == 1 ? " HIGH-risk file" : " HIGH-risk files");
    }

    /** A code span that survives backticks, pipes and line breaks in the text. */
    static String code(String text) {
        String clean = text.replace("`", "'").replace("|", "\\|").replaceAll("[\\r\\n]+", " ");
        return "`" + clean + "`";
    }

    private static String shortSha(String sha) {
        return sha.length() > 7 ? sha.substring(0, 7) : sha;
    }

    private static String truncate(String text) {
        return text.length() <= MAX_COMMENT_CHARS ? text : text.substring(0, MAX_COMMENT_CHARS) + "\n\n...(truncated)\n";
    }
}
