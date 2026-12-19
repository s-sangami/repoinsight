package com.repoinsight.backend;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code GET /api/installations} (docs/github-app.md section 5): the installations and repositories
 * the user could see when they signed in through the repo-less login. The answer is the snapshot taken
 * at the sign-in callback, found through the signed user session cookie; no GitHub call and no GitHub
 * token is involved here. A missing, forged or expired session, or a snapshot that is gone, is a 401,
 * which tells the dashboard to send the user back to sign in.
 */
@RestController
public class InstallationsController {

    static final String USER_SESSION_COOKIE = "ri_user_session";
    static final String USER_SESSION_COOKIE_PATH = "/api/installations";

    private final AuthTokens tokens;
    private final InstallationSnapshotStore snapshots;
    private final FixedWindowLimiter reads;

    @Autowired
    public InstallationsController(AuthTokens tokens, InstallationSnapshotStore snapshots,
                                   @Value("${app.installations.reads-per-minute:60}") int readsPerMinute) {
        this(tokens, snapshots, new FixedWindowLimiter(readsPerMinute, "app.installations.reads-per-minute"));
    }

    InstallationsController(AuthTokens tokens, InstallationSnapshotStore snapshots, FixedWindowLimiter reads) {
        this.tokens = tokens;
        this.snapshots = snapshots;
        this.reads = reads;
    }

    @GetMapping("/api/installations")
    public ResponseEntity<Map<String, Object>> list(
            @CookieValue(name = USER_SESSION_COOKIE, required = false) String cookie) {
        if (cookie == null || cookie.isBlank()) {
            throw signInAgain();
        }
        AuthTokens.UserSession session = tokens.verifyUserSession(cookie);
        reads.check(session.sessionId());
        GitHubUserClient.InstallationList list = snapshots.get(session.sessionId()).orElseThrow(this::signInAgain);

        List<Map<String, Object>> installations = new ArrayList<>();
        for (GitHubUserClient.Installation installation : list.installations()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("installationId", installation.id());
            item.put("account", installation.account());
            item.put("repositories", installation.repositories());
            installations.add(item);
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("installations", installations);
        if (list.truncated()) {
            body.put("truncated", true);
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }

    private AnalysisException signInAgain() {
        return new AnalysisException(ErrorCode.UNAUTHORIZED, "Your session is missing or has expired. Sign in again.");
    }

    @Override
    public String toString() {
        return "InstallationsController";
    }
}
