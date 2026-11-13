package com.repoinsight.backend;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * The two signed values of the sign-in: the OAuth {@code state} (CSRF protection for the login
 * round trip, valid 10 minutes, bound to a repo and to the browser through a nonce cookie) and the
 * settings session (repo-scoped, with the admin flag decided once at the callback). Both are
 * HMAC-SHA256 signed with keys derived from the OAuth client secret and checked in constant time.
 * Neither contains the GitHub user token, which is never kept.
 *
 * <p>The repo-list sign-in has a third signed value, the user session: a random id that names a
 * server-side snapshot of the user's installations. It is signed with a key of its own.
 */
@Component
public class AuthTokens {

    static final Duration STATE_TTL = Duration.ofMinutes(10);

    /** {@code installationId} is 0 when the login did not name one. */
    public record State(String repo, long installationId, String nonce) {}

    public record Session(String repo, boolean admin, Instant expiresAt) {}

    /** The repo-list sign-in: only a random id that names the server-side snapshot, never a repo or a token. */
    public record UserSession(String sessionId, Instant expiresAt) {}

    private static final int MAX_SESSION_ID_LENGTH = 64;

    private static final Base64.Encoder B64 = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder B64D = Base64.getUrlDecoder();

    private final GitHubOAuthCredentials credentials;
    private final Clock clock;

    @Autowired
    public AuthTokens(GitHubOAuthCredentials credentials) {
        this(credentials, Clock.systemUTC());
    }

    AuthTokens(GitHubOAuthCredentials credentials, Clock clock) {
        this.credentials = credentials;
        this.clock = clock;
    }

    public String signState(String repo, long installationId, String nonce) {
        String body = "s1." + enc(repo) + "." + installationId + "."
                + clock.instant().plus(STATE_TTL).getEpochSecond() + "." + nonce;
        return body + "." + mac("state", body);
    }

    /** The state if its signature and expiry check out, else BAD_PARAMETER. */
    public State verifyState(String value) {
        String[] p = verified("state", value, "s1", 6);
        try {
            if (Instant.ofEpochSecond(Long.parseLong(p[3])).isBefore(clock.instant())) {
                throw invalidState();
            }
            return new State(dec(p[1]), Long.parseLong(p[2]), p[4]);
        } catch (IllegalArgumentException e) { // bad number or base64
            throw invalidState();
        }
    }

    public String signSession(String repo, boolean admin, Instant expiresAt) {
        String body = "a1." + enc(repo) + "." + (admin ? 1 : 0) + "." + expiresAt.getEpochSecond();
        return body + "." + mac("session", body);
    }

    /** The session if its signature and expiry check out, else UNAUTHORIZED. */
    public Session verifySession(String value) {
        String[] p = verified("session", value, "a1", 5);
        try {
            Instant expires = Instant.ofEpochSecond(Long.parseLong(p[3]));
            if (expires.isBefore(clock.instant()) || !(p[2].equals("0") || p[2].equals("1"))) {
                throw expiredSession();
            }
            return new Session(dec(p[1]), p[2].equals("1"), expires);
        } catch (IllegalArgumentException e) {
            throw expiredSession();
        }
    }

    /**
     * The repo-list session: {@code u1.<sessionId>.<expiry>.<mac>}, signed with its own key so it can
     * never verify as a settings session (or the other way round). The id must be base64url text.
     */
    public String signUserSession(String sessionId, Instant expiresAt) {
        if (!validSessionId(sessionId)) {
            throw new IllegalArgumentException("sessionId must be 1-" + MAX_SESSION_ID_LENGTH + " base64url characters");
        }
        String body = "u1." + sessionId + "." + expiresAt.getEpochSecond();
        return body + "." + mac("usersession", body);
    }

    /** The user session if its signature and expiry check out, else UNAUTHORIZED. */
    public UserSession verifyUserSession(String value) {
        String[] p = verified("usersession", value, "u1", 4);
        try {
            Instant expires = Instant.ofEpochSecond(Long.parseLong(p[2]));
            if (expires.isBefore(clock.instant()) || !validSessionId(p[1])) {
                throw expiredSession();
            }
            return new UserSession(p[1], expires);
        } catch (IllegalArgumentException e) {
            throw expiredSession();
        }
    }

    private static boolean validSessionId(String id) {
        return id != null && !id.isEmpty() && id.length() <= MAX_SESSION_ID_LENGTH
                && id.chars().allMatch(c -> (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z')
                        || (c >= '0' && c <= '9') || c == '-' || c == '_');
    }

    private String[] verified(String purpose, String value, String version, int parts) {
        boolean state = purpose.equals("state");
        if (value == null || value.length() > 2048) {
            throw state ? invalidState() : expiredSession();
        }
        String[] p = value.split("\\.", -1);
        if (p.length != parts || !p[0].equals(version)) {
            throw state ? invalidState() : expiredSession();
        }
        String body = value.substring(0, value.lastIndexOf('.'));
        byte[] expected = mac(purpose, body).getBytes(StandardCharsets.UTF_8);
        byte[] actual = p[parts - 1].getBytes(StandardCharsets.UTF_8);
        if (!MessageDigest.isEqual(expected, actual)) {
            throw state ? invalidState() : expiredSession();
        }
        return p;
    }

    private String mac(String purpose, String body) {
        return B64.encodeToString(
                GitHubOAuthCredentials.hmac(credentials.signingKey(purpose), body.getBytes(StandardCharsets.UTF_8)));
    }

    private static String enc(String s) {
        return B64.encodeToString(s.getBytes(StandardCharsets.UTF_8));
    }

    private static String dec(String s) {
        return new String(B64D.decode(s), StandardCharsets.UTF_8);
    }

    private static AnalysisException invalidState() {
        return new AnalysisException(ErrorCode.BAD_PARAMETER,
                "The sign-in request is invalid or has expired. Start again.");
    }

    private static AnalysisException expiredSession() {
        return new AnalysisException(ErrorCode.UNAUTHORIZED, "Your session is missing or has expired. Sign in again.");
    }
}
