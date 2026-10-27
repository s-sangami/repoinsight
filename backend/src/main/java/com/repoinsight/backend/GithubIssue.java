package com.repoinsight.backend;

import java.time.Instant;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

@JsonIgnoreProperties(ignoreUnknown = true)
public record GithubIssue(
        long number,
        String title,
        String state,
        @JsonProperty("created_at") Instant createdAt,
        @JsonProperty("closed_at") Instant closedAt,
        List<Label> labels,
        @JsonProperty("pull_request") Object pullRequest
) {
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Label(String name) {}
}