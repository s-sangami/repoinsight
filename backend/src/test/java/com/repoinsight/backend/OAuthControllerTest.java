package com.repoinsight.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalLong;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import jakarta.servlet.http.Cookie;

class OAuthControllerTest {

    private static final String FRONTEND = "http://localhost:5173";
    private static final String NONCE = "nonce-abc";

    private final GitHubOAuthCredentials credentials = SettingsAuthTestSupport.credentials();
    private final AuthTokens tokens = new AuthTokens(credentials);
    private GitHubOAuthClient oauth;
    private GitHubUserClient users;
    private GitHubAppAuth app;
    private InstallationSnapshotStore snapshots;
    private MockMvc mvc;
    private Logger logger;
    private ListAppender<ILoggingEvent> logs;

    @BeforeEach
    void setUp() {
        oauth = mock(GitHubOAuthClient.class);
        users = mock(GitHubUserClient.class);
        app = mock(GitHubAppAuth.class);
        snapshots = new InstallationSnapshotStore(50);
        mvc = mvcFor(credentials);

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

    private MockMvc mvcFor(GitHubOAuthCredentials creds) {
        AuthTokens t = creds == credentials ? tokens : new AuthTokens(creds);
        OAuthController controller = new OAuthController(creds, oauth, users, app, t, snapshots,
                java.time.Clock.systemUTC(), FRONTEND + "/", "installed", Duration.ofMinutes(30), true, "Strict");
        return MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new ApiExceptionHandler(), new AnalyzeApiExceptionHandler())
                .build();
    }

    private void signedInAs(boolean read, boolean admin, Long expiresIn, long installation) {
        when(oauth.exchange(SettingsAuthTestSupport.CODE))
                .thenReturn(new GitHubOAuthClient.UserToken(SettingsAuthTestSupport.USER_TOKEN, expiresIn));
        when(users.repoAccess(anyString(), any())).thenReturn(new GitHubUserClient.RepoAccess(read, admin));
        when(app.installationIdForRepo("a", "b"))
                .thenReturn(installation > 0 ? OptionalLong.of(installation) : OptionalLong.empty());
    }

    private MvcResult callback(String state, String nonceCookie, String code) throws Exception {
        var req = get("/auth/github/callback").param("state", state);
        if (code != null) {
            req = req.param("code", code);
        }
        if (nonceCookie != null) {
            req = req.cookie(new Cookie(OAuthController.STATE_COOKIE, nonceCookie));
        }
        return mvc.perform(req).andReturn();
    }

    private String validState(long installationId) {
        return tokens.signState("a/b", installationId, NONCE);
    }

    private static String setCookie(MvcResult r, String name) {
        return r.getResponse().getHeaders("Set-Cookie").stream()
                .filter(c -> c.startsWith(name + "=")).findFirst().orElse(null);
    }

    private void assertNoSecretsLogged(MvcResult... results) {
        List<String> seen = new ArrayList<>();
        // The user token and the client secret must appear nowhere. The one-time code and the state are
        // checked in our own log lines only: Spring's TRACE logging prints handler arguments, which
        // include them, but that logging is off by default.
        for (ILoggingEvent e : logs.list) {
            String text = e.getFormattedMessage()
                    + (e.getThrowableProxy() == null ? "" : e.getThrowableProxy().getMessage());
            assertFalse(text.contains(SettingsAuthTestSupport.USER_TOKEN), text);
            assertFalse(text.contains(SettingsAuthTestSupport.CLIENT_SECRET), text);
            if (e.getLoggerName().startsWith("com.repoinsight")) {
                seen.add(text);
            }
        }
        for (MvcResult r : results) {
            seen.addAll(r.getResponse().getHeaderNames().stream()
                    .flatMap(n -> r.getResponse().getHeaders(n).stream().map(Object::toString)).toList());
            try {
                seen.add(r.getResponse().getContentAsString());
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }
        for (String text : seen) {
            assertFalse(text.contains(SettingsAuthTestSupport.USER_TOKEN), text);
            assertFalse(text.contains(SettingsAuthTestSupport.CLIENT_SECRET), text);
            assertFalse(text.contains(SettingsAuthTestSupport.CODE), text);
        }
    }

    // ---- login

    @Test
    void loginRedirectsToGitHubWithASignedStateAndSetsTheNonceCookie() throws Exception {
        MvcResult r = mvc.perform(get("/auth/github/login").param("repo", "a/b").param("installationId", "77"))
                .andExpect(status().isFound()).andReturn();

        String location = r.getResponse().getHeader("Location");
        assertTrue(location.startsWith("https://github.com/login/oauth/authorize?client_id=Iv1.testclientid"));
        assertTrue(location.contains("redirect_uri=" + java.net.URLEncoder.encode(
                SettingsAuthTestSupport.CALLBACK, StandardCharsets.UTF_8)));
        assertFalse(location.contains(SettingsAuthTestSupport.CLIENT_SECRET));

        String state = URLDecoder.decode(location.substring(location.indexOf("state=") + 6), StandardCharsets.UTF_8);
        AuthTokens.State verified = tokens.verifyState(state);
        assertEquals("a/b", verified.repo());
        assertEquals(77, verified.installationId());

        String cookie = setCookie(r, OAuthController.STATE_COOKIE);
        assertTrue(cookie.contains("HttpOnly") && cookie.contains("Secure") && cookie.contains("SameSite=Lax"));
        assertTrue(cookie.contains("Path=/auth/github") && cookie.contains("Max-Age=600"));
        assertTrue(cookie.startsWith(OAuthController.STATE_COOKIE + "=" + verified.nonce() + ";"));
    }

    @Test
    void loginRejectsABadRepoAndFailsFirstUseWithoutCredentials() throws Exception {
        mvc.perform(get("/auth/github/login").param("repo", "nonsense"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("BAD_PARAMETER"));
        mvc.perform(get("/auth/github/login").param("repo", "a/b").param("installationId", "0"))
                .andExpect(status().isBadRequest());

        mvcFor(SettingsAuthTestSupport.missingCredentials()).perform(get("/auth/github/login").param("repo", "a/b"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value("INTERNAL_ERROR"))
                .andExpect(jsonPath("$.message").value("GitHub sign-in is not configured."));
    }

    // ---- callback

    @Test
    void anAdminGetsARepoScopedSessionCookieAndNoTokenLeaves() throws Exception {
        signedInAs(true, true, null, 77);

        MvcResult r = callback(validState(77), NONCE, SettingsAuthTestSupport.CODE);

        assertEquals(302, r.getResponse().getStatus());
        assertEquals(FRONTEND + "/settings/a/b", r.getResponse().getHeader("Location"));
        String cookie = setCookie(r, SettingsController.SESSION_COOKIE);
        assertTrue(cookie.contains("HttpOnly") && cookie.contains("Secure") && cookie.contains("SameSite=Strict"));
        assertTrue(cookie.contains("Path=/api") && cookie.contains("Max-Age=1800"));
        String value = cookie.substring(cookie.indexOf('=') + 1, cookie.indexOf(';'));
        AuthTokens.Session session = tokens.verifySession(value);
        assertEquals("a/b", session.repo());
        assertTrue(session.admin());
        assertTrue(setCookie(r, OAuthController.STATE_COOKIE).contains("Max-Age=0"));
        assertNoSecretsLogged(r);
    }

    @Test
    void aReaderGetsANonAdminSession() throws Exception {
        signedInAs(true, false, null, 77);

        MvcResult r = callback(validState(0), NONCE, SettingsAuthTestSupport.CODE);

        String cookie = setCookie(r, SettingsController.SESSION_COOKIE);
        String value = cookie.substring(cookie.indexOf('=') + 1, cookie.indexOf(';'));
        assertFalse(tokens.verifySession(value).admin());
    }

    @Test
    void theSessionNeverOutlivesTheGitHubTokenExpiry() throws Exception {
        signedInAs(true, true, 120L, 77);

        MvcResult r = callback(validState(0), NONCE, SettingsAuthTestSupport.CODE);

        String cookie = setCookie(r, SettingsController.SESSION_COOKIE);
        assertTrue(cookie.contains("Max-Age=120"), cookie);
        String value = cookie.substring(cookie.indexOf('=') + 1, cookie.indexOf(';'));
        assertTrue(tokens.verifySession(value).expiresAt().isBefore(Instant.now().plusSeconds(125)));
    }

    @Test
    void aUserWithoutAccessIsSentBackWithForbiddenAndNoSession() throws Exception {
        signedInAs(false, false, null, 77);

        MvcResult r = callback(validState(0), NONCE, SettingsAuthTestSupport.CODE);

        assertEquals(FRONTEND + "/settings/a/b?error=FORBIDDEN", r.getResponse().getHeader("Location"));
        assertEquals(null, setCookie(r, SettingsController.SESSION_COOKIE));
        assertNoSecretsLogged(r);
    }

    @Test
    void aWrongInstallationIsForbidden() throws Exception {
        signedInAs(true, true, null, 77);

        MvcResult r = callback(validState(5), NONCE, SettingsAuthTestSupport.CODE);

        assertEquals(FRONTEND + "/settings/a/b?error=FORBIDDEN", r.getResponse().getHeader("Location"));
        assertEquals(null, setCookie(r, SettingsController.SESSION_COOKIE));
    }

    @Test
    void anAppNotInstalledOnTheRepoIsForbidden() throws Exception {
        signedInAs(true, true, null, 0);

        MvcResult r = callback(validState(0), NONCE, SettingsAuthTestSupport.CODE);

        assertEquals(FRONTEND + "/settings/a/b?error=FORBIDDEN", r.getResponse().getHeader("Location"));
        assertEquals(null, setCookie(r, SettingsController.SESSION_COOKIE));
    }

    @Test
    void aFailedExchangeOrADeclinedLoginIsUnauthorized() throws Exception {
        when(oauth.exchange(anyString())).thenThrow(new AnalysisException(ErrorCode.UNAUTHORIZED, "GitHub sign-in failed."));
        MvcResult failed = callback(validState(0), NONCE, SettingsAuthTestSupport.CODE);
        assertEquals(FRONTEND + "/settings/a/b?error=UNAUTHORIZED", failed.getResponse().getHeader("Location"));

        MvcResult declined = mvc.perform(get("/auth/github/callback").param("state", validState(0))
                .param("error", "access_denied").cookie(new Cookie(OAuthController.STATE_COOKIE, NONCE))).andReturn();
        assertEquals(FRONTEND + "/settings/a/b?error=UNAUTHORIZED", declined.getResponse().getHeader("Location"));
        verify(oauth).exchange(anyString()); // only the first attempt got as far as GitHub
    }

    @Test
    void aGitHubRateLimitIsReportedToTheDashboard() throws Exception {
        when(oauth.exchange(anyString())).thenThrow(new GitHubRateLimitException(30));

        MvcResult r = callback(validState(0), NONCE, SettingsAuthTestSupport.CODE);

        assertEquals(FRONTEND + "/settings/a/b?error=RATE_LIMITED", r.getResponse().getHeader("Location"));
    }

    @Test
    void aStateThatDoesNotMatchTheBrowserOrTheSignatureNeverReachesGitHub() throws Exception {
        MvcResult wrongNonce = callback(validState(0), "someone-elses-nonce", SettingsAuthTestSupport.CODE);
        MvcResult noCookie = callback(validState(0), null, SettingsAuthTestSupport.CODE);
        MvcResult tampered = callback(validState(0) + "x", NONCE, SettingsAuthTestSupport.CODE);
        MvcResult missing = mvc.perform(get("/auth/github/callback").param("code", SettingsAuthTestSupport.CODE)).andReturn();

        for (MvcResult r : new MvcResult[] {wrongNonce, noCookie, tampered, missing}) {
            assertEquals(400, r.getResponse().getStatus());
            assertTrue(r.getResponse().getContentAsString().contains("\"code\":\"BAD_PARAMETER\""));
            assertEquals(null, setCookie(r, SettingsController.SESSION_COOKIE));
        }
        verify(oauth, never()).exchange(anyString());
        assertNoSecretsLogged(wrongNonce, noCookie, tampered, missing);
    }

    @Test
    void anExpiredStateIsRejected() throws Exception {
        AuthTokens old = new AuthTokens(credentials,
                java.time.Clock.fixed(Instant.now().minus(Duration.ofMinutes(20)), java.time.ZoneOffset.UTC));

        MvcResult r = callback(old.signState("a/b", 0, NONCE), NONCE, SettingsAuthTestSupport.CODE);

        assertEquals(400, r.getResponse().getStatus());
        verify(oauth, never()).exchange(anyString());
    }

    // ---- repo-list mode (login without a repo)

    private static final GitHubUserClient.InstallationList LIST = new GitHubUserClient.InstallationList(
            List.of(new GitHubUserClient.Installation(123, "s-sangami", List.of("s-sangami/repoinsight"))), false);

    private String listState(long installationId) {
        return tokens.signState("", installationId, NONCE);
    }

    private static String cookieValue(String setCookie) {
        return setCookie.substring(setCookie.indexOf('=') + 1, setCookie.indexOf(';'));
    }

    @Test
    void loginWithoutARepoStartsTheRepoListFlowWithAStateThatNamesNoRepo() throws Exception {
        MvcResult r = mvc.perform(get("/auth/github/login").param("installationId", "77"))
                .andExpect(status().isFound()).andReturn();

        String location = r.getResponse().getHeader("Location");
        assertTrue(location.startsWith("https://github.com/login/oauth/authorize?client_id=Iv1.testclientid"));
        String state = URLDecoder.decode(location.substring(location.indexOf("state=") + 6), StandardCharsets.UTF_8);
        AuthTokens.State verified = tokens.verifyState(state);
        assertEquals("", verified.repo());
        assertEquals(77, verified.installationId());
        assertTrue(setCookie(r, OAuthController.STATE_COOKIE).startsWith(OAuthController.STATE_COOKIE + "=" + verified.nonce() + ";"));

        mvc.perform(get("/auth/github/login")).andExpect(status().isFound());
        mvc.perform(get("/auth/github/login").param("installationId", "0")).andExpect(status().isBadRequest());
    }

    @Test
    void aBlankOrBadRepoIsStillRejectedAndIsNotTheRepoListFlow() throws Exception {
        mvc.perform(get("/auth/github/login").param("repo", ""))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("BAD_PARAMETER"));
        mvc.perform(get("/auth/github/login").param("repo", "nonsense")).andExpect(status().isBadRequest());
    }

    @Test
    void theRepoListCallbackKeepsTheListServerSideAndSetsOnlyAnIdCookie() throws Exception {
        when(oauth.exchange(SettingsAuthTestSupport.CODE))
                .thenReturn(new GitHubOAuthClient.UserToken(SettingsAuthTestSupport.USER_TOKEN, null));
        when(users.listInstallations(SettingsAuthTestSupport.USER_TOKEN)).thenReturn(LIST);

        MvcResult r = callback(listState(0), NONCE, SettingsAuthTestSupport.CODE);

        assertEquals(302, r.getResponse().getStatus());
        assertEquals(FRONTEND + "/installed", r.getResponse().getHeader("Location"));
        String cookie = setCookie(r, InstallationsController.USER_SESSION_COOKIE);
        assertTrue(cookie.contains("HttpOnly") && cookie.contains("Secure") && cookie.contains("SameSite=Strict"));
        assertTrue(cookie.contains("Path=/api/installations") && cookie.contains("Max-Age=1800"));
        AuthTokens.UserSession session = tokens.verifyUserSession(cookieValue(cookie));
        assertEquals(LIST, snapshots.get(session.sessionId()).orElseThrow());
        assertFalse(cookie.contains("s-sangami"), "the cookie carries an id, not the list");
        assertEquals(null, setCookie(r, SettingsController.SESSION_COOKIE));
        assertTrue(setCookie(r, OAuthController.STATE_COOKIE).contains("Max-Age=0"));
        verify(users, never()).repoAccess(anyString(), any());
        verify(app, never()).installationIdForRepo(anyString(), anyString());
        assertNoSecretsLogged(r);
    }

    @Test
    void eachRepoListSignInGetsItsOwnSessionId() throws Exception {
        when(oauth.exchange(anyString()))
                .thenReturn(new GitHubOAuthClient.UserToken(SettingsAuthTestSupport.USER_TOKEN, null));
        when(users.listInstallations(anyString())).thenReturn(LIST);

        String first = cookieValue(setCookie(callback(listState(0), NONCE, "c1"), InstallationsController.USER_SESSION_COOKIE));
        String second = cookieValue(setCookie(callback(listState(0), NONCE, "c2"), InstallationsController.USER_SESSION_COOKIE));

        assertFalse(tokens.verifyUserSession(first).sessionId().equals(tokens.verifyUserSession(second).sessionId()));
    }

    @Test
    void theRepoListSessionNeverOutlivesTheGitHubTokenExpiry() throws Exception {
        when(oauth.exchange(anyString())).thenReturn(new GitHubOAuthClient.UserToken(SettingsAuthTestSupport.USER_TOKEN, 120L));
        when(users.listInstallations(anyString())).thenReturn(LIST);

        MvcResult r = callback(listState(0), NONCE, SettingsAuthTestSupport.CODE);

        String cookie = setCookie(r, InstallationsController.USER_SESSION_COOKIE);
        assertTrue(cookie.contains("Max-Age=120"), cookie);
        assertTrue(tokens.verifyUserSession(cookieValue(cookie)).expiresAt().isBefore(Instant.now().plusSeconds(125)));
    }

    @Test
    void repoListFailuresRedirectWithTheErrorCodeAndSetNoSession() throws Exception {
        when(oauth.exchange(anyString())).thenReturn(new GitHubOAuthClient.UserToken(SettingsAuthTestSupport.USER_TOKEN, null));
        when(users.listInstallations(anyString()))
                .thenThrow(new AnalysisException(ErrorCode.UNAUTHORIZED, "GitHub sign-in failed."))
                .thenThrow(new GitHubRateLimitException(30));

        MvcResult unauthorized = callback(listState(0), NONCE, SettingsAuthTestSupport.CODE);
        MvcResult limited = callback(listState(0), NONCE, SettingsAuthTestSupport.CODE);
        MvcResult declined = mvc.perform(get("/auth/github/callback").param("state", listState(0))
                .param("error", "access_denied").cookie(new Cookie(OAuthController.STATE_COOKIE, NONCE))).andReturn();

        assertEquals(FRONTEND + "/installed?error=UNAUTHORIZED", unauthorized.getResponse().getHeader("Location"));
        assertEquals(FRONTEND + "/installed?error=RATE_LIMITED", limited.getResponse().getHeader("Location"));
        assertEquals(FRONTEND + "/installed?error=UNAUTHORIZED", declined.getResponse().getHeader("Location"));
        for (MvcResult r : new MvcResult[] {unauthorized, limited, declined}) {
            assertEquals(null, setCookie(r, InstallationsController.USER_SESSION_COOKIE));
            assertTrue(setCookie(r, OAuthController.STATE_COOKIE).contains("Max-Age=0"));
        }
        assertEquals(0, snapshots.size());
        assertNoSecretsLogged(unauthorized, limited, declined);
    }

    @Test
    void theRepoListCallbackStillChecksTheNonceCookieBeforeGoingToGitHub() throws Exception {
        MvcResult wrongNonce = callback(listState(0), "someone-elses-nonce", SettingsAuthTestSupport.CODE);

        assertEquals(400, wrongNonce.getResponse().getStatus());
        verify(oauth, never()).exchange(anyString());
        verify(users, never()).listInstallations(anyString());
    }

    @Test
    void missingCredentialsFailTheCallbackWithAFlatError() throws Exception {
        MockMvc unconfigured = mvcFor(SettingsAuthTestSupport.missingCredentials());

        unconfigured.perform(get("/auth/github/callback").param("state", validState(0)).param("code", "c")
                        .cookie(new Cookie(OAuthController.STATE_COOKIE, NONCE)))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value("INTERNAL_ERROR"))
                .andExpect(jsonPath("$.message").value("GitHub sign-in is not configured."));
        verify(oauth, never()).exchange(anyString());
    }
}
