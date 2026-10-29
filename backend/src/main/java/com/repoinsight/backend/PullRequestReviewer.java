package com.repoinsight.backend;

/** Reviews a pull request. To be implemented; runs on the job executor. */
public interface PullRequestReviewer {

    void review(WebhookEvents.PullRequestEvent event);
}
