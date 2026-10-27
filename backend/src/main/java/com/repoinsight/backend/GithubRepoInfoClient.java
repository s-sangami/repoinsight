package com.repoinsight.backend;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/** Reads repo metadata (currently just the size) before a clone is started. */
@Service
public class GithubRepoInfoClient {

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record GithubRepo(long size) {} // GitHub reports size in KB

    private final RestClient client;

    // TODO: replace this duplicated RestClient (same setup as IssueService and PrFetchService) with a shared GitHub client bean.
    public GithubRepoInfoClient(@Value("${github.token:}") String token) {
        RestClient.Builder builder = RestClient.builder()
                .baseUrl("https://api.github.com")
                .defaultHeader("Accept", "application/vnd.github+json")
                .defaultHeader("X-GitHub-Api-Version", "2022-11-28")
                .defaultHeader("User-Agent", "RepoInsight");
        if (token != null && !token.isBlank()) {
            builder.defaultHeader("Authorization", "Bearer " + token);
        }
        this.client = builder.build();
    }

    public long sizeKb(RepoUrl repo) {
        try {
            GithubRepo body = client.get()
                    .uri("/repos/{o}/{r}", repo.owner(), repo.name())
                    .retrieve()
                    .body(GithubRepo.class);
            return body == null ? 0 : body.size();
        } catch (HttpClientErrorException e) {
            int status = e.getStatusCode().value();
            HttpHeaders headers = e.getResponseHeaders();
            if ((status == 403 || status == 429) && headers != null
                    && "0".equals(headers.getFirst("X-RateLimit-Remaining"))) {
                throw new GitHubRateLimitException(retryAfterSeconds(headers));
            }
            if (status == 404) {
                throw new RepoNotFoundException(repo.fullName());
            }
            throw new AnalysisException(ErrorCode.INTERNAL_ERROR,
                    "GitHub API error: " + e.getStatusText());
        } catch (RestClientException e) {
            throw new AnalysisException(ErrorCode.INTERNAL_ERROR, "Could not reach the GitHub API.");
        }
    }

    private static long retryAfterSeconds(HttpHeaders headers) {
        String reset = headers.getFirst("X-RateLimit-Reset");
        if (reset != null) {
            try {
                return Math.max(0, Long.parseLong(reset.trim()) - System.currentTimeMillis() / 1000);
            } catch (NumberFormatException ignored) {
                // fall through to Retry-After
            }
        }
        String retryAfter = headers.getFirst("Retry-After");
        if (retryAfter != null) {
            try {
                return Math.max(0, Long.parseLong(retryAfter.trim()));
            } catch (NumberFormatException ignored) {
                // fall through
            }
        }
        return 0;
    }
}
