package com.repoinsight.backend;

/** The backend's own request limit was hit (not GitHub's). */
public class RequestRateLimitedException extends RuntimeException {

    private final long retryAfterSeconds;

    public RequestRateLimitedException(long retryAfterSeconds) {
        super("Request limit reached; retry after " + retryAfterSeconds + "s");
        this.retryAfterSeconds = retryAfterSeconds;
    }

    public long retryAfterSeconds() { return retryAfterSeconds; }
}
