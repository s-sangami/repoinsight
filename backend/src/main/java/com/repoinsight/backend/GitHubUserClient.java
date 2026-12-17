package com.repoinsight.backend;

import java.util.ArrayList;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

/** Calls GitHub as the signed-in user, once, at the sign-in callback. The token is never logged or kept. */
@Service
public class GitHubUserClient {

    private static final Logger log = LoggerFactory.getLogger(GitHubUserClient.class);

    static final int PAGE_SIZE = 100;
    static final int MAX_INSTALLATIONS = 20;
    static final int MAX_REPOSITORY_PAGES = 5;        // 500 repositories of one installation
    static final int MAX_TOTAL_REPOSITORIES = 1000;   // across all installations in one list

    /** What the user may do on the repo; {@code read} is true for admins too. */
    public record RepoAccess(boolean read, boolean admin) {}

    /** An installation the user can see, with the full names ({@code owner/name}) of its repositories. */
    public record Installation(long id, String account, List<String> repositories) {
        public Installation {
            repositories = List.copyOf(repositories);
        }
    }

    /** {@code truncated} is true when a cap cut the list short. */
    public record InstallationList(List<Installation> installations, boolean truncated) {
        public InstallationList {
            installations = List.copyOf(installations);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record Permissions(boolean admin, boolean maintain, boolean push, boolean triage, boolean pull) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record Repo(Permissions permissions) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record Account(String login) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record InstallationItem(long id, Account account) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record InstallationsPage(List<InstallationItem> installations) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record RepositoryItem(@JsonProperty("full_name") String fullName) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record RepositoriesPage(@JsonProperty("total_count") Integer totalCount, List<RepositoryItem> repositories) {}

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

    /**
     * Every installation of the App the user can see ({@code GET /user/installations}), each with its
     * repositories ({@code GET /user/installations/{id}/repositories}), as the user. At most
     * {@value #MAX_INSTALLATIONS} installations, {@value #MAX_REPOSITORY_PAGES} pages of
     * {@value #PAGE_SIZE} repositories per installation and {@value #MAX_TOTAL_REPOSITORIES}
     * repositories in all; when a cap cuts the list short the result says so. The first failed call
     * fails the whole list.
     */
    public InstallationList listInstallations(String userToken) {
        // 20 installations are far fewer than one page, so one request covers the cap
        InstallationsPage page = fetch(userToken, InstallationsPage.class,
                "/user/installations?per_page={s}&page=1", PAGE_SIZE);
        List<InstallationItem> items = page == null || page.installations() == null ? List.of() : page.installations();
        boolean truncated = items.size() > MAX_INSTALLATIONS;
        List<Installation> result = new ArrayList<>();
        int room = MAX_TOTAL_REPOSITORIES;
        for (InstallationItem item : items) {
            if (result.size() == MAX_INSTALLATIONS) {
                break;
            }
            if (item == null || item.id() <= 0 || item.account() == null
                    || item.account().login() == null || item.account().login().isBlank()) {
                continue;
            }
            List<String> repositories = new ArrayList<>();
            if (room > 0) {
                truncated |= collectRepositories(userToken, item.id(), repositories, room);
            } else {
                truncated = true; // no room left to list this installation's repositories
            }
            room -= repositories.size();
            result.add(new Installation(item.id(), item.account().login(), repositories));
        }
        return new InstallationList(result, truncated);
    }

    /** Adds the installation's repositories to {@code into}, at most {@code room}; true when some were left out. */
    private boolean collectRepositories(String userToken, long installationId, List<String> into, int room) {
        Integer total = null;
        for (int page = 1; page <= MAX_REPOSITORY_PAGES; page++) {
            RepositoriesPage body = fetch(userToken, RepositoriesPage.class,
                    "/user/installations/{id}/repositories?per_page={s}&page={p}", installationId, PAGE_SIZE, page);
            List<RepositoryItem> batch = body == null || body.repositories() == null ? List.of() : body.repositories();
            total = body == null ? null : body.totalCount();
            for (RepositoryItem repository : batch) {
                if (repository == null || repository.fullName() == null || repository.fullName().isBlank()) {
                    continue;
                }
                if (into.size() == room) {
                    return true;
                }
                into.add(repository.fullName());
            }
            if (batch.size() < PAGE_SIZE) {
                return false;
            }
        }
        // the last allowed page was full: GitHub's total says whether anything is left
        return total == null || total > into.size();
    }

    private <T> T fetch(String userToken, Class<T> type, String uri, Object... variables) {
        try {
            return client.get()
                    .uri(uri, variables)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + userToken)
                    .retrieve()
                    .body(type);
        } catch (RestClientResponseException e) {
            throw mapListFailure(e);
        } catch (RestClientException e) {
            throw new AnalysisException(ErrorCode.INTERNAL_ERROR, "Could not reach the GitHub API.");
        }
    }

    private static RuntimeException mapFailure(RestClientResponseException e) {
        int status = e.getStatusCode().value();
        log.warn("GitHub user API call failed: HTTP {}", status);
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

    /** The installation list is not about one repo, so a 403 or 404 gets its own wording. */
    private static RuntimeException mapListFailure(RestClientResponseException e) {
        int status = e.getStatusCode().value();
        log.warn("GitHub installations API call failed: HTTP {}", status);
        HttpHeaders headers = e.getResponseHeaders();
        if (GitHubRateLimits.isRateLimited(status, headers)) {
            return new GitHubRateLimitException(GitHubRateLimits.retryAfterSeconds(headers));
        }
        return switch (status) {
            case 401 -> new AnalysisException(ErrorCode.UNAUTHORIZED, "GitHub sign-in failed.");
            case 403 -> new AnalysisException(ErrorCode.FORBIDDEN, "GitHub did not allow listing your installations.");
            default -> new AnalysisException(ErrorCode.INTERNAL_ERROR, "GitHub API error: HTTP " + status + ".");
        };
    }

    @Override
    public String toString() {
        return "GitHubUserClient[redacted]";
    }
}
