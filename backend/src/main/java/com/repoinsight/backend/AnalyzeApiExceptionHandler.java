package com.repoinsight.backend;

import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.TypeMismatchException;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * Bad-request and catch-all errors, limited to the /api controllers so the issue, commit,
 * file and PR endpoints keep their current error bodies.
 */
@RestControllerAdvice(assignableTypes = {AnalyzeController.class, OnboardingController.class, GithubWebhookController.class,
        SettingsController.class, OAuthController.class})
@Order(Ordered.LOWEST_PRECEDENCE)
public class AnalyzeApiExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(AnalyzeApiExceptionHandler.class);

    @ExceptionHandler({HttpMessageNotReadableException.class, TypeMismatchException.class})
    public ResponseEntity<Map<String, Object>> badRequest(Exception e) {
        return ApiExceptionHandler.error(ErrorCode.BAD_PARAMETER, "The request is invalid.", null);
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Map<String, Object>> unexpected(Exception e) {
        if (e instanceof ErrorResponse er && er.getStatusCode().is4xxClientError()) {
            // e.g. a missing query parameter or an unsupported content type
            return ResponseEntity.status(er.getStatusCode()).body(
                    ApiExceptionHandler.body(ErrorCode.BAD_PARAMETER, "The request is invalid.", null));
        }
        if (isClientAbort(e)) {
            log.debug("Client closed the connection", e);
            return ApiExceptionHandler.error(ErrorCode.INTERNAL_ERROR, "Something went wrong.", null);
        }
        log.error("Unhandled error in the /api controllers", e);
        return ApiExceptionHandler.error(ErrorCode.INTERNAL_ERROR, "Something went wrong.", null);
    }

    private static boolean isClientAbort(Throwable t) {
        for (Throwable c = t; c != null; c = c.getCause()) {
            String name = c.getClass().getName();
            if (name.endsWith("ClientAbortException") || name.endsWith("AsyncRequestNotUsableException")) {
                return true;
            }
        }
        return false;
    }
}
