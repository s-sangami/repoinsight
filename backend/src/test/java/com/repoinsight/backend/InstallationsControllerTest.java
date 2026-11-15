package com.repoinsight.backend;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import jakarta.servlet.http.Cookie;

class InstallationsControllerTest {

    private static final Instant NOW = Instant.parse("2026-06-01T12:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final String SESSION_ID = "sess_ABC-123";

    private final AuthTokens tokens = new AuthTokens(SettingsAuthTestSupport.credentials(), CLOCK);
    private final InstallationSnapshotStore snapshots = new InstallationSnapshotStore(10, CLOCK);

    private MockMvc mvcWith(FixedWindowLimiter reads) {
        return MockMvcBuilders.standaloneSetup(new InstallationsController(tokens, snapshots, reads))
                .setControllerAdvice(new ApiExceptionHandler(), new AnalyzeApiExceptionHandler())
                .build();
    }

    private MockMvc mvc() {
        return mvcWith(new FixedWindowLimiter(60));
    }

    private Cookie session(String sessionId, Instant expires) {
        return new Cookie(InstallationsController.USER_SESSION_COOKIE, tokens.signUserSession(sessionId, expires));
    }

    private void store(boolean truncated) {
        snapshots.put(SESSION_ID, new GitHubUserClient.InstallationList(List.of(
                new GitHubUserClient.Installation(123, "s-sangami", List.of("s-sangami/repoinsight", "s-sangami/other")),
                new GitHubUserClient.Installation(456, "an-org", List.of())), truncated), NOW.plusSeconds(600));
    }

    @Test
    void returnsTheSnapshotInTheDocumentedShape() throws Exception {
        store(false);

        MvcResult r = mvc().perform(get("/api/installations").cookie(session(SESSION_ID, NOW.plusSeconds(600))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.installations.length()").value(2))
                .andExpect(jsonPath("$.installations[0].installationId").value(123))
                .andExpect(jsonPath("$.installations[0].account").value("s-sangami"))
                .andExpect(jsonPath("$.installations[0].repositories[0]").value("s-sangami/repoinsight"))
                .andExpect(jsonPath("$.installations[0].repositories[1]").value("s-sangami/other"))
                .andExpect(jsonPath("$.installations[1].installationId").value(456))
                .andExpect(jsonPath("$.installations[1].repositories.length()").value(0))
                .andExpect(jsonPath("$.truncated").doesNotExist())
                .andReturn();

        assertTrue(r.getResponse().getHeader("Cache-Control").contains("no-store"));
    }

    @Test
    void addsTruncatedTrueWhenACapCutTheListShort() throws Exception {
        store(true);

        mvc().perform(get("/api/installations").cookie(session(SESSION_ID, NOW.plusSeconds(600))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.truncated").value(true));
    }

    @Test
    void anEmptySnapshotIsAnEmptyList() throws Exception {
        snapshots.put(SESSION_ID, new GitHubUserClient.InstallationList(List.of(), false), NOW.plusSeconds(600));

        mvc().perform(get("/api/installations").cookie(session(SESSION_ID, NOW.plusSeconds(600))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.installations.length()").value(0));
    }

    private void assertUnauthorized(MockMvc mvc, jakarta.servlet.http.Cookie cookie) throws Exception {
        var request = get("/api/installations");
        if (cookie != null) {
            request = request.cookie(cookie);
        }
        mvc.perform(request)
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    }

    @Test
    void noCookieABlankCookieAndAForgedCookieAreUnauthorized() throws Exception {
        store(false);
        MockMvc mvc = mvc();

        assertUnauthorized(mvc, null);
        assertUnauthorized(mvc, new Cookie(InstallationsController.USER_SESSION_COOKIE, " "));
        assertUnauthorized(mvc, new Cookie(InstallationsController.USER_SESSION_COOKIE, "u1." + SESSION_ID + ".9999999999.forged"));
        assertUnauthorized(mvc, new Cookie(InstallationsController.USER_SESSION_COOKIE, "junk"));
    }

    @Test
    void aSettingsSessionCookieCannotOpenTheList() throws Exception {
        store(false);
        String settings = tokens.signSession("a/b", true, NOW.plusSeconds(600));

        assertUnauthorized(mvc(), new Cookie(InstallationsController.USER_SESSION_COOKIE, settings));
        // and the settings cookie name is not read at all by this endpoint
        assertUnauthorized(mvc(), new Cookie(SettingsController.SESSION_COOKIE, settings));
    }

    @Test
    void anExpiredUserSessionIsUnauthorized() throws Exception {
        store(false);
        Clock later = Clock.fixed(NOW.plusSeconds(700), ZoneOffset.UTC);
        InstallationsController controller = new InstallationsController(
                new AuthTokens(SettingsAuthTestSupport.credentials(), later),
                new InstallationSnapshotStore(10, later), new FixedWindowLimiter(60));
        MockMvc mvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new ApiExceptionHandler(), new AnalyzeApiExceptionHandler()).build();

        assertUnauthorized(mvc, session(SESSION_ID, NOW.plusSeconds(600)));
    }

    @Test
    void aValidSessionWhoseSnapshotIsGoneIsUnauthorizedSoTheDashboardSignsInAgain() throws Exception {
        // never stored, or evicted, or the server restarted
        assertUnauthorized(mvc(), session("some-other-id", NOW.plusSeconds(600)));

        InstallationSnapshotStore tiny = new InstallationSnapshotStore(1, CLOCK);
        tiny.put(SESSION_ID, new GitHubUserClient.InstallationList(List.of(), false), NOW.plusSeconds(100));
        tiny.put("newer", new GitHubUserClient.InstallationList(List.of(), false), NOW.plusSeconds(900)); // evicts the first
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new InstallationsController(tokens, tiny, new FixedWindowLimiter(60)))
                .setControllerAdvice(new ApiExceptionHandler(), new AnalyzeApiExceptionHandler()).build();
        assertUnauthorized(mvc, session(SESSION_ID, NOW.plusSeconds(600)));
    }

    @Test
    void oneSessionCannotReadAnotherSessionsSnapshot() throws Exception {
        store(false);

        assertUnauthorized(mvc(), session("another_session", NOW.plusSeconds(600)));
    }

    @Test
    void readsAreRateLimitedPerSession() throws Exception {
        store(false);
        snapshots.put("other_session", new GitHubUserClient.InstallationList(List.of(), false), NOW.plusSeconds(600));
        MockMvc mvc = mvcWith(new FixedWindowLimiter(2));
        Cookie mine = session(SESSION_ID, NOW.plusSeconds(600));

        mvc.perform(get("/api/installations").cookie(mine)).andExpect(status().isOk());
        mvc.perform(get("/api/installations").cookie(mine)).andExpect(status().isOk());
        mvc.perform(get("/api/installations").cookie(mine))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("RATE_LIMITED"));
        // another session has its own window
        mvc.perform(get("/api/installations").cookie(session("other_session", NOW.plusSeconds(600))))
                .andExpect(status().isOk());
    }

    @Test
    void unauthenticatedRequestsDoNotUseUpTheLimiter() throws Exception {
        store(false);
        MockMvc mvc = mvcWith(new FixedWindowLimiter(1));

        assertUnauthorized(mvc, null);
        assertUnauthorized(mvc, null);
        mvc.perform(get("/api/installations").cookie(session(SESSION_ID, NOW.plusSeconds(600))))
                .andExpect(status().isOk());
    }

    @Test
    void theResponseNeverContainsAnythingButNamesAndIds() throws Exception {
        store(false);

        String body = mvc().perform(get("/api/installations").cookie(session(SESSION_ID, NOW.plusSeconds(600))))
                .andReturn().getResponse().getContentAsString();

        assertFalse(body.contains(SettingsAuthTestSupport.USER_TOKEN));
        assertFalse(body.contains(SESSION_ID));
    }
}
