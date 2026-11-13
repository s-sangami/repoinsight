package com.repoinsight.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;

/** Credentials, the signed state and session, and the write limiter. */
class SettingsAuthUnitTest {

    private static final Instant NOW = Instant.parse("2026-06-01T12:00:00Z");

    private static Clock at(Instant instant) {
        return Clock.fixed(instant, ZoneOffset.UTC);
    }

    // ---- credentials

    @Test
    void eachMissingVariableFailsClosedWithoutNamingAnything() {
        for (String missing : SettingsAuthTestSupport.env().keySet()) {
            Map<String, String> env = new HashMap<>(SettingsAuthTestSupport.env());
            env.remove(missing);
            GitHubOAuthCredentials credentials = new GitHubOAuthCredentials(env::get);

            AnalysisException e = assertThrows(AnalysisException.class, credentials::clientId);

            assertEquals(ErrorCode.INTERNAL_ERROR, e.code());
            assertEquals("GitHub sign-in is not configured.", e.getMessage());
        }
    }

    @Test
    void blankValuesAndUnsafeCallbacksAreRejected() {
        for (String callback : new String[] {" ", "http://evil.example.com/cb", "ftp://x/cb", "not a url", "https://x/cb#frag"}) {
            Map<String, String> env = new HashMap<>(SettingsAuthTestSupport.env());
            env.put(GitHubOAuthCredentials.CALLBACK_VARIABLE, callback);
            AnalysisException e = assertThrows(AnalysisException.class,
                    () -> new GitHubOAuthCredentials(env::get).callbackUrl());
            assertEquals(ErrorCode.INTERNAL_ERROR, e.code());
        }
        Map<String, String> local = new HashMap<>(SettingsAuthTestSupport.env());
        local.put(GitHubOAuthCredentials.CALLBACK_VARIABLE, "http://localhost:8080/auth/github/callback");
        assertEquals("http://localhost:8080/auth/github/callback", new GitHubOAuthCredentials(local::get).callbackUrl());
    }

    @Test
    void aFixedEnvironmentIsPickedUpOnTheNextCall() {
        Map<String, String> env = new HashMap<>();
        GitHubOAuthCredentials credentials = new GitHubOAuthCredentials(env::get);
        assertThrows(AnalysisException.class, credentials::clientId);

        env.putAll(SettingsAuthTestSupport.env());

        assertEquals(SettingsAuthTestSupport.CLIENT_ID, credentials.clientId());
    }

    @Test
    void theSecretIsNotInToString() {
        GitHubOAuthCredentials credentials = SettingsAuthTestSupport.credentials();
        credentials.clientId();
        assertFalse(credentials.toString().contains(SettingsAuthTestSupport.CLIENT_SECRET));
    }

    // ---- signed state and session

    @Test
    void stateRoundTripsAndExpiresAfterTenMinutes() {
        AuthTokens tokens = new AuthTokens(SettingsAuthTestSupport.credentials(), at(NOW));
        String state = tokens.signState("a/b", 77, "nonce123");

        AuthTokens.State verified = tokens.verifyState(state);
        assertEquals(new AuthTokens.State("a/b", 77, "nonce123"), verified);

        AuthTokens later = new AuthTokens(SettingsAuthTestSupport.credentials(), at(NOW.plus(Duration.ofMinutes(11))));
        AnalysisException e = assertThrows(AnalysisException.class, () -> later.verifyState(state));
        assertEquals(ErrorCode.BAD_PARAMETER, e.code());
    }

    @Test
    void tamperedMissingAndForeignStatesAreRejected() {
        AuthTokens tokens = new AuthTokens(SettingsAuthTestSupport.credentials(), at(NOW));
        String state = tokens.signState("a/b", 0, "n");
        String otherRepo = state.replace(tokens.signState("a/b", 0, "n").split("\\.")[1],
                java.util.Base64.getUrlEncoder().withoutPadding().encodeToString("evil/repo".getBytes()));

        for (String bad : new String[] {null, "", "garbage", state + "x", otherRepo, state.replace("s1.", "s2."),
                tokens.signSession("a/b", true, NOW.plusSeconds(60))}) {
            AnalysisException e = assertThrows(AnalysisException.class, () -> tokens.verifyState(bad));
            assertEquals(ErrorCode.BAD_PARAMETER, e.code());
        }
        // signed with another secret
        Map<String, String> env = new HashMap<>(SettingsAuthTestSupport.env());
        env.put(GitHubOAuthCredentials.CLIENT_SECRET_VARIABLE, "a-different-secret");
        AuthTokens other = new AuthTokens(new GitHubOAuthCredentials(env::get), at(NOW));
        assertThrows(AnalysisException.class, () -> other.verifyState(state));
    }

    @Test
    void sessionRoundTripsAndKeepsTheAdminFlag() {
        AuthTokens tokens = new AuthTokens(SettingsAuthTestSupport.credentials(), at(NOW));
        Instant expires = NOW.plus(Duration.ofMinutes(30));

        AuthTokens.Session admin = tokens.verifySession(tokens.signSession("a/b", true, expires));
        AuthTokens.Session reader = tokens.verifySession(tokens.signSession("a/b", false, expires));

        assertEquals(new AuthTokens.Session("a/b", true, expires), admin);
        assertFalse(reader.admin());
    }

    @Test
    void expiredTamperedAndForeignSessionsAreUnauthorized() {
        AuthTokens tokens = new AuthTokens(SettingsAuthTestSupport.credentials(), at(NOW));
        String session = tokens.signSession("a/b", false, NOW.plusSeconds(60));
        String promoted = session.replaceFirst("\\.0\\.", ".1."); // reader edits the cookie to become admin

        AuthTokens later = new AuthTokens(SettingsAuthTestSupport.credentials(), at(NOW.plusSeconds(120)));
        for (AuthTokens t : new AuthTokens[] {later}) {
            assertEquals(ErrorCode.UNAUTHORIZED, assertThrows(AnalysisException.class, () -> t.verifySession(session)).code());
        }
        for (String bad : new String[] {null, "", "junk", promoted, session + "A", tokens.signState("a/b", 0, "n")}) {
            AnalysisException e = assertThrows(AnalysisException.class, () -> tokens.verifySession(bad));
            assertEquals(ErrorCode.UNAUTHORIZED, e.code());
        }
        assertNotEquals(session, promoted);
    }

    @Test
    void tokensNeedTheCredentials() {
        AuthTokens tokens = new AuthTokens(SettingsAuthTestSupport.missingCredentials(), at(NOW));
        AnalysisException e = assertThrows(AnalysisException.class, () -> tokens.signState("a/b", 0, "n"));
        assertEquals(ErrorCode.INTERNAL_ERROR, e.code());
    }

    // ---- repo-list user session

    @Test
    void userSessionRoundTripsAndCarriesOnlyTheIdAndExpiry() {
        AuthTokens tokens = new AuthTokens(SettingsAuthTestSupport.credentials(), at(NOW));
        Instant expires = NOW.plus(Duration.ofMinutes(30));

        String cookie = tokens.signUserSession("Abc_123-xyz", expires);

        assertTrue(cookie.startsWith("u1.Abc_123-xyz."));
        assertEquals(new AuthTokens.UserSession("Abc_123-xyz", expires), tokens.verifyUserSession(cookie));
    }

    @Test
    void expiredTamperedAndMalformedUserSessionsAreUnauthorized() {
        AuthTokens tokens = new AuthTokens(SettingsAuthTestSupport.credentials(), at(NOW));
        String cookie = tokens.signUserSession("session1", NOW.plusSeconds(60));
        String otherId = cookie.replace("session1", "session2");
        String longerLife = cookie.replaceFirst("\\." + NOW.plusSeconds(60).getEpochSecond() + "\\.",
                "." + NOW.plusSeconds(99999).getEpochSecond() + ".");

        AuthTokens later = new AuthTokens(SettingsAuthTestSupport.credentials(), at(NOW.plusSeconds(120)));
        assertEquals(ErrorCode.UNAUTHORIZED, assertThrows(AnalysisException.class, () -> later.verifyUserSession(cookie)).code());
        for (String bad : new String[] {null, "", "junk", "u1.a.b", cookie + "A", otherId, longerLife,
                cookie.replace("u1.", "u2.")}) {
            AnalysisException e = assertThrows(AnalysisException.class, () -> tokens.verifyUserSession(bad));
            assertEquals(ErrorCode.UNAUTHORIZED, e.code());
        }
        assertNotEquals(cookie, otherId);
        assertNotEquals(cookie, longerLife);
    }

    @Test
    void aUserSessionAndASettingsSessionNeverVerifyAsEachOther() {
        AuthTokens tokens = new AuthTokens(SettingsAuthTestSupport.credentials(), at(NOW));
        Instant expires = NOW.plusSeconds(60);
        String user = tokens.signUserSession("session1", expires);
        String settings = tokens.signSession("a/b", true, expires);

        assertThrows(AnalysisException.class, () -> tokens.verifySession(user));
        assertThrows(AnalysisException.class, () -> tokens.verifyUserSession(settings));
        assertThrows(AnalysisException.class, () -> tokens.verifyState(user));
        // the same body signed with the settings key is not accepted as a user session
        String body = "u1.session1." + expires.getEpochSecond();
        String forged = body + "." + java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(
                GitHubOAuthCredentials.hmac(SettingsAuthTestSupport.credentials().signingKey("session"),
                        body.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        assertThrows(AnalysisException.class, () -> tokens.verifyUserSession(forged));
    }

    @Test
    void aUserSessionSignedWithAnotherSecretIsRejected() {
        AuthTokens tokens = new AuthTokens(SettingsAuthTestSupport.credentials(), at(NOW));
        Map<String, String> env = new HashMap<>(SettingsAuthTestSupport.env());
        env.put(GitHubOAuthCredentials.CLIENT_SECRET_VARIABLE, "a-different-secret");
        AuthTokens other = new AuthTokens(new GitHubOAuthCredentials(env::get), at(NOW));

        String foreign = other.signUserSession("session1", NOW.plusSeconds(60));

        assertEquals(ErrorCode.UNAUTHORIZED, assertThrows(AnalysisException.class, () -> tokens.verifyUserSession(foreign)).code());
    }

    @Test
    void onlyBase64UrlSessionIdsCanBeSigned() {
        AuthTokens tokens = new AuthTokens(SettingsAuthTestSupport.credentials(), at(NOW));
        for (String bad : new String[] {null, "", "has.dot", "has space", "a".repeat(65)}) {
            assertThrows(IllegalArgumentException.class, () -> tokens.signUserSession(bad, NOW.plusSeconds(60)));
        }
    }

    // ---- limiter

    @Test
    void theLimiterBlocksAfterTheLimitAndReportsWhenToRetry() {
        long[] now = {NOW.toEpochMilli()};
        Clock clock = new Clock() {
            @Override public java.time.ZoneId getZone() { return ZoneOffset.UTC; }
            @Override public Clock withZone(java.time.ZoneId zone) { return this; }
            @Override public Instant instant() { return Instant.ofEpochMilli(now[0]); }
        };
        FixedWindowLimiter limiter = new FixedWindowLimiter(2, clock);

        limiter.check("a/b");
        limiter.check("a/b");
        limiter.check("c/d"); // another key has its own window
        RequestRateLimitedException e = assertThrows(RequestRateLimitedException.class, () -> limiter.check("a/b"));
        assertTrue(e.retryAfterSeconds() >= 1 && e.retryAfterSeconds() <= 60);

        now[0] += 61_000;
        limiter.check("a/b"); // a new window
    }
}
