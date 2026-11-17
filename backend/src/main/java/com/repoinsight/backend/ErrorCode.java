package com.repoinsight.backend;

/** Error codes from docs/api-contract.md section 5, plus RATE_LIMITED (not yet in the contract). */
public enum ErrorCode {
    BAD_PARAMETER(400),
    REPO_NOT_FOUND(404),
    FILE_NOT_FOUND(404),
    JOB_NOT_FOUND(404),
    REPO_TOO_LARGE(413),
    ANALYSIS_TIMEOUT(504),
    INTERNAL_ERROR(500),
    /** NOT IN THE CONTRACT YET: GitHub rate limit, 429 with retryAfterSeconds. Announce before merging. */
    RATE_LIMITED(429),
    /** NOT IN THE CONTRACT YET: bad or missing GitHub webhook signature, 401. Announce before merging. */
    UNAUTHORIZED(401),
    /** In the contract (section 5): signed in but not allowed, e.g. not a repo admin. */
    FORBIDDEN(403),
    /** NOT IN THE CONTRACT YET: the settings could not be saved, 500. Announce before merging. */
    SETTINGS_SAVE_FAILED(500),
    /** NOT IN api-contract.md YET (docs/chat-api.md section 5): the repo is analysed but has no ready chunk index. */
    REPO_NOT_INDEXED(404),
    /** NOT IN api-contract.md YET (docs/chat-api.md section 5): no language model could answer; 503 with retryAfterSeconds. */
    LLM_UNAVAILABLE(503);

    private final int httpStatus;

    ErrorCode(int httpStatus) {
        this.httpStatus = httpStatus;
    }

    public int httpStatus() { return httpStatus; }
}
