package com.repoinsight.backend;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;

/**
 * Talks to GitHub only; deliberately NOT transactional so no DB transaction
 * is held open while waiting on the network.
 */
@Service
public class PrFetchService {

    private static final int PER_PAGE = 100;

    public record FetchResult(List<PullRequestEntity> prs,
                              List<PrFileEntity> files,
                              boolean maxPrsReached) {}

    private final RestClient client;

    // TODO: replace this duplicated RestClient (same setup as IssueService) with a shared GitHub client bean.
    public PrFetchService(@Value("${github.token:}") String token) {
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

    public FetchResult fetch(String owner, String name, String repoKey, int maxPrs) {
        List<PullRequestEntity> prs = new ArrayList<>();
        Set<Long> seen = new HashSet<>();
        boolean maxPrsReached = false;

        pages:
        for (int page = 1; ; page++) {
            final int p = page;
            GithubPullRequest[] batch = call(owner + "/" + name, () -> client.get()
                    .uri("/repos/{o}/{r}/pulls?state=all&sort=created&direction=desc&per_page={pp}&page={p}",
                            owner, name, PER_PAGE, p)
                    .retrieve()
                    .body(GithubPullRequest[].class));
            if (batch == null || batch.length == 0) break;

            for (GithubPullRequest g : batch) {
                // A PR opened mid-sync shifts later pages, so the same PR can appear twice;
                // storing it twice would break the (repo, pr_number) unique constraint.
                if (!seen.add(g.number())) continue;
                if (prs.size() >= maxPrs) {
                    maxPrsReached = true; // there is at least one more PR we are not taking
                    break pages;
                }
                PullRequestEntity e = new PullRequestEntity();
                e.setRepo(repoKey);
                e.setPrNumber(g.number());
                e.setTitle(truncate(g.title() == null ? "" : g.title(), 1000));
                e.setState(g.state());
                e.setAuthor(g.user() == null ? null : g.user().login());
                e.setCreatedAt(g.createdAt());
                e.setMergedAt(g.mergedAt());
                e.setClosedAt(g.closedAt());
                prs.add(e);
            }
            if (batch.length < PER_PAGE) break;
        }

        List<PrFileEntity> files = new ArrayList<>();
        for (PullRequestEntity pr : prs) {
            if (pr.getMergedAt() == null) continue; // files only for merged PRs
            fetchFiles(owner, name, repoKey, pr.getPrNumber(), files);
        }

        return new FetchResult(prs, files, maxPrsReached);
    }

    private void fetchFiles(String owner, String name, String repoKey, long prNumber,
                            List<PrFileEntity> out) {
        for (int page = 1; ; page++) {
            final int p = page;
            GithubPrFile[] batch = call(owner + "/" + name, () -> client.get()
                    .uri("/repos/{o}/{r}/pulls/{n}/files?per_page={pp}&page={p}",
                            owner, name, prNumber, PER_PAGE, p)
                    .retrieve()
                    .body(GithubPrFile[].class));
            if (batch == null || batch.length == 0) break;

            for (GithubPrFile f : batch) {
                if (f.filename() == null) continue;
                PrFileEntity e = new PrFileEntity();
                e.setRepo(repoKey);
                e.setPrNumber(prNumber);
                e.setFilePath(truncate(f.filename(), 1000));
                out.add(e);
            }
            if (batch.length < PER_PAGE) break;
        }
    }

    private <T> T call(String repo, Supplier<T> request) {
        try {
            return request.get();
        } catch (HttpClientErrorException e) {
            int status = e.getStatusCode().value();
            HttpHeaders headers = e.getResponseHeaders();
            if ((status == 403 || status == 429) && headers != null
                    && "0".equals(headers.getFirst("X-RateLimit-Remaining"))) {
                throw new GitHubRateLimitException(retryAfterSeconds(headers));
            }
            if (status == 404) {
                throw new RepoNotFoundException(repo);
            }
            throw new ResponseStatusException(e.getStatusCode(),
                    "GitHub API error: " + e.getStatusText());
        }
    }

    private long retryAfterSeconds(HttpHeaders headers) {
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

    private static String truncate(String s, int max) {
        return s.length() > max ? s.substring(0, max) : s;
    }
}
