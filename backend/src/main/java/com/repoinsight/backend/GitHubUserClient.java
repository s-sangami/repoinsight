package com.repoinsight.backend;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/** Calls GitHub as the signed-in user, once, at the sign-in callback. The token is never logged or kept. */
@Service
public class GitHubUserClient {

    /** What the user may do on the repo; {@code read} is true for admins too. */
    public record RepoAccess(boolean read, boolean admin) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record Permissions(boolean admin, boolean maintain, boolean push, boolean triage, boolean pull) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record Repo(Permissions permissions) {}

    private final RestClient client;

    @Autowired
    public GitHubUserClient() {
        this(RestClient.builder());
    }

    GitHubUserClient(RestClient.Builder builder) {
        this.client = builder
                .baseUrl("https://api.github.com")
                .defaultHeader("Accept", "application/vnd.github+json")
                .defaultHeader("X-GitHub-Api-Version", "2022-11-28")
                .defaultHeader("User-Agent", "RepoInsight")
                .build();
    }

    /** {@code GET /repos/{owner}/{repo}} with the user's token, reduced to the permissions. */
    public RepoAccess repoAccess(String userToken, RepoUrl repo) {
        Repo body;
        try {
            body = client.get()
                    .uri("/repos/{o}/{r}", repo.owner(), repo.name())
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + userToken)
                    .retrieve()
                    .body(Repo.class);
        } catch (RestClientResponseException e) {
            throw mapFailure(e);
        } catch (RestClientException e) {
            throw new AnalysisException(ErrorCode.INTERNAL_ERROR, "Could not reach the GitHub API.");
        }
        Permissions p = body == null ? null : body.permissions();
        if (p == null) {
            return new RepoAccess(false, false);
        }
        return new RepoAccess(p.admin() || p.maintain() || p.push() || p.triage() || p.pull(), p.admin());
    }

    private static RuntimeException mapFailure(RestClientResponseException e) {
        int status = e.getStatusCode().value();
        HttpHeaders headers = e.getResponseHeaders();
        if (GitHubRateLimits.isRateLimited(status, headers)) {
            return new GitHubRateLimitException(GitHubRateLimits.retryAfterSeconds(headers));
        }
        return switch (status) {
            case 401 -> new AnalysisException(ErrorCode.UNAUTHORIZED, "GitHub sign-in failed.");
            case 403 -> new AnalysisException(ErrorCode.FORBIDDEN, "You do not have access to this repository.");
            case 404 -> new AnalysisException(ErrorCode.REPO_NOT_FOUND, "Repository not found or not accessible.");
            default -> new AnalysisException(ErrorCode.INTERNAL_ERROR, "GitHub API error: HTTP " + status + ".");
        };
    }

    @Override
    public String toString() {
        return "GitHubUserClient[redacted]";
    }
}
