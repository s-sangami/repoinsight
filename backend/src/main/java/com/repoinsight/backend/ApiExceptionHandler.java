package com.repoinsight.backend;

import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * Contract errors ({"code","message"}, docs/api-contract.md section 5) for our own
 * exception types, wherever they are thrown. Generic and Spring MVC errors are handled in
 * {@link AnalyzeApiExceptionHandler}, which only covers the /api controllers, so the older
 * endpoints keep their current error bodies.
 */
@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
public class ApiExceptionHandler {

    @ExceptionHandler(AnalysisException.class)
    public ResponseEntity<Map<String, Object>> analysis(AnalysisException e) {
        return error(e.code(), e.getMessage(), null);
    }

    @ExceptionHandler(RepoNotFoundException.class)
    public ResponseEntity<Map<String, Object>> repoNotFound(RepoNotFoundException e) {
        return error(ErrorCode.REPO_NOT_FOUND, e.getMessage(), null);
    }

    /** RATE_LIMITED and retryAfterSeconds are NOT in the contract yet. */
    @ExceptionHandler(GitHubRateLimitException.class)
    public ResponseEntity<Map<String, Object>> rateLimited(GitHubRateLimitException e) {
        ResponseEntity<Map<String, Object>> response = error(ErrorCode.RATE_LIMITED,
                "GitHub rate limit reached. Try again later.", e.getRetryAfterSeconds());
        return ResponseEntity.status(response.getStatusCode())
                .header("Retry-After", String.valueOf(e.getRetryAfterSeconds()))
                .body(response.getBody());
    }

    /** Our own request limits (settings reads and writes). Same body as the GitHub limit, different message. */
    @ExceptionHandler(RequestRateLimitedException.class)
    public ResponseEntity<Map<String, Object>> tooManyRequests(RequestRateLimitedException e) {
        ResponseEntity<Map<String, Object>> response = error(ErrorCode.RATE_LIMITED,
                "Too many requests. Try again later.", e.retryAfterSeconds());
        return ResponseEntity.status(response.getStatusCode())
                .header("Retry-After", String.valueOf(e.retryAfterSeconds()))
                .body(response.getBody());
    }

    /** The language model could not answer (docs/chat-api.md section 5). The message never carries provider text. */
    @ExceptionHandler(LlmUnavailableException.class)
    public ResponseEntity<Map<String, Object>> llmUnavailable(LlmUnavailableException e) {
        ResponseEntity<Map<String, Object>> response = error(ErrorCode.LLM_UNAVAILABLE, e.getMessage(),
                e.retryAfterSeconds());
        if (e.retryAfterSeconds() == null) {
            return response;
        }
        return ResponseEntity.status(response.getStatusCode())
                .header("Retry-After", String.valueOf(e.retryAfterSeconds()))
                .body(response.getBody());
    }

    static ResponseEntity<Map<String, Object>> error(ErrorCode code, String message, Long retryAfterSeconds) {
        return ResponseEntity.status(code.httpStatus()).body(body(code, message, retryAfterSeconds));
    }

    /** The flat error shape {"code","message"}; retryAfterSeconds is added for RATE_LIMITED only. */
    static Map<String, Object> body(ErrorCode code, String message, Long retryAfterSeconds) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("code", code.name());
        body.put("message", message);
        if ((code == ErrorCode.RATE_LIMITED || code == ErrorCode.LLM_UNAVAILABLE) && retryAfterSeconds != null) {
            body.put("retryAfterSeconds", retryAfterSeconds);
        }
        return body;
    }
}
