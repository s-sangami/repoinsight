package com.repoinsight.backend;

import java.time.Instant;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

@JsonIgnoreProperties(ignoreUnknown = true)
public record GithubPullRequest(
        long number,
        String title,
        String state,
        User user,
        @JsonProperty("created_at") Instant createdAt,
        @JsonProperty("merged_at") Instant mergedAt,
        @JsonProperty("closed_at") Instant closedAt
) {
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record User(String login) {}
}
