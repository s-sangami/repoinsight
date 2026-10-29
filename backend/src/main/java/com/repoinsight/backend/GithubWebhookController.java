package com.repoinsight.backend;

import java.io.IOException;
import java.util.Map;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import jakarta.servlet.http.HttpServletRequest;

@RestController
public class GithubWebhookController {

    private final WebhookSignatureVerifier verifier;
    private final GithubWebhookService webhooks;
    private final long maxBodyBytes;

    public GithubWebhookController(WebhookSignatureVerifier verifier, GithubWebhookService webhooks,
                                   @Value("${github.webhook.max-body-bytes:26214400}") long maxBodyBytes) {
        this.verifier = verifier;
        this.webhooks = webhooks;
        this.maxBodyBytes = maxBodyBytes;
    }

    /**
     * Order matters: size cap, signature, content type, headers, then routing, so nothing
     * about the payload or the event types is revealed to an unsigned caller.
     */
    @PostMapping("/api/github/webhook")
    public ResponseEntity<Map<String, Object>> webhook(HttpServletRequest request) throws IOException {
        if (request.getContentLengthLong() > maxBodyBytes) {
            return tooLarge();
        }
        byte[] body = request.getInputStream().readNBytes((int) Math.min(maxBodyBytes + 1, Integer.MAX_VALUE));
        if (body.length > maxBodyBytes) {
            return tooLarge();
        }

        if (!verifier.verify(body, request.getHeader("X-Hub-Signature-256"))) {
            throw new AnalysisException(ErrorCode.UNAUTHORIZED, "The webhook signature is missing or invalid.");
        }

        String contentType = request.getContentType();
        if (contentType == null || !MediaType.parseMediaType(contentType).isCompatibleWith(MediaType.APPLICATION_JSON)) {
            return ResponseEntity.status(HttpStatus.UNSUPPORTED_MEDIA_TYPE).body(
                    ApiExceptionHandler.body(ErrorCode.BAD_PARAMETER, "Webhook payloads must be application/json.", null));
        }

        String event = request.getHeader("X-GitHub-Event");
        String delivery = request.getHeader("X-GitHub-Delivery");
        if (event == null || event.isBlank() || delivery == null || delivery.isBlank()) {
            throw new AnalysisException(ErrorCode.BAD_PARAMETER,
                    "X-GitHub-Event and X-GitHub-Delivery headers are required.");
        }

        return switch (webhooks.handle(event, delivery, body)) {
            case ACCEPTED -> ResponseEntity.accepted().body(Map.of("status", "accepted"));
            case DUPLICATE -> ResponseEntity.ok(Map.of("status", "duplicate"));
            case IGNORED -> ResponseEntity.ok(Map.of("status", "ignored"));
            case BUSY -> ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(
                    ApiExceptionHandler.body(ErrorCode.INTERNAL_ERROR, "Too many tasks are queued. Try again later.", null));
        };
    }

    private static ResponseEntity<Map<String, Object>> tooLarge() {
        return ResponseEntity.status(HttpStatus.CONTENT_TOO_LARGE).body(
                ApiExceptionHandler.body(ErrorCode.BAD_PARAMETER, "The webhook payload is too large.", null));
    }
}
