package com.repoinsight.backend;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * The GitHub calls the pull request review makes as the App: list a PR's files, find, create and
 * update its comment, create a check run. Each call uses the installation token from
 * {@link GitHubAppAuth}; a 401 drops that token and retries once with a fresh one. Tokens are never
 * logged or put in an error message.
 */
@Service
public class GitHubInstallationClient {

    static final int PAGE_SIZE = 100;
    static final int MAX_FILE_PAGES = 30;    // GitHub lists at most 3000 files of a PR
    static final int MAX_COMMENT_PAGES = 10;

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record PrFile(String filename, String status, @JsonProperty("previous_filename") String previousFilename) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record CommentUser(String type) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record IssueComment(long id, String body, CommentUser user) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record CompareResult(String status) {}

    private final GitHubAppAuth auth;
    private final RestClient client;

    @Autowired
    public GitHubInstallationClient(GitHubAppAuth auth) {
        this(auth, RestClient.builder());
    }

    // TODO: replace this duplicated RestClient setup with a shared GitHub client bean (see GitHubAppAuth).
    GitHubInstallationClient(GitHubAppAuth auth, RestClient.Builder builder) {
        this.auth = auth;
        this.client = builder
                .baseUrl("https://api.github.com")
                .defaultHeader("Accept", "application/vnd.github+json")
                .defaultHeader("X-GitHub-Api-Version", "2022-11-28")
                .defaultHeader("User-Agent", "RepoInsight")
                .build();
    }

    /** Every file of the pull request, in GitHub's order. */
    public List<PrFile> pullRequestFiles(long installationId, RepoUrl repo, long number) {
        List<PrFile> all = new ArrayList<>();
        for (int page = 1; page <= MAX_FILE_PAGES; page++) {
            int p = page;
            PrFile[] batch = call(installationId, token -> client.get()
                    .uri("/repos/{o}/{r}/pulls/{n}/files?per_page={s}&page={p}",
                            repo.owner(), repo.name(), number, PAGE_SIZE, p)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                    .retrieve().body(PrFile[].class));
            if (batch == null || batch.length == 0) {
                break;
            }
            all.addAll(List.of(batch));
            if (batch.length < PAGE_SIZE) {
                break;
            }
        }
        return all;
    }

    /** The App's own comment on the PR: the first bot comment whose body contains the marker. */
    public Optional<IssueComment> findComment(long installationId, RepoUrl repo, long number, String marker) {
        for (int page = 1; page <= MAX_COMMENT_PAGES; page++) {
            int p = page;
            IssueComment[] batch = call(installationId, token -> client.get()
                    .uri("/repos/{o}/{r}/issues/{n}/comments?per_page={s}&page={p}",
                            repo.owner(), repo.name(), number, PAGE_SIZE, p)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                    .retrieve().body(IssueComment[].class));
            if (batch == null || batch.length == 0) {
                break;
            }
            for (IssueComment c : batch) {
                if (c.body() != null && c.body().contains(marker)
                        && c.user() != null && "Bot".equals(c.user().type())) {
                    return Optional.of(c);
                }
            }
            if (batch.length < PAGE_SIZE) {
                break;
            }
        }
        return Optional.empty();
    }

    /**
     * How {@code head} relates to {@code base}: GitHub's compare status ("ahead", "behind",
     * "identical" or "diverged"). "behind" means {@code head} is older than {@code base}.
     */
    public String compareStatus(long installationId, RepoUrl repo, String base, String head) {
        CompareResult result = call(installationId, token -> client.get()
                .uri("/repos/{o}/{r}/compare/{b}...{h}?per_page=1", repo.owner(), repo.name(), base, head)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .retrieve().body(CompareResult.class));
        return result == null || result.status() == null ? "" : result.status();
    }

    public void createComment(long installationId, RepoUrl repo, long number, String body) {
        call(installationId, token -> client.post()
                .uri("/repos/{o}/{r}/issues/{n}/comments", repo.owner(), repo.name(), number)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .body(Map.of("body", body))
                .retrieve().toBodilessEntity());
    }

    public void updateComment(long installationId, RepoUrl repo, long commentId, String body) {
        call(installationId, token -> client.patch()
                .uri("/repos/{o}/{r}/issues/comments/{id}", repo.owner(), repo.name(), commentId)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .body(Map.of("body", body))
                .retrieve().toBodilessEntity());
    }

    /** Creates a completed check run on {@code headSha}; {@code conclusion} is e.g. success or failure. */
    public void createCheckRun(long installationId, RepoUrl repo, String headSha, String name,
                               String conclusion, String title, String summary) {
        Map<String, Object> body = Map.of(
                "name", name,
                "head_sha", headSha,
                "status", "completed",
                "conclusion", conclusion,
                "output", Map.of("title", title, "summary", summary));
        call(installationId, token -> client.post()
                .uri("/repos/{o}/{r}/check-runs", repo.owner(), repo.name())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .body(body)
                .retrieve().toBodilessEntity());
    }

    private <T> T call(long installationId, Function<String, T> request) {
        try {
            try {
                return request.apply(auth.installationToken(installationId));
            } catch (RestClientResponseException e) {
                if (e.getStatusCode().value() != 401) {
                    throw e;
                }
                auth.invalidate(installationId); // GitHub rejected the token early; try once with a new one
            }
            return request.apply(auth.installationToken(installationId));
        } catch (RestClientResponseException e) {
            throw mapFailure(e);
        } catch (RestClientException e) {
            throw new AnalysisException(ErrorCode.INTERNAL_ERROR, "Could not reach the GitHub API.");
        }
    }

    private static RuntimeException mapFailure(RestClientResponseException e) {
        int status = e.getStatusCode().value();
        HttpHeaders headers = e.getResponseHeaders();
        if (GitHubRateLimits.isRateLimited(status, headers)) {
            return new GitHubRateLimitException(GitHubRateLimits.retryAfterSeconds(headers));
        }
        return switch (status) {
            case 401 -> new AnalysisException(ErrorCode.INTERNAL_ERROR, "GitHub App authentication failed.");
            case 403 -> new AnalysisException(ErrorCode.INTERNAL_ERROR,
                    "GitHub App is not permitted to do this on the repository.");
            case 404 -> new AnalysisException(ErrorCode.REPO_NOT_FOUND,
                    "The pull request or repository was not found.");
            default -> new AnalysisException(ErrorCode.INTERNAL_ERROR, "GitHub API error: HTTP " + status + ".");
        };
    }
}
