package com.repoinsight.backend;

/** Posts the review as the pull request's RepoInsight comment. Runs on the job executor. */
public interface ReviewCommentPoster {

    void postComments(WebhookEvents.PullRequestEvent event, PullRequestReview review);
}
