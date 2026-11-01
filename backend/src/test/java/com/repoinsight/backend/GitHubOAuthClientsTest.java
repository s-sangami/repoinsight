package com.repoinsight.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

/** The code exchange and the user's repo permissions, against a stubbed GitHub. */
class GitHubOAuthClientsTest {

    private static final String TOKEN_URL = "https://github.com/login/oauth/access_token";
    private static final String REPO_URL = "https://api.github.com/repos/a/b";
    private static final RepoUrl REPO = new RepoUrl("a", "b");

    private static MockRestServiceServer bind(RestClient.Builder builder) {
        return MockRestServiceServer.bindTo(builder).build();
    }

    // ---- OAuth code exchange

    @Test
    void exchangePostsTheCodeSecretAndCallbackAndReturnsTheToken() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = bind(builder);
        server.expect(requestTo(TOKEN_URL))
                .andExpect(method(HttpMethod.POST))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_FORM_URLENCODED))
                .andExpect(content().string(org.hamcrest.Matchers.allOf(
                        org.hamcrest.Matchers.containsString("client_id=" + SettingsAuthTestSupport.CLIENT_ID),
                        org.hamcrest.Matchers.containsString("client_secret=" + SettingsAuthTestSupport.CLIENT_SECRET),
                        org.hamcrest.Matchers.containsString("code=" + SettingsAuthTestSupport.CODE),
                        org.hamcrest.Matchers.containsString("redirect_uri="))))
                .andRespond(withSuccess("{\"access_token\":\"" + SettingsAuthTestSupport.USER_TOKEN
                        + "\",\"expires_in\":28800,\"token_type\":\"bearer\",\"scope\":\"\"}", MediaType.APPLICATION_JSON));

        GitHubOAuthClient.UserToken token = new GitHubOAuthClient(SettingsAuthTestSupport.credentials(), builder)
                .exchange(SettingsAuthTestSupport.CODE);

        assertEquals(SettingsAuthTestSupport.USER_TOKEN, token.value());
        assertEquals(28800L, token.expiresInSeconds());
        assertFalse(token.toString().contains(SettingsAuthTestSupport.USER_TOKEN));
        server.verify();
    }

    @Test
    void aTokenWithoutExpiryIsAccepted() {
        RestClient.Builder builder = RestClient.builder();
        bind(builder).expect(requestTo(TOKEN_URL)).andRespond(withSuccess(
                "{\"access_token\":\"" + SettingsAuthTestSupport.USER_TOKEN + "\"}", MediaType.APPLICATION_JSON));

        GitHubOAuthClient.UserToken token = new GitHubOAuthClient(SettingsAuthTestSupport.credentials(), builder)
                .exchange(SettingsAuthTestSupport.CODE);

        assertNull(token.expiresInSeconds());
    }

    @Test
    void aBadOrReusedCodeIsUnauthorizedAndTheMessageHoldsNoSecret() {
        RestClient.Builder builder = RestClient.builder();
        bind(builder).expect(requestTo(TOKEN_URL)).andRespond(withSuccess(
                "{\"error\":\"bad_verification_code\",\"error_description\":\"The code passed is incorrect or expired.\"}",
                MediaType.APPLICATION_JSON));

        AnalysisException e = assertThrows(AnalysisException.class,
                () -> new GitHubOAuthClient(SettingsAuthTestSupport.credentials(), builder)
                        .exchange(SettingsAuthTestSupport.CODE));

        assertEquals(ErrorCode.UNAUTHORIZED, e.code());
        assertEquals("GitHub sign-in failed.", e.getMessage());
        assertFalse(e.getMessage().contains(SettingsAuthTestSupport.CODE));
    }

    @Test
    void anExpiredOnArrivalTokenAndGitHubErrorsAreRejected() {
        RestClient.Builder zero = RestClient.builder();
        bind(zero).expect(requestTo(TOKEN_URL)).andRespond(withSuccess(
                "{\"access_token\":\"x\",\"expires_in\":0}", MediaType.APPLICATION_JSON));
        assertEquals(ErrorCode.UNAUTHORIZED, assertThrows(AnalysisException.class,
                () -> new GitHubOAuthClient(SettingsAuthTestSupport.credentials(), zero).exchange("c")).code());

        RestClient.Builder down = RestClient.builder();
        bind(down).expect(requestTo(TOKEN_URL)).andRespond(withStatus(HttpStatus.BAD_GATEWAY));
        AnalysisException e = assertThrows(AnalysisException.class,
                () -> new GitHubOAuthClient(SettingsAuthTestSupport.credentials(), down).exchange("c"));
        assertEquals(ErrorCode.INTERNAL_ERROR, e.code());
        assertEquals("GitHub API error: HTTP 502.", e.getMessage());
    }

    @Test
    void missingCredentialsFailBeforeAnyRequest() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = bind(builder); // no expectation: any request would fail the test

        AnalysisException e = assertThrows(AnalysisException.class,
                () -> new GitHubOAuthClient(SettingsAuthTestSupport.missingCredentials(), builder).exchange("c"));

        assertEquals(ErrorCode.INTERNAL_ERROR, e.code());
        assertEquals("GitHub sign-in is not configured.", e.getMessage());
        server.verify();
    }

    // ---- the user's permissions

    private static GitHubUserClient.RepoAccess access(String json) {
        RestClient.Builder builder = RestClient.builder();
        bind(builder).expect(requestTo(REPO_URL))
                .andExpect(header("Authorization", "Bearer " + SettingsAuthTestSupport.USER_TOKEN))
                .andRespond(withSuccess(json, MediaType.APPLICATION_JSON));
        return new GitHubUserClient(builder).repoAccess(SettingsAuthTestSupport.USER_TOKEN, REPO);
    }

    @Test
    void anAdminIsReadAndAdmin() {
        GitHubUserClient.RepoAccess a = access(
                "{\"id\":1,\"permissions\":{\"admin\":true,\"maintain\":true,\"push\":true,\"triage\":true,\"pull\":true}}");
        assertTrue(a.admin());
        assertTrue(a.read());
    }

    @Test
    void aReaderIsReadButNotAdmin() {
        GitHubUserClient.RepoAccess a = access(
                "{\"permissions\":{\"admin\":false,\"maintain\":false,\"push\":false,\"triage\":false,\"pull\":true}}");
        assertFalse(a.admin());
        assertTrue(a.read());
    }

    @Test
    void noPermissionsMeansNoAccess() {
        GitHubUserClient.RepoAccess a = access("{\"id\":1}");
        assertFalse(a.read());
        assertFalse(a.admin());
    }

    @Test
    void githubErrorsMapToTheFlatCodes() {
        assertEquals(ErrorCode.UNAUTHORIZED, failure(HttpStatus.UNAUTHORIZED).code());
        assertEquals(ErrorCode.REPO_NOT_FOUND, failure(HttpStatus.NOT_FOUND).code());
        assertEquals(ErrorCode.FORBIDDEN, failure(HttpStatus.FORBIDDEN).code());
        AnalysisException other = failure(HttpStatus.BAD_GATEWAY);
        assertEquals(ErrorCode.INTERNAL_ERROR, other.code());
        assertFalse(other.getMessage().contains(SettingsAuthTestSupport.USER_TOKEN));
    }

    private static AnalysisException failure(HttpStatus status) {
        RestClient.Builder builder = RestClient.builder();
        bind(builder).expect(requestTo(REPO_URL)).andRespond(withStatus(status));
        return assertThrows(AnalysisException.class,
                () -> new GitHubUserClient(builder).repoAccess(SettingsAuthTestSupport.USER_TOKEN, REPO));
    }

    @Test
    void aRateLimitBecomesARateLimitException() {
        RestClient.Builder builder = RestClient.builder();
        bind(builder).expect(requestTo(REPO_URL))
                .andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS).header("Retry-After", "30"));

        RuntimeException e = assertThrows(RuntimeException.class,
                () -> new GitHubUserClient(builder).repoAccess(SettingsAuthTestSupport.USER_TOKEN, REPO));

        assertInstanceOf(GitHubRateLimitException.class, e);
    }
}
