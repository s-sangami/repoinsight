package com.repoinsight.backend;

/** Reviews a pull request. Runs on the job executor. */
public interface PullRequestReviewer {

    PullRequestReview review(WebhookEvents.PullRequestEvent event);
}
