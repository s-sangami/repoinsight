package com.repoinsight.backend;

/** Posts review comments on a pull request. To be implemented; runs on the job executor. */
public interface ReviewCommentPoster {

    void postComments(WebhookEvents.PullRequestEvent event);
}
