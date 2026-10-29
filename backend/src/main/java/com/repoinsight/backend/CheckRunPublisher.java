package com.repoinsight.backend;

/** Creates a check run for a pull request. To be implemented; runs on the job executor. */
public interface CheckRunPublisher {

    void createCheckRun(WebhookEvents.PullRequestEvent event);
}
