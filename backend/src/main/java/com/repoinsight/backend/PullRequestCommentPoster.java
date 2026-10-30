package com.repoinsight.backend;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;

import org.springframework.stereotype.Service;

/**
 * Keeps one RepoInsight comment per pull request: found by its hidden marker and edited in place,
 * posted only when there is none. Updates to the same PR are serialised so two quick pushes cannot
 * each create a comment.
 */
@Service
public class PullRequestCommentPoster implements ReviewCommentPoster {

    private final GitHubInstallationClient github;
    private final Map<String, ReentrantLock> locks = new ConcurrentHashMap<>();

    public PullRequestCommentPoster(GitHubInstallationClient github) {
        this.github = github;
    }

    @Override
    public void postComments(WebhookEvents.PullRequestEvent event, PullRequestReview review) {
        RepoUrl repo = RepoUrl.parse("https://github.com/" + event.repoFullName());
        String body = ReviewMarkdown.comment(review);
        ReentrantLock lock = locks.computeIfAbsent(repo.lockKey() + "#" + event.number(), k -> new ReentrantLock());
        lock.lock();
        try {
            Optional<GitHubInstallationClient.IssueComment> existing =
                    github.findComment(event.installationId(), repo, event.number(), ReviewMarkdown.MARKER);
            if (existing.isPresent()) {
                github.updateComment(event.installationId(), repo, existing.get().id(), body);
            } else {
                github.createComment(event.installationId(), repo, event.number(), body);
            }
        } finally {
            lock.unlock();
        }
    }
}
