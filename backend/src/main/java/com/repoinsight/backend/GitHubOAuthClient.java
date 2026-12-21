package com.repoinsight.backend;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * Exchanges the OAuth {@code code} for the user's access token. The token is returned to the
 * caller for immediate use and is never stored or logged; neither are the code or the client secret.
 * Of GitHub's response body, only the {@code error} and {@code error_description} fields of a failed
 * exchange are logged, on one line and shortened.
 */
@Service
public class GitHubOAuthClient {

    private static final Logger log = LoggerFactory.getLogger(GitHubOAuthClient.class);

    /** {@code expiresInSeconds} is null when GitHub sent no expiry (non-expiring token). */
    public record UserToken(String value, Long expiresInSeconds) {
        @Override
        public String toString() {
            return "UserToken[redacted]";
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record TokenResponse(@JsonProperty("access_token") String accessToken,
                                 @JsonProperty("expires_in") Long expiresIn, String error,
                                 @JsonProperty("error_description") String errorDescription) {
        @Override
        public String toString() {
            return "TokenResponse[redacted]";
        }
    }

    private final GitHubOAuthCredentials credentials;
    private final RestClient client;

    @Autowired
    public GitHubOAuthClient(GitHubOAuthCredentials credentials) {
        this(credentials, RestClient.builder());
    }

    GitHubOAuthClient(GitHubOAuthCredentials credentials, RestClient.Builder builder) {
        this.credentials = credentials;
        this.client = builder
                .baseUrl("https://github.com")
                .defaultHeader("Accept", "application/json")
                .defaultHeader("User-Agent", "RepoInsight")
                .build();
    }

    public UserToken exchange(String code) {
        // read first: a missing configuration fails here, before any request is made
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("client_id", credentials.clientId());
        form.add("client_secret", credentials.clientSecret());
        form.add("code", code);
        form.add("redirect_uri", credentials.callbackUrl());
        TokenResponse body;
        try {
            body = client.post()
                    .uri("/login/oauth/access_token")
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .body(form)
                    .retrieve()
                    .body(TokenResponse.class);
        } catch (RestClientResponseException e) {
            throw new AnalysisException(ErrorCode.INTERNAL_ERROR, "GitHub API error: HTTP " + e.getStatusCode().value() + ".");
        } catch (RestClientException e) {
            throw new AnalysisException(ErrorCode.INTERNAL_ERROR, "Could not reach GitHub.");
        }
        // GitHub answers 200 with an "error" field for a bad, used or expired code
        if (body == null || body.error() != null || body.accessToken() == null || body.accessToken().isBlank()) {
            log.warn("GitHub token exchange failed: error={} description={}",
                    body == null ? "null_response" : GitHubAppAuth.sanitize(body.error()),
                    body == null ? null : GitHubAppAuth.sanitize(body.errorDescription()));
            throw new AnalysisException(ErrorCode.UNAUTHORIZED, "GitHub sign-in failed.");
        }
        if (body.expiresIn() != null && body.expiresIn() <= 0) {
            throw new AnalysisException(ErrorCode.UNAUTHORIZED, "GitHub sign-in failed.");
        }
        return new UserToken(body.accessToken(), body.expiresIn());
    }

    @Override
    public String toString() {
        return "GitHubOAuthClient[redacted]";
    }
}
