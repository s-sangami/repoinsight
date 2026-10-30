package com.repoinsight.backend;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Keeps one RepoInsight comment per pull request: found by its hidden marker and edited in place,
 * posted only when there is none. The marker carries the head SHA the comment was built for, and an
 * update is skipped when the existing comment is for a newer commit (a later push finished first).
 * Updates to the same PR are serialised so two quick pushes cannot each create a comment.
 */
@Service
public class PullRequestCommentPoster implements ReviewCommentPoster {

    private static final Logger log = LoggerFactory.getLogger(PullRequestCommentPoster.class);

    private final GitHubInstallationClient github;
    private final Map<String, ReentrantLock> locks = new ConcurrentHashMap<>();

    public PullRequestCommentPoster(GitHubInstallationClient github) {
        this.github = github;
    }

    @Override
    public void postComments(WebhookEvents.PullRequestEvent event, PullRequestReview review) {
        RepoUrl repo = RepoUrl.parse("https://github.com/" + event.repoFullName());
        String body = ReviewMarkdown.comment(review, event.headSha());
        ReentrantLock lock = locks.computeIfAbsent(repo.lockKey() + "#" + event.number(), k -> new ReentrantLock());
        lock.lock();
        try {
            Optional<GitHubInstallationClient.IssueComment> existing =
                    github.findComment(event.installationId(), repo, event.number(), ReviewMarkdown.MARKER);
            if (existing.isPresent()) {
                if (existingIsNewer(event, repo, existing.get())) {
                    log.info("Comment on {}#{} is for a newer commit than {}; not updated",
                            event.repoFullName(), event.number(), event.headSha());
                    return;
                }
                github.updateComment(event.installationId(), repo, existing.get().id(), body);
            } else {
                github.createComment(event.installationId(), repo, event.number(), body);
            }
        } finally {
            lock.unlock();
        }
    }

    /**
     * True when the comment was built for a commit that is ahead of this event's head. A comment
     * without a SHA, a force-pushed-away SHA or a failed lookup counts as not newer: updating is the
     * safe default.
     */
    private boolean existingIsNewer(WebhookEvents.PullRequestEvent event, RepoUrl repo,
                                    GitHubInstallationClient.IssueComment comment) {
        String existingSha = ReviewMarkdown.markerSha(comment.body());
        if (existingSha == null || event.headSha() == null || event.headSha().isBlank()
                || event.headSha().equalsIgnoreCase(existingSha)) {
            return false;
        }
        try {
            return "behind".equals(github.compareStatus(event.installationId(), repo, existingSha, event.headSha()));
        } catch (RuntimeException e) {
            log.warn("Could not compare commits of {}#{}: {}", event.repoFullName(), event.number(),
                    e.getClass().getSimpleName());
            return false;
        }
    }
}
