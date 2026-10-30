package com.repoinsight.backend;

import org.springframework.stereotype.Service;

/**
 * Publishes the "RepoInsight risk check" on the PR's head commit. Red only when a non-muted HIGH
 * file with a reliable score changed; files with limited history are noted but never fail it.
 */
@Service
public class RiskCheckRunPublisher implements CheckRunPublisher {

    private final GitHubInstallationClient github;

    public RiskCheckRunPublisher(GitHubInstallationClient github) {
        this.github = github;
    }

    @Override
    public void createUnavailableCheckRun(WebhookEvents.PullRequestEvent event) {
        RepoUrl repo = RepoUrl.parse("https://github.com/" + event.repoFullName());
        github.createCheckRun(event.installationId(), repo, event.headSha(), ReviewMarkdown.CHECK_NAME,
                "neutral", ReviewMarkdown.UNAVAILABLE_TITLE, ReviewMarkdown.UNAVAILABLE_SUMMARY);
    }

    @Override
    public void createCheckRun(WebhookEvents.PullRequestEvent event, PullRequestReview review) {
        RepoUrl repo = RepoUrl.parse("https://github.com/" + event.repoFullName());
        github.createCheckRun(event.installationId(), repo, event.headSha(), ReviewMarkdown.CHECK_NAME,
                ReviewMarkdown.checkConclusion(review), ReviewMarkdown.checkTitle(review),
                ReviewMarkdown.checkSummary(review));
    }
}
