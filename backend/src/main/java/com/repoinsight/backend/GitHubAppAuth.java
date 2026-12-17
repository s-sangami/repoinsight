package com.repoinsight.backend;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Map;
import java.util.OptionalLong;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;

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
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Installation access tokens for the GitHub App. A token (valid for an hour) is cached per
 * installation and reused until {@value #REFRESH_MARGIN_MINUTES} minutes before it expires, then
 * exchanged again with a fresh app JWT. {@link #invalidate} drops a token GitHub rejected early.
 *
 * <p>Neither the JWT nor a token is ever logged, put in an error message or written to a file.
 */
@Service
public class GitHubAppAuth {

    static final int REFRESH_MARGIN_MINUTES = 5;
    static final Duration REFRESH_MARGIN = Duration.ofMinutes(REFRESH_MARGIN_MINUTES);

    private static final Logger log = LoggerFactory.getLogger(GitHubAppAuth.class);

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record TokenResponse(String token, @JsonProperty("expires_at") String expiresAt) {
        @Override
        public String toString() {
            return "TokenResponse[redacted]";
        }
    }

    private record CachedToken(String value, Instant expiresAt) {
        @Override
        public String toString() {
            return "CachedToken[expiresAt=" + expiresAt + "]";
        }
    }

    private final GitHubAppJwt jwt;
    private final RestClient client;
    private final Clock clock;
    private final Map<Long, CachedToken> cache = new ConcurrentHashMap<>();
    private final Map<Long, ReentrantLock> locks = new ConcurrentHashMap<>();

    @Autowired
    public GitHubAppAuth(GitHubAppJwt jwt) {
        this(jwt, RestClient.builder(), Clock.systemUTC());
    }

    // TODO: replace this duplicated RestClient setup (as in GithubRepoInfoClient) with a shared GitHub client bean.
    // Unlike the other clients it sends no github.token: it authenticates with the app JWT per request.
    GitHubAppAuth(GitHubAppJwt jwt, RestClient.Builder builder, Clock clock) {
        this.jwt = jwt;
        this.clock = clock;
        this.client = builder
                .baseUrl("https://api.github.com")
                .defaultHeader("Accept", "application/vnd.github+json")
                .defaultHeader("X-GitHub-Api-Version", "2022-11-28")
                .defaultHeader("User-Agent", "RepoInsight")
                .build();
    }

    /** A valid installation access token, from the cache when it has more than the margin left. */
    public String installationToken(long installationId) {
        if (installationId <= 0) {
            throw new AnalysisException(ErrorCode.BAD_PARAMETER, "installationId must be positive.");
        }
        CachedToken cached = cache.get(installationId);
        if (isFresh(cached)) {
            return cached.value();
        }
        // One exchange per installation at a time: callers that wait reuse the token the first one fetched
        ReentrantLock lock = locks.computeIfAbsent(installationId, id -> new ReentrantLock());
        lock.lock();
        try {
            cached = cache.get(installationId);
            if (isFresh(cached)) {
                return cached.value();
            }
            CachedToken fresh = exchange(installationId);
            cache.put(installationId, fresh);
            return fresh.value();
        } finally {
            lock.unlock();
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record RepoInstallation(long id) {}

    /**
     * The installation of this App on the repo, looked up as the App (JWT), or empty when the App is
     * not installed there. This is how "the installation belongs to the repo" is checked.
     */
    public OptionalLong installationIdForRepo(String owner, String name) {
        String appJwt = jwt.create(); // fails closed when the environment is not set up
        try {
            RepoInstallation body = client.get()
                    .uri("/repos/{o}/{r}/installation", owner, name)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + appJwt)
                    .retrieve()
                    .body(RepoInstallation.class);
            return body == null || body.id() <= 0 ? OptionalLong.empty() : OptionalLong.of(body.id());
        } catch (RestClientResponseException e) {
            if (e.getStatusCode().value() == 404) {
                return OptionalLong.empty();
            }
            int status = e.getStatusCode().value();
            log.warn("GitHub App installation lookup failed for {}/{}: status={} message={}",
                    owner, name, status, extractErrorMessage(e));
            throw statusToException(status, e);
        } catch (RestClientException e) {
            log.warn("Could not reach the GitHub API for a repo installation lookup");
            throw new AnalysisException(ErrorCode.INTERNAL_ERROR, "Could not reach the GitHub API.");
        }
    }

    /** Forgets the cached token, for when GitHub rejected it before its stated expiry. */
    public void invalidate(long installationId) {
        cache.remove(installationId);
    }

    @Override
    public String toString() {
        return "GitHubAppAuth[redacted]";
    }

    private boolean isFresh(CachedToken token) {
        return token != null && token.expiresAt().minus(REFRESH_MARGIN).isAfter(clock.instant());
    }

    private CachedToken exchange(long installationId) {
        String appJwt = jwt.create(); // fails closed when the environment is not set up
        TokenResponse body;
        try {
            body = client.post()
                    .uri("/app/installations/{id}/access_tokens", installationId)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + appJwt)
                    .retrieve()
                    .body(TokenResponse.class);
        } catch (RestClientResponseException e) {
            throw mapFailure(installationId, e);
        } catch (RestClientException e) {
            log.warn("Could not reach the GitHub API for installation {}", installationId);
            throw new AnalysisException(ErrorCode.INTERNAL_ERROR, "Could not reach the GitHub API.");
        }
        return parse(installationId, body);
    }

    private CachedToken parse(long installationId, TokenResponse body) {
        if (body == null || body.token() == null || body.token().isBlank() || body.expiresAt() == null) {
            log.warn("GitHub returned an unusable token response for installation {}", installationId);
            throw new AnalysisException(ErrorCode.INTERNAL_ERROR, "GitHub returned an unexpected response.");
        }
        try {
            return new CachedToken(body.token(), Instant.parse(body.expiresAt()));
        } catch (DateTimeParseException e) {
            log.warn("GitHub returned an unusable token expiry for installation {}", installationId);
            throw new AnalysisException(ErrorCode.INTERNAL_ERROR, "GitHub returned an unexpected response.");
        }
    }

    private static final ObjectMapper ERROR_MAPPER = new ObjectMapper();

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record GitHubError(String message) {}

    static String extractErrorMessage(RestClientResponseException e) {
        try {
            GitHubError body = ERROR_MAPPER.readValue(e.getResponseBodyAsString(), GitHubError.class);
            return body.message() != null ? sanitize(body.message()) : "(no message)";
        } catch (Exception ignored) {
            return "(unparseable)";
        }
    }

    static String sanitize(String value) {
        if (value == null) {
            return null;
        }
        String flat = value.replaceAll("[\\r\\n]+", " ");
        return flat.length() <= 200 ? flat : flat.substring(0, 200) + "...";
    }

    /**
     * Only the HTTP status and GitHub's public "message" field are logged: never request headers,
     * JWTs or tokens.
     */
    private RuntimeException mapFailure(long installationId, RestClientResponseException e) {
        int status = e.getStatusCode().value();
        log.warn("GitHub App token exchange failed for installation {} (HTTP {})", installationId, status);
        if (status == 404) {
            return new InstallationNotFoundException(installationId);
        }
        return statusToException(status, e);
    }

    private static RuntimeException statusToException(int status, RestClientResponseException e) {
        HttpHeaders headers = e.getResponseHeaders();
        if (GitHubRateLimits.isRateLimited(status, headers)) {
            return new GitHubRateLimitException(GitHubRateLimits.retryAfterSeconds(headers));
        }
        return switch (status) {
            case 401 -> new AnalysisException(ErrorCode.INTERNAL_ERROR, "GitHub App authentication failed.");
            case 403 -> new AnalysisException(ErrorCode.INTERNAL_ERROR,
                    "GitHub App is not permitted to access this installation.");
            default -> new AnalysisException(ErrorCode.INTERNAL_ERROR, "GitHub API error: HTTP " + status + ".");
        };
    }
}
