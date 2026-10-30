package com.repoinsight.backend;

import java.util.List;

/**
 * What the review of one pull request found: the scored files it touches, the SHA they were scored
 * at and the threshold the levels were judged by. Muted files stay in {@code files} with
 * {@code isMuted = true}; the comment leaves them out and the check ignores them.
 */
public record PullRequestReview(String repo, long number, String baseSha, int highThreshold,
                                List<FileReview> files, List<String> missingPartners, List<String> reviewers) {

    /** {@code level} is HIGH, MEDIUM or LOW, judged by the threshold above. */
    public record FileReview(String path, double riskScore, String level, boolean reliable, String topOwner,
                             List<String> coChanged, boolean isMuted) {}

    public List<FileReview> shownFiles() {
        return files.stream().filter(f -> !f.isMuted()).toList();
    }

    public int mutedCount() {
        return (int) files.stream().filter(FileReview::isMuted).count();
    }

    /** Non-muted HIGH files with a reliable score: the ones that turn the check red. */
    public List<FileReview> blockingFiles() {
        return shownFiles().stream().filter(f -> "HIGH".equals(f.level()) && f.reliable()).toList();
    }

    /** Non-muted HIGH files that do not count because their history is too short. */
    public List<FileReview> limitedHistoryHighFiles() {
        return shownFiles().stream().filter(f -> "HIGH".equals(f.level()) && !f.reliable()).toList();
    }
}
