package com.repoinsight.backend;

/** No language model could answer. The message is safe to show callers; provider text is only logged. */
public class LlmUnavailableException extends RuntimeException {

    private final Long retryAfterSeconds;

    public LlmUnavailableException(String message, Long retryAfterSeconds) {
        super(message);
        this.retryAfterSeconds = retryAfterSeconds;
    }

    /** Seconds the provider asked us to wait, or null when it gave none. */
    public Long retryAfterSeconds() { return retryAfterSeconds; }
}
