package com.repoinsight.backend;

import org.springframework.http.HttpHeaders;

/**
 * Reads GitHub's rate-limit signals from an error response. Covers the primary limit
 * (X-RateLimit-Remaining: 0) and the secondary limits, which arrive as a 403 or 429 with
 * Retry-After and a non-zero remaining count.
 */
final class GitHubRateLimits {

    private GitHubRateLimits() {
    }

    static boolean isRateLimited(int status, HttpHeaders headers) {
        if (status == 429) {
            return true;
        }
        if (status != 403 || headers == null) {
            return false;
        }
        return "0".equals(headers.getFirst("X-RateLimit-Remaining")) || headers.getFirst("Retry-After") != null;
    }

    /** Seconds to wait: Retry-After if sent, else until X-RateLimit-Reset, else 0. */
    static long retryAfterSeconds(HttpHeaders headers) {
        if (headers == null) {
            return 0;
        }
        Long retryAfter = number(headers.getFirst("Retry-After"));
        if (retryAfter != null) {
            return Math.max(0, retryAfter);
        }
        Long reset = number(headers.getFirst("X-RateLimit-Reset"));
        if (reset != null) {
            return Math.max(0, reset - System.currentTimeMillis() / 1000);
        }
        return 0;
    }

    private static Long number(String value) {
        if (value == null) {
            return null;
        }
        try {
            return Long.parseLong(value.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
