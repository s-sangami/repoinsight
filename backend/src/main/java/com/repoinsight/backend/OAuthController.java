package com.repoinsight.backend;

import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Locale;
import java.util.OptionalLong;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * GitHub sign-in for the settings page (docs/github-app.md section 7).
 *
 * <p>{@code /auth/github/login} sends the browser to GitHub with a signed {@code state}; a nonce in
 * the state is also set as a short-lived httpOnly cookie, which ties the round trip to this browser.
 * {@code /auth/github/callback} checks both, exchanges the code, asks GitHub (as the user) what the
 * user may do on the repo and (as the App) which installation covers it, then throws the user token
 * away and sets a short-lived, repo-scoped, signed session cookie. The dashboard never holds the
 * token. After the state is accepted, failures redirect to the dashboard with {@code ?error=CODE}
 * so it can show its not-signed-in and not-an-admin screens.
 */
@RestController
public class OAuthController {

    static final String STATE_COOKIE = "ri_state";
    static final String STATE_COOKIE_PATH = "/auth/github";

    private static final Logger log = LoggerFactory.getLogger(OAuthController.class);
    private static final SecureRandom RANDOM = new SecureRandom();

    private final GitHubOAuthCredentials credentials;
    private final GitHubOAuthClient oauth;
    private final GitHubUserClient users;
    private final GitHubAppAuth app;
    private final AuthTokens tokens;
    private final Clock clock;
    private final String frontendUrl;
    private final Duration sessionTtl;
    private final boolean secure;
    private final String sameSite;

    @Autowired
    public OAuthController(GitHubOAuthCredentials credentials, GitHubOAuthClient oauth, GitHubUserClient users,
                           GitHubAppAuth app, AuthTokens tokens,
                           @Value("${app.frontend-url:http://localhost:5173}") String frontendUrl,
                           @Value("${app.session.ttl:30m}") Duration sessionTtl,
                           @Value("${app.session.secure:true}") boolean secure,
                           @Value("${app.session.same-site:Strict}") String sameSite) {
        this(credentials, oauth, users, app, tokens, Clock.systemUTC(), frontendUrl, sessionTtl, secure, sameSite);
    }

    OAuthController(GitHubOAuthCredentials credentials, GitHubOAuthClient oauth, GitHubUserClient users,
                    GitHubAppAuth app, AuthTokens tokens, Clock clock, String frontendUrl, Duration sessionTtl,
                    boolean secure, String sameSite) {
        this.credentials = credentials;
        this.oauth = oauth;
        this.users = users;
        this.app = app;
        this.tokens = tokens;
        this.clock = clock;
        this.frontendUrl = frontendUrl.endsWith("/") ? frontendUrl.substring(0, frontendUrl.length() - 1) : frontendUrl;
        this.sessionTtl = sessionTtl;
        this.secure = secure;
        this.sameSite = sameSite;
    }

    @GetMapping("/auth/github/login")
    public ResponseEntity<Void> login(@RequestParam String repo,
                                      @RequestParam(required = false) Long installationId) {
        RepoUrl target = parseRepo(repo);
        if (installationId != null && installationId <= 0) {
            throw new AnalysisException(ErrorCode.BAD_PARAMETER, "installationId must be positive.");
        }
        String nonce = nonce();
        String state = tokens.signState(target.fullName(), installationId == null ? 0 : installationId, nonce);
        String authorize = "https://github.com/login/oauth/authorize"
                + "?client_id=" + encode(credentials.clientId())
                + "&redirect_uri=" + encode(credentials.callbackUrl())
                + "&state=" + encode(state);
        return ResponseEntity.status(302)
                .header(HttpHeaders.LOCATION, authorize)
                .header(HttpHeaders.SET_COOKIE, cookie(STATE_COOKIE, nonce, STATE_COOKIE_PATH, "Lax",
                        AuthTokens.STATE_TTL).toString())
                .build();
    }

    @GetMapping("/auth/github/callback")
    public ResponseEntity<Void> callback(@RequestParam(required = false) String code,
                                         @RequestParam(required = false) String state,
                                         @RequestParam(required = false) String error,
                                         @CookieValue(name = STATE_COOKIE, required = false) String nonceCookie) {
        AuthTokens.State verified = tokens.verifyState(state);
        // one use: the state cookie is cleared whatever happens next
        ResponseCookie clearState = cookie(STATE_COOKIE, "", STATE_COOKIE_PATH, "Lax", Duration.ZERO);
        if (nonceCookie == null || !MessageDigest.isEqual(nonceCookie.getBytes(StandardCharsets.UTF_8),
                verified.nonce().getBytes(StandardCharsets.UTF_8))) {
            throw new AnalysisException(ErrorCode.BAD_PARAMETER,
                    "The sign-in request is invalid or has expired. Start again.");
        }
        RepoUrl target = parseRepo(verified.repo());
        try {
            if (error != null || code == null || code.isBlank() || code.length() > 256) {
                // the user declined, or GitHub sent no code
                throw new AnalysisException(ErrorCode.UNAUTHORIZED, "GitHub sign-in failed.");
            }
            GitHubOAuthClient.UserToken token = oauth.exchange(code);
            GitHubUserClient.RepoAccess access = users.repoAccess(token.value(), target); // token ends here
            if (!access.read()) {
                throw new AnalysisException(ErrorCode.FORBIDDEN, "You do not have access to this repository.");
            }
            OptionalLong installation = app.installationIdForRepo(target.owner(), target.name());
            if (installation.isEmpty()
                    || (verified.installationId() != 0 && verified.installationId() != installation.getAsLong())) {
                throw new AnalysisException(ErrorCode.FORBIDDEN,
                        "The RepoInsight app is not installed on this repository.");
            }
            Duration ttl = token.expiresInSeconds() == null ? sessionTtl
                    : min(sessionTtl, Duration.ofSeconds(token.expiresInSeconds()));
            Instant expires = clock.instant().plus(ttl);
            String session = tokens.signSession(target.fullName(), access.admin(), expires);
            log.info("Settings sign-in for {} (admin={})", target.fullName(), access.admin());
            return redirect(dashboardUrl(target), clearState,
                    cookie(SettingsController.SESSION_COOKIE, session, "/api", sameSite, ttl));
        } catch (AnalysisException e) {
            log.info("Settings sign-in for {} failed: {}", target.fullName(), e.code());
            return redirect(dashboardUrl(target) + "?error=" + e.code().name(), clearState);
        } catch (GitHubRateLimitException e) {
            log.info("Settings sign-in for {} failed: rate limited", target.fullName());
            return redirect(dashboardUrl(target) + "?error=" + ErrorCode.RATE_LIMITED.name(), clearState);
        }
    }

    private String dashboardUrl(RepoUrl target) {
        return frontendUrl + "/settings/" + target.owner() + "/" + target.name();
    }

    private static ResponseEntity<Void> redirect(String location, ResponseCookie... cookies) {
        ResponseEntity.BodyBuilder b = ResponseEntity.status(302).header(HttpHeaders.LOCATION, URI.create(location).toString());
        for (ResponseCookie c : cookies) {
            b.header(HttpHeaders.SET_COOKIE, c.toString());
        }
        return b.build();
    }

    private ResponseCookie cookie(String name, String value, String path, String sameSite, Duration maxAge) {
        return ResponseCookie.from(name, value)
                .httpOnly(true)
                .secure(secure)
                .sameSite(sameSite)
                .path(path)
                .maxAge(maxAge)
                .build();
    }

    private static RepoUrl parseRepo(String fullName) {
        int slash = fullName == null ? -1 : fullName.indexOf('/');
        if (slash <= 0) {
            throw new AnalysisException(ErrorCode.BAD_PARAMETER, "repo must look like owner/name.");
        }
        return RepoUrl.of(fullName.substring(0, slash), fullName.substring(slash + 1));
    }

    private static Duration min(Duration a, Duration b) {
        return a.compareTo(b) <= 0 ? a : b;
    }

    private static String nonce() {
        byte[] bytes = new byte[18];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    @Override
    public String toString() {
        return "OAuthController[" + frontendUrl.toLowerCase(Locale.ROOT) + "]";
    }
}
