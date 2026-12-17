package com.repoinsight.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.test.web.client.ExpectedCount;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.RequestMatcher;
import org.springframework.test.web.client.ResponseCreator;
import org.springframework.web.client.RestClient;

import com.nimbusds.jwt.SignedJWT;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

/**
 * The installation-token client against a stubbed HTTP server (no network), a generated key pair
 * and a controllable clock.
 */
class GitHubAppAuthTest {

    private static final String URL = "https://api.github.com/app/installations/42/access_tokens";
    private static final Instant NOW = Instant.parse("2026-06-01T12:00:00Z");
    private static final String TOKEN = "ghs_unitTestToken0123456789abcdefABCDEF";

    private static final class MutableClock extends Clock {
        Instant now = NOW;
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
        void advance(Duration d) { now = now.plus(d); }
    }

    private final MutableClock clock = new MutableClock();
    private final AtomicReference<String> authorization = new AtomicReference<>();
    private final List<String> secrets = new ArrayList<>(); // everything that must stay out of logs and messages

    private MockRestServiceServer server;
    private GitHubAppAuth auth;
    private Logger logger;
    private ListAppender<ILoggingEvent> logs;

    @BeforeEach
    void setUp() {
        setUpWith(Map.of(
                GitHubAppCredentials.APP_ID_VARIABLE, "12345",
                GitHubAppCredentials.PRIVATE_KEY_VARIABLE, GitHubAppTestKeys.pkcs1Pem()));
        secrets.add(GitHubAppTestKeys.fingerprint(GitHubAppTestKeys.pkcs1Pem()));
        secrets.add(GitHubAppTestKeys.fingerprint(GitHubAppTestKeys.pkcs8Pem()));
        secrets.add(TOKEN);

        // Capture everything the app and Spring log, at the most verbose level
        logger = (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
        logs = new ListAppender<>();
        logs.start();
        logger.addAppender(logs);
        logger.setLevel(Level.TRACE);
    }

    @AfterEach
    void tearDown() {
        logger.detachAppender(logs);
        logger.setLevel(Level.INFO);
    }

    private void setUpWith(Map<String, String> env) {
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        GitHubAppJwt jwt = new GitHubAppJwt(new GitHubAppCredentials(env::get), clock);
        auth = new GitHubAppAuth(jwt, builder, clock);
    }

    private static String tokenJson(String token, Instant expiresAt) {
        return "{\"token\":\"" + token + "\",\"expires_at\":\"" + expiresAt + "\","
                + "\"permissions\":{\"contents\":\"read\"},\"repository_selection\":\"all\"}";
    }

    /** Expects one exchange for installation 42 and remembers the JWT that was sent. */
    private void expectExchange(ResponseCreator response) {
        server.expect(ExpectedCount.once(), requestTo(URL))
                .andExpect(method(HttpMethod.POST))
                .andExpect(captureAuthorization())
                .andRespond(response);
    }

    private RequestMatcher captureAuthorization() {
        return request -> {
            String value = request.getHeaders().getFirst(HttpHeaders.AUTHORIZATION);
            authorization.set(value);
            if (value != null && value.startsWith("Bearer ")) {
                secrets.add(value.substring("Bearer ".length()));
            }
        };
    }

    private ResponseCreator ok(Instant expiresAt) {
        return withSuccess(tokenJson(TOKEN, expiresAt), MediaType.APPLICATION_JSON);
    }

    /** Fails if the secret, any JWT sent, or the token shows up in a log line, a message or a toString. */
    private void assertNoSecretsLeaked(Throwable... failures) {
        List<String> seen = new ArrayList<>();
        for (ILoggingEvent event : logs.list) {
            seen.add(event.getFormattedMessage());
            seen.add(String.valueOf(event.getArgumentArray() == null ? "" : List.of(event.getArgumentArray())));
            seen.add(String.valueOf(event.getMDCPropertyMap()));
            if (event.getThrowableProxy() != null) {
                seen.add(event.getThrowableProxy().getMessage());
            }
        }
        for (Throwable failure : failures) {
            for (Throwable t = failure; t != null; t = t.getCause()) {
                seen.add(String.valueOf(t.getMessage()));
                seen.add(t.toString());
            }
        }
        seen.add(auth.toString());
        for (String text : seen) {
            for (String secret : secrets) {
                assertFalse(text.contains(secret), "a secret leaked: " + text);
            }
        }
    }

    // ---- the exchange ----

    @Test
    void postsToTheInstallationEndpointWithAnAppJwt() throws Exception {
        server.expect(ExpectedCount.once(), requestTo(URL))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header(HttpHeaders.ACCEPT, "application/vnd.github+json"))
                .andExpect(header("X-GitHub-Api-Version", "2022-11-28"))
                .andExpect(header("User-Agent", "RepoInsight"))
                .andExpect(captureAuthorization())
                .andExpect(request -> assertEquals("", ((MockClientHttpRequest) request).getBodyAsString()))
                .andRespond(ok(NOW.plusSeconds(3600)));

        assertEquals(TOKEN, auth.installationToken(42));

        server.verify();
        assertTrue(authorization.get().startsWith("Bearer "));
        SignedJWT jwt = SignedJWT.parse(authorization.get().substring("Bearer ".length()));
        assertEquals("12345", jwt.getJWTClaimsSet().getIssuer());
        assertNoSecretsLeaked();
    }

    @Test
    void doesNotSendAnyPersonalAccessToken() {
        server.expect(ExpectedCount.once(), requestTo(URL))
                .andExpect(request -> assertEquals(1, request.getHeaders().get(HttpHeaders.AUTHORIZATION).size()))
                .andExpect(captureAuthorization())
                .andRespond(ok(NOW.plusSeconds(3600)));

        auth.installationToken(42);

        assertTrue(authorization.get().startsWith("Bearer ey"), "the app JWT, not a PAT");
    }

    // ---- caching ----

    @Test
    void reusesACachedTokenWithoutAnotherCall() {
        expectExchange(ok(NOW.plusSeconds(3600)));

        assertEquals(TOKEN, auth.installationToken(42));
        assertEquals(TOKEN, auth.installationToken(42));
        assertEquals(TOKEN, auth.installationToken(42));

        server.verify(); // the single expectation was met exactly once; a second call would have failed
    }

    @Test
    void refreshesFiveMinutesBeforeExpiry() {
        expectExchange(ok(NOW.plusSeconds(3600)));
        auth.installationToken(42);

        clock.advance(Duration.ofMinutes(54)); // 6 minutes left: still cached
        auth.installationToken(42);
        server.verify();

        server.reset();
        expectExchange(withSuccess(tokenJson("ghs_second", NOW.plusSeconds(7200)), MediaType.APPLICATION_JSON));
        clock.advance(Duration.ofMinutes(2)); // 4 minutes left: refresh
        assertEquals("ghs_second", auth.installationToken(42));
        server.verify();
    }

    @Test
    void refreshesAnExpiredToken() {
        expectExchange(ok(NOW.plusSeconds(3600)));
        auth.installationToken(42);

        server.reset();
        expectExchange(withSuccess(tokenJson("ghs_second", NOW.plusSeconds(10_000)), MediaType.APPLICATION_JSON));
        clock.advance(Duration.ofHours(2));

        assertEquals("ghs_second", auth.installationToken(42));
    }

    @Test
    void invalidateForcesANewExchange() {
        expectExchange(ok(NOW.plusSeconds(3600)));
        auth.installationToken(42);

        server.reset();
        expectExchange(withSuccess(tokenJson("ghs_second", NOW.plusSeconds(3600)), MediaType.APPLICATION_JSON));
        auth.invalidate(42);

        assertEquals("ghs_second", auth.installationToken(42));
        server.verify();
    }

    @Test
    void invalidatingAnUnknownInstallationIsHarmless() {
        auth.invalidate(999);
    }

    @Test
    void installationsAreCachedSeparately() {
        expectExchange(ok(NOW.plusSeconds(3600)));
        server.expect(ExpectedCount.once(), requestTo("https://api.github.com/app/installations/7/access_tokens"))
                .andRespond(withSuccess(tokenJson("ghs_seven", NOW.plusSeconds(3600)), MediaType.APPLICATION_JSON));

        assertEquals(TOKEN, auth.installationToken(42));
        assertEquals("ghs_seven", auth.installationToken(7));
        assertEquals(TOKEN, auth.installationToken(42));

        server.verify();
    }

    @Test
    void aFailedExchangeIsNotCached() {
        expectExchange(withStatus(HttpStatus.INTERNAL_SERVER_ERROR));
        assertThrows(AnalysisException.class, () -> auth.installationToken(42));

        server.reset();
        expectExchange(ok(NOW.plusSeconds(3600)));
        assertEquals(TOKEN, auth.installationToken(42));
    }

    @Test
    void concurrentCallersShareOneExchange() throws Exception {
        expectExchange(ok(NOW.plusSeconds(3600)));
        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<String>> results = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                results.add(pool.submit(() -> {
                    start.await();
                    return auth.installationToken(42);
                }));
            }
            start.countDown();
            for (Future<String> result : results) {
                assertEquals(TOKEN, result.get());
            }
        } finally {
            pool.shutdownNow();
        }
        server.verify();
    }

    // ---- GitHub errors ----

    private AnalysisException internal(String message, int status) {
        expectExchange(withStatus(HttpStatus.valueOf(status)).contentType(MediaType.APPLICATION_JSON)
                .body("{\"message\":\"" + TOKEN + " echoed by GitHub\"}"));
        AnalysisException e = assertThrows(AnalysisException.class, () -> auth.installationToken(42));
        assertEquals(ErrorCode.INTERNAL_ERROR, e.code());
        assertEquals(message, e.getMessage());
        assertNull(e.getCause());
        assertNoSecretsLeaked(e);
        return e;
    }

    @Test
    void a401MeansTheAppJwtWasRejected() {
        internal("GitHub App authentication failed.", 401);
    }

    @Test
    void aPlain403MeansTheAppIsNotPermitted() {
        internal("GitHub App is not permitted to access this installation.", 403);
    }

    @Test
    void a404IsAnInstallationThatIsGone() {
        expectExchange(withStatus(HttpStatus.NOT_FOUND));

        AnalysisException e = assertThrows(AnalysisException.class, () -> auth.installationToken(42));

        assertInstanceOf(InstallationNotFoundException.class, e);
        assertEquals(ErrorCode.REPO_NOT_FOUND, e.code());
        assertEquals("GitHub App installation 42 was not found.", e.getMessage());
        assertNoSecretsLeaked(e);
    }

    @Test
    void otherStatusesAreInternalErrors() {
        internal("GitHub API error: HTTP 500.", 500);
        server.reset();
        internal("GitHub API error: HTTP 422.", 422);
    }

    @Test
    void aNetworkFailureIsAnInternalError() {
        expectExchange(withException(new IOException("connection reset, token " + TOKEN)));

        AnalysisException e = assertThrows(AnalysisException.class, () -> auth.installationToken(42));

        assertEquals(ErrorCode.INTERNAL_ERROR, e.code());
        assertEquals("Could not reach the GitHub API.", e.getMessage());
        assertNoSecretsLeaked(e);
    }

    // ---- rate limits ----

    private GitHubRateLimitException rateLimited(HttpStatus status, HttpHeaders headers) {
        expectExchange(withStatus(status).headers(headers));
        GitHubRateLimitException e = assertThrows(GitHubRateLimitException.class, () -> auth.installationToken(42));
        assertNoSecretsLeaked(e);
        return e;
    }

    @Test
    void aPrimaryRateLimitUsesTheResetTime() {
        HttpHeaders headers = new HttpHeaders();
        headers.add("X-RateLimit-Remaining", "0");
        headers.add("X-RateLimit-Reset", String.valueOf(System.currentTimeMillis() / 1000 + 120));

        long seconds = rateLimited(HttpStatus.FORBIDDEN, headers).getRetryAfterSeconds();

        assertTrue(seconds >= 100 && seconds <= 120, "was " + seconds);
    }

    @Test
    void aSecondaryRateLimitUsesRetryAfterEvenWithRequestsRemaining() {
        HttpHeaders headers = new HttpHeaders();
        headers.add("X-RateLimit-Remaining", "4000");
        headers.add("Retry-After", "42");

        assertEquals(42, rateLimited(HttpStatus.FORBIDDEN, headers).getRetryAfterSeconds());
    }

    @Test
    void a429IsAlwaysARateLimit() {
        assertEquals(0, rateLimited(HttpStatus.TOO_MANY_REQUESTS, new HttpHeaders()).getRetryAfterSeconds());
    }

    @Test
    void aRateLimitedResponseMapsToTheExistingFlat429Body() {
        HttpHeaders headers = new HttpHeaders();
        headers.add("Retry-After", "42");
        GitHubRateLimitException e = rateLimited(HttpStatus.FORBIDDEN, headers);

        var response = new ApiExceptionHandler().rateLimited(e);

        assertEquals(429, response.getStatusCode().value());
        assertEquals(Map.of("code", "RATE_LIMITED", "message", "GitHub rate limit reached. Try again later.",
                "retryAfterSeconds", 42L), response.getBody());
    }

    @Test
    void anErrorMapsToTheExistingFlatBody() {
        AnalysisException e = internal("GitHub App authentication failed.", 401);

        var response = new ApiExceptionHandler().analysis(e);

        assertEquals(500, response.getStatusCode().value());
        assertEquals(Map.of("code", "INTERNAL_ERROR", "message", "GitHub App authentication failed."),
                response.getBody());
    }

    // ---- malformed responses ----

    @Test
    void anUnusableSuccessResponseIsAnInternalError() {
        String[] bodies = {
                "{}",
                "{\"token\":\"\",\"expires_at\":\"2026-06-01T13:00:00Z\"}",
                "{\"token\":\"" + TOKEN + "\"}",
                "{\"token\":\"" + TOKEN + "\",\"expires_at\":\"tomorrow\"}",
        };
        for (String body : bodies) {
            server.reset();
            expectExchange(withSuccess(body, MediaType.APPLICATION_JSON));

            AnalysisException e = assertThrows(AnalysisException.class, () -> auth.installationToken(42));

            assertEquals(ErrorCode.INTERNAL_ERROR, e.code());
            assertEquals("GitHub returned an unexpected response.", e.getMessage());
            assertNoSecretsLeaked(e);
        }
    }

    // ---- fail closed ----

    @Test
    void withoutCredentialsItFailsClosedAndMakesNoRequest() {
        setUpWith(Map.of());

        AnalysisException e = assertThrows(AnalysisException.class, () -> auth.installationToken(42));

        assertEquals(ErrorCode.INTERNAL_ERROR, e.code());
        assertEquals("GitHub App is not configured.", e.getMessage());
        server.verify(); // no expectation was set, so any request would have failed the call
        assertNoSecretsLeaked(e);
    }

    @Test
    void anUnusableKeyFailsClosedAndMakesNoRequest() {
        setUpWith(Map.of(
                GitHubAppCredentials.APP_ID_VARIABLE, "12345",
                GitHubAppCredentials.PRIVATE_KEY_VARIABLE, "-----BEGIN RSA PRIVATE KEY-----\nQUJD\n-----END RSA PRIVATE KEY-----"));

        AnalysisException e = assertThrows(AnalysisException.class, () -> auth.installationToken(42));

        assertEquals("GitHub App is not configured.", e.getMessage());
        server.verify();
    }

    @Test
    void rejectsANonPositiveInstallationId() {
        for (long id : new long[] {0, -1}) {
            AnalysisException e = assertThrows(AnalysisException.class, () -> auth.installationToken(id));
            assertEquals(ErrorCode.BAD_PARAMETER, e.code());
        }
    }

    // ---- secrets ----

    @Test
    void toStringsAndLogsOfASuccessfulExchangeShowNoSecret() {
        expectExchange(ok(NOW.plusSeconds(3600)));
        auth.installationToken(42);
        auth.installationToken(42);

        assertEquals("GitHubAppAuth[redacted]", auth.toString());
        assertNoSecretsLeaked();
        assertNotEquals(0, secrets.size());
    }
    // ---- which installation covers a repo

    private static final String INSTALLATION_URL = "https://api.github.com/repos/a/b/installation";

    @Test
    void findsTheInstallationOfARepoWithTheAppJwt() {
        server.expect(requestTo(INSTALLATION_URL))
                .andExpect(method(HttpMethod.GET))
                .andExpect(captureAuthorization())
                .andRespond(withSuccess("{\"id\":77,\"account\":{\"login\":\"a\"}}", MediaType.APPLICATION_JSON));

        assertEquals(77, auth.installationIdForRepo("a", "b").getAsLong());
        assertTrue(authorization.get().startsWith("Bearer ey"), "the app JWT, not an installation token");
    }

    @Test
    void aRepoWithoutTheAppHasNoInstallation() {
        server.expect(requestTo(INSTALLATION_URL)).andRespond(withStatus(HttpStatus.NOT_FOUND));

        assertTrue(auth.installationIdForRepo("a", "b").isEmpty());
    }

    @Test
    void otherLookupFailuresAreFlatErrors() {
        server.expect(requestTo(INSTALLATION_URL)).andRespond(withStatus(HttpStatus.UNAUTHORIZED));

        AnalysisException e = assertThrows(AnalysisException.class, () -> auth.installationIdForRepo("a", "b"));

        assertEquals(ErrorCode.INTERNAL_ERROR, e.code());
        assertEquals("GitHub App authentication failed.", e.getMessage());
    }

    @Test
    void repoLookup401ThrowsSameAsTokenExchange401() {
        server.expect(requestTo(INSTALLATION_URL))
                .andRespond(withStatus(HttpStatus.UNAUTHORIZED).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"message\":\"Bad credentials\"}"));

        AnalysisException e = assertThrows(AnalysisException.class, () -> auth.installationIdForRepo("a", "b"));

        assertEquals(ErrorCode.INTERNAL_ERROR, e.code());
        assertEquals("GitHub App authentication failed.", e.getMessage());
        assertNoSecretsLeaked(e);
    }

    @Test
    void repoLookup403ThrowsSameAsTokenExchange403() {
        server.expect(requestTo(INSTALLATION_URL))
                .andRespond(withStatus(HttpStatus.FORBIDDEN).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"message\":\"Forbidden\"}"));

        AnalysisException e = assertThrows(AnalysisException.class, () -> auth.installationIdForRepo("a", "b"));

        assertEquals(ErrorCode.INTERNAL_ERROR, e.code());
        assertEquals("GitHub App is not permitted to access this installation.", e.getMessage());
        assertNoSecretsLeaked(e);
    }

    @Test
    void repoLookup429IsARateLimit() {
        HttpHeaders headers = new HttpHeaders();
        headers.add("Retry-After", "30");
        server.expect(requestTo(INSTALLATION_URL))
                .andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS).headers(headers));

        GitHubRateLimitException e = assertThrows(GitHubRateLimitException.class,
                () -> auth.installationIdForRepo("a", "b"));

        assertEquals(30, e.getRetryAfterSeconds());
        assertNoSecretsLeaked(e);
    }

    @Test
    void repoLookup500IsAnInternalError() {
        server.expect(requestTo(INSTALLATION_URL))
                .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR));

        AnalysisException e = assertThrows(AnalysisException.class, () -> auth.installationIdForRepo("a", "b"));

        assertEquals(ErrorCode.INTERNAL_ERROR, e.code());
        assertEquals("GitHub API error: HTTP 500.", e.getMessage());
        assertNoSecretsLeaked(e);
    }

    // ---- extractErrorMessage sanitization ----

    @Test
    void extractErrorMessageReplacesLineBreaksAndTruncates() {
        String shortWithNewlines = "line1\nline2\r\nline3";
        assertEquals("line1 line2 line3", GitHubAppAuth.sanitize(shortWithNewlines));

        String longMessage = "x".repeat(250);
        String truncated = GitHubAppAuth.sanitize(longMessage);
        assertEquals(203, truncated.length());
        assertTrue(truncated.endsWith("..."));
        assertEquals("x".repeat(200) + "...", truncated);
    }

    @Test
    void sanitizeHandlesNull() {
        assertNull(GitHubAppAuth.sanitize(null));
    }

    @Test
    void theRepoLookupNeedsTheAppCredentials() {
        setUpWith(Map.of());

        AnalysisException e = assertThrows(AnalysisException.class, () -> auth.installationIdForRepo("a", "b"));

        assertEquals("GitHub App is not configured.", e.getMessage());
        server.verify();
    }
}
