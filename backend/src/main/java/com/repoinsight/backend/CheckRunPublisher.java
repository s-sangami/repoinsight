package com.repoinsight.backend;

/** Creates the "RepoInsight risk check" check run for a pull request. Runs on the job executor. */
public interface CheckRunPublisher {

    void createCheckRun(WebhookEvents.PullRequestEvent event, PullRequestReview review);
}
