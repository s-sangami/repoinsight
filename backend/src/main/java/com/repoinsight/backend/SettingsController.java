package com.repoinsight.backend;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import tools.jackson.databind.JsonNode;

/**
 * {@code GET/POST /api/settings/{owner}/{repo}} (docs/github-app.md section 4). Access comes from
 * the signed session cookie set at the GitHub sign-in callback: it is scoped to one repo and says
 * whether the user was an admin there. GET needs a session for the repo; POST needs an admin
 * session, a request from a configured origin (CSRF, together with the SameSite cookie) and a free
 * slot in the write limit. No GitHub call and no GitHub token is involved here.
 */
@RestController
public class SettingsController {

    static final String SESSION_COOKIE = "ri_session";
    static final long MAX_BODY_BYTES = 1024 * 1024;

    private final AuthTokens tokens;
    private final RepoSettingsService settings;
    private final List<String> allowedOrigins;
    private final FixedWindowLimiter reads;
    private final FixedWindowLimiter writes;

    @Autowired
    public SettingsController(AuthTokens tokens, RepoSettingsService settings,
                              @Value("${app.cors.allowed-origins:http://localhost:5173}") String[] allowedOrigins,
                              @Value("${app.settings.reads-per-minute:60}") int readsPerMinute,
                              @Value("${app.settings.writes-per-minute:10}") int writesPerMinute) {
        this(tokens, settings, allowedOrigins, new FixedWindowLimiter(readsPerMinute, "app.settings.reads-per-minute"),
                new FixedWindowLimiter(writesPerMinute, "app.settings.writes-per-minute"));
    }

    SettingsController(AuthTokens tokens, RepoSettingsService settings, String[] allowedOrigins,
                       FixedWindowLimiter reads, FixedWindowLimiter writes) {
        this.tokens = tokens;
        this.settings = settings;
        this.allowedOrigins = Arrays.asList(allowedOrigins);
        this.reads = reads;
        this.writes = writes;
    }

    @GetMapping("/api/settings/{owner}/{repo}")
    public Map<String, Object> get(@PathVariable String owner, @PathVariable String repo,
                                   @CookieValue(name = SESSION_COOKIE, required = false) String cookie) {
        RepoUrl target = RepoUrl.of(owner, repo);
        AuthTokens.Session session = session(cookie, target);
        reads.check(target.lockKey());
        return response(settings.get(target.fullName()), session.admin());
    }

    // no "consumes": a wrong content type is then rejected inside the handler, where the flat error advice applies
    @PostMapping("/api/settings/{owner}/{repo}")
    public Map<String, Object> save(@PathVariable String owner, @PathVariable String repo,
                                    @CookieValue(name = SESSION_COOKIE, required = false) String cookie,
                                    @RequestHeader(name = "Origin", required = false) String origin,
                                    @RequestHeader(name = "Content-Length", required = false) Long contentLength,
                                    @RequestBody JsonNode body) {
        RepoUrl target = RepoUrl.of(owner, repo);
        if (origin == null || !allowedOrigins.contains(origin)) {
            throw new AnalysisException(ErrorCode.FORBIDDEN, "This request did not come from the dashboard.");
        }
        AuthTokens.Session session = session(cookie, target);
        if (!session.admin()) {
            throw new AnalysisException(ErrorCode.FORBIDDEN, "Only a repository admin can change the settings.");
        }
        writes.check(target.lockKey());
        if (contentLength != null && contentLength > MAX_BODY_BYTES) {
            throw new AnalysisException(ErrorCode.BAD_PARAMETER, "The request body is too large.");
        }
        RepoSettings validated = RepoSettingsValidator.validate(body);
        return response(settings.save(target.fullName(), validated), true);
    }

    private AuthTokens.Session session(String cookie, RepoUrl target) {
        if (cookie == null || cookie.isBlank()) {
            throw new AnalysisException(ErrorCode.UNAUTHORIZED, "Sign in to open the settings.");
        }
        AuthTokens.Session session = tokens.verifySession(cookie);
        if (!session.repo().toLowerCase(Locale.ROOT).equals(target.lockKey())) {
            throw new AnalysisException(ErrorCode.FORBIDDEN, "Your session is for a different repository.");
        }
        return session;
    }

    private static Map<String, Object> response(RepoSettingsService.StoredSettings stored, boolean canEdit) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("highThreshold", stored.settings().highThreshold());
        body.put("mutedFiles", RepoSettingsValidator.sorted(stored.settings().mutedFiles()));
        body.put("updatedAt", stored.updatedAt() == null ? null : stored.updatedAt().toString());
        body.put("saved", stored.saved());
        body.put("canEdit", canEdit);
        return body;
    }
}
