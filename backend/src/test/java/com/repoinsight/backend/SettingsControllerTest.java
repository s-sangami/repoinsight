package com.repoinsight.backend;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import jakarta.servlet.http.Cookie;

class SettingsControllerTest {

    private static final String ORIGIN = "http://localhost:5173";
    private static final Instant UPDATED = Instant.parse("2026-06-01T12:00:00Z");

    private final AuthTokens tokens = new AuthTokens(SettingsAuthTestSupport.credentials());
    private RepoSettingsService store;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        store = mock(RepoSettingsService.class);
        when(store.get(any())).thenReturn(new RepoSettingsService.StoredSettings(RepoSettings.DEFAULTS, null, false));
        when(store.save(any(), any())).thenAnswer(inv ->
                new RepoSettingsService.StoredSettings(inv.getArgument(1), UPDATED, true));
        mvc = mvcWith(tokens, new FixedWindowLimiter(60), new FixedWindowLimiter(10));
    }

    private MockMvc mvcWith(AuthTokens auth, FixedWindowLimiter reads, FixedWindowLimiter writes) {
        return MockMvcBuilders
                .standaloneSetup(new SettingsController(auth, store, new String[] {ORIGIN}, reads, writes))
                .setControllerAdvice(new ApiExceptionHandler(), new AnalyzeApiExceptionHandler())
                .build();
    }

    private Cookie session(String repo, boolean admin) {
        return new Cookie(SettingsController.SESSION_COOKIE,
                tokens.signSession(repo, admin, Instant.now().plusSeconds(600)));
    }

    private static MockHttpServletRequestBuilder save(String body, Cookie cookie) {
        MockHttpServletRequestBuilder req = post("/api/settings/a/b")
                .contentType(MediaType.APPLICATION_JSON).header("Origin", ORIGIN).content(body);
        return cookie == null ? req : req.cookie(cookie);
    }

    // ---- reading

    @Test
    void anUnsavedRepoReturnsTheDefaultsWithSavedFalse() throws Exception {
        mvc.perform(get("/api/settings/a/b").cookie(session("a/b", true)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.highThreshold").value(65))
                .andExpect(jsonPath("$.mutedFiles").isEmpty())
                .andExpect(jsonPath("$.saved").value(false))
                .andExpect(jsonPath("$.updatedAt").isEmpty())
                .andExpect(jsonPath("$.canEdit").value(true));
    }

    @Test
    void aReaderCanGetButIsToldItCannotEdit() throws Exception {
        when(store.get("a/b")).thenReturn(new RepoSettingsService.StoredSettings(
                new RepoSettings(80, Set.of("z.py", "a.py")), UPDATED, true));

        mvc.perform(get("/api/settings/a/b").cookie(session("a/b", false)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.highThreshold").value(80))
                .andExpect(jsonPath("$.mutedFiles[0]").value("a.py"))
                .andExpect(jsonPath("$.mutedFiles[1]").value("z.py"))
                .andExpect(jsonPath("$.updatedAt").value("2026-06-01T12:00:00Z"))
                .andExpect(jsonPath("$.saved").value(true))
                .andExpect(jsonPath("$.canEdit").value(false));
    }

    @Test
    void getWithoutASessionIsUnauthorized() throws Exception {
        mvc.perform(get("/api/settings/a/b"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"))
                .andExpect(jsonPath("$.error").doesNotExist());
    }

    @Test
    void anExpiredOrForgedSessionIsUnauthorized() throws Exception {
        Cookie expired = new Cookie(SettingsController.SESSION_COOKIE,
                tokens.signSession("a/b", true, Instant.now().minusSeconds(5)));
        mvc.perform(get("/api/settings/a/b").cookie(expired))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));

        mvc.perform(get("/api/settings/a/b").cookie(new Cookie(SettingsController.SESSION_COOKIE, "a1.Zm9v.1.9999999999.abc")))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void aSessionForAnotherRepoIsForbidden() throws Exception {
        mvc.perform(get("/api/settings/a/b").cookie(session("c/d", true)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
    }

    @Test
    void theRepoInTheUrlIsMatchedCaseInsensitively() throws Exception {
        mvc.perform(get("/api/settings/A/B").cookie(session("a/b", false))).andExpect(status().isOk());
    }

    @Test
    void anInvalidRepoInTheUrlIsABadParameter() throws Exception {
        mvc.perform(get("/api/settings/-bad/b").cookie(session("a/b", true)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("BAD_PARAMETER"));
    }

    // ---- writing

    @Test
    void anAdminCanSaveAndGetsTheStoredRecordBack() throws Exception {
        mvc.perform(save("{\"highThreshold\":80,\"mutedFiles\":[\"src/x.py\"]}", session("a/b", true)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.highThreshold").value(80))
                .andExpect(jsonPath("$.mutedFiles[0]").value("src/x.py"))
                .andExpect(jsonPath("$.saved").value(true))
                .andExpect(jsonPath("$.canEdit").value(true))
                .andExpect(jsonPath("$.updatedAt").value("2026-06-01T12:00:00Z"));

        verify(store).save(eq("a/b"), eq(new RepoSettings(80, Set.of("src/x.py"))));
    }

    @Test
    void aNonAdminCannotSave() throws Exception {
        mvc.perform(save("{\"highThreshold\":80}", session("a/b", false)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"))
                .andExpect(jsonPath("$.message").value("Only a repository admin can change the settings."));

        verify(store, never()).save(any(), any());
    }

    @Test
    void savingWithoutASessionIsUnauthorized() throws Exception {
        mvc.perform(save("{}", null))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
        verify(store, never()).save(any(), any());
    }

    @Test
    void aWriteFromAnotherOriginOrWithoutOneIsForbidden() throws Exception {
        mvc.perform(post("/api/settings/a/b").contentType(MediaType.APPLICATION_JSON).content("{}")
                        .header("Origin", "https://evil.example.com").cookie(session("a/b", true)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        mvc.perform(post("/api/settings/a/b").contentType(MediaType.APPLICATION_JSON).content("{}")
                        .cookie(session("a/b", true)))
                .andExpect(status().isForbidden());
        verify(store, never()).save(any(), any());
    }

    @Test
    void invalidInputIsABadParameterWithTheFlatBody() throws Exception {
        for (String body : new String[] {"{\"highThreshold\":40}", "{\"highThreshold\":65.5}",
                "{\"mutedFiles\":[\"src/*.py\"]}", "{\"mutedFiles\":[\"../x\"]}", "{\"nope\":1}", "[1]"}) {
            mvc.perform(save(body, session("a/b", true)))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("BAD_PARAMETER"))
                    .andExpect(jsonPath("$.message").exists())
                    .andExpect(jsonPath("$.error").doesNotExist());
        }
        mvc.perform(save("{not json", session("a/b", true)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("BAD_PARAMETER"));
        verify(store, never()).save(any(), any());
    }

    @Test
    void aNonJsonWriteIsRejected() throws Exception {
        mvc.perform(post("/api/settings/a/b").contentType(MediaType.TEXT_PLAIN).content("x")
                        .header("Origin", ORIGIN).cookie(session("a/b", true)))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.code").value("BAD_PARAMETER"));
    }

    @Test
    void aStorageFailureIsSettingsSaveFailed() throws Exception {
        when(store.save(any(), any())).thenThrow(
                new AnalysisException(ErrorCode.SETTINGS_SAVE_FAILED, "The settings could not be saved."));

        mvc.perform(save("{}", session("a/b", true)))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value("SETTINGS_SAVE_FAILED"));
    }

    // ---- limits and configuration

    @Test
    void writesAreRateLimitedPerRepo() throws Exception {
        MockMvc limited = mvcWith(tokens, new FixedWindowLimiter(60), new FixedWindowLimiter(2));
        for (int i = 0; i < 2; i++) {
            limited.perform(save("{}", session("a/b", true))).andExpect(status().isOk());
        }

        limited.perform(save("{}", session("a/b", true)))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("RATE_LIMITED"))
                .andExpect(jsonPath("$.retryAfterSeconds").isNumber())
                .andExpect(header().exists("Retry-After"));
    }

    @Test
    void readsAreRateLimitedToo() throws Exception {
        MockMvc limited = mvcWith(tokens, new FixedWindowLimiter(1), new FixedWindowLimiter(10));
        limited.perform(get("/api/settings/a/b").cookie(session("a/b", true))).andExpect(status().isOk());

        limited.perform(get("/api/settings/a/b").cookie(session("a/b", true)))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("RATE_LIMITED"));
    }

    @Test
    void unauthenticatedRequestsDoNotUseUpTheRepoLimit() throws Exception {
        MockMvc limited = mvcWith(tokens, new FixedWindowLimiter(1), new FixedWindowLimiter(1));
        for (int i = 0; i < 5; i++) {
            limited.perform(get("/api/settings/a/b")).andExpect(status().isUnauthorized());
        }
        limited.perform(get("/api/settings/a/b").cookie(session("a/b", true))).andExpect(status().isOk());
    }

    @Test
    void missingOAuthCredentialsFailTheFirstUseWithAFlatError() throws Exception {
        AuthTokens unconfigured = new AuthTokens(SettingsAuthTestSupport.missingCredentials());
        MockMvc noCredentials = mvcWith(unconfigured, new FixedWindowLimiter(60), new FixedWindowLimiter(10));

        noCredentials.perform(get("/api/settings/a/b").cookie(session("a/b", true)))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value("INTERNAL_ERROR"))
                .andExpect(jsonPath("$.message").value("GitHub sign-in is not configured."));
    }
}
