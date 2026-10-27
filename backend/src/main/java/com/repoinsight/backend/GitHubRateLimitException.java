package com.repoinsight.backend;

public class GitHubRateLimitException extends RuntimeException {

    private final long retryAfterSeconds;

    public GitHubRateLimitException(long retryAfterSeconds) {
        super("GitHub rate limit exceeded; retry after " + retryAfterSeconds + "s");
        this.retryAfterSeconds = retryAfterSeconds;
    }

    public long getRetryAfterSeconds() { return retryAfterSeconds; }
}
