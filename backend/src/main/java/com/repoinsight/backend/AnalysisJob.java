package com.repoinsight.backend;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

import tools.jackson.databind.JsonNode;

public class AnalysisJob {

    public enum Status {
        QUEUED, RUNNING, DONE, FAILED;

        public String wire() { return name().toLowerCase(java.util.Locale.ROOT); }
    }

    private final String id;
    private final RepoUrl repo;
    private final Instant createdAt = Instant.now();

    private volatile Status status = Status.QUEUED;
    private volatile JsonNode result;
    private volatile ErrorCode errorCode;
    private volatile String errorMessage;
    private volatile Instant finishedAt;

    public AnalysisJob(String id, RepoUrl repo) {
        this.id = id;
        this.repo = repo;
    }

    public String id() { return id; }
    public RepoUrl repo() { return repo; }
    public Instant createdAt() { return createdAt; }
    public Status status() { return status; }
    public Instant finishedAt() { return finishedAt; }

    public void markRunning() { status = Status.RUNNING; }

    public void markDone(JsonNode result) {
        this.result = result;
        this.finishedAt = Instant.now();
        this.status = Status.DONE;
    }

    public void markFailed(ErrorCode code, String message) {
        this.errorCode = code;
        this.errorMessage = message;
        this.finishedAt = Instant.now();
        this.status = Status.FAILED;
    }

    /** The GET /api/analyze/{jobId} body (docs/api-contract.md section 4.1). */
    public Map<String, Object> toResponse() {
        Map<String, Object> body = new LinkedHashMap<>();
        Status current = status;
        body.put("status", current.wire());
        if (current == Status.DONE) {
            body.put("result", result);
        } else if (current == Status.FAILED) {
            Map<String, Object> error = new LinkedHashMap<>();
            error.put("code", errorCode.name());
            error.put("message", errorMessage);
            body.put("error", error);
        }
        return body;
    }
}
