package com.repoinsight.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.ExpectedCount;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class GitHubInstallationClientTest {

    private static final String API = "https://api.github.com/repos/a/b";
    private static final RepoUrl REPO = new RepoUrl("a", "b");

    private GitHubAppAuth auth;
    private MockRestServiceServer server;
    private GitHubInstallationClient client;

    @BeforeEach
    void setUp() {
        auth = mock(GitHubAppAuth.class);
        when(auth.installationToken(5)).thenReturn("tok1");
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        client = new GitHubInstallationClient(auth, builder);
    }

    private static String files(int n, int offset) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < n; i++) {
            sb.append(i == 0 ? "" : ",").append("{\"filename\":\"f").append(offset + i).append(".py\",\"status\":\"modified\",\"sha\":\"x\"}");
        }
        return sb.append("]").toString();
    }

    @Test
    void listsEveryPageOfPrFilesWithTheInstallationToken() {
        server.expect(requestTo(API + "/pulls/7/files?per_page=100&page=1"))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header("Authorization", "Bearer tok1"))
                .andRespond(withSuccess(files(100, 0), MediaType.APPLICATION_JSON));
        server.expect(requestTo(API + "/pulls/7/files?per_page=100&page=2"))
                .andRespond(withSuccess(files(1, 100), MediaType.APPLICATION_JSON));

        List<GitHubInstallationClient.PrFile> all = client.pullRequestFiles(5, REPO, 7);

        assertEquals(101, all.size());
        assertEquals("f100.py", all.get(100).filename());
        server.verify();
    }

    @Test
    void findsOnlyABotCommentCarryingTheMarker() {
        String marker = ReviewMarkdown.MARKER;
        server.expect(requestTo(API + "/issues/7/comments?per_page=100&page=1"))
                .andRespond(withSuccess("[{\"id\":1,\"body\":\"" + marker + " pasted\",\"user\":{\"type\":\"User\"}},"
                        + "{\"id\":2,\"body\":\"hello\",\"user\":{\"type\":\"Bot\"}},"
                        + "{\"id\":3,\"body\":\"" + marker + " mine\",\"user\":{\"type\":\"Bot\"}}]",
                        MediaType.APPLICATION_JSON));

        Optional<GitHubInstallationClient.IssueComment> found = client.findComment(5, REPO, 7, marker);

        assertEquals(3, found.orElseThrow().id());
    }

    @Test
    void findCommentIsEmptyWhenThereIsNone() {
        server.expect(requestTo(API + "/issues/7/comments?per_page=100&page=1"))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));

        assertTrue(client.findComment(5, REPO, 7, ReviewMarkdown.MARKER).isEmpty());
    }

    @Test
    void createsAndUpdatesCommentsWithTheBody() {
        server.expect(requestTo(API + "/issues/7/comments"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.body").value("hi"))
                .andRespond(withStatus(HttpStatus.CREATED));
        server.expect(requestTo(API + "/issues/comments/42"))
                .andExpect(method(HttpMethod.PATCH))
                .andExpect(jsonPath("$.body").value("hello"))
                .andRespond(withSuccess());

        client.createComment(5, REPO, 7, "hi");
        client.updateComment(5, REPO, 42, "hello");

        server.verify();
    }

    @Test
    void comparesTwoCommitsAndReturnsTheStatus() {
        server.expect(requestTo(API + "/compare/1234567...abcdef1?per_page=1"))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header("Authorization", "Bearer tok1"))
                .andRespond(withSuccess("{\"status\":\"behind\",\"ahead_by\":0,\"commits\":[]}",
                        MediaType.APPLICATION_JSON));

        assertEquals("behind", client.compareStatus(5, REPO, "1234567", "abcdef1"));
        server.verify();
    }

    @Test
    void createsACompletedCheckRun() {
        server.expect(requestTo(API + "/check-runs"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.name").value("RepoInsight risk check"))
                .andExpect(jsonPath("$.head_sha").value("abc"))
                .andExpect(jsonPath("$.status").value("completed"))
                .andExpect(jsonPath("$.conclusion").value("failure"))
                .andExpect(jsonPath("$.output.title").value("t"))
                .andExpect(jsonPath("$.output.summary").value("s"))
                .andRespond(withStatus(HttpStatus.CREATED));

        client.createCheckRun(5, REPO, "abc", "RepoInsight risk check", "failure", "t", "s");

        server.verify();
    }

    @Test
    void aRejectedTokenIsDroppedAndTheCallRetriedOnce() {
        when(auth.installationToken(5)).thenReturn("stale", "fresh");
        server.expect(ExpectedCount.once(), requestTo(API + "/issues/7/comments"))
                .andExpect(header("Authorization", "Bearer stale"))
                .andRespond(withStatus(HttpStatus.UNAUTHORIZED));
        server.expect(ExpectedCount.once(), requestTo(API + "/issues/7/comments"))
                .andExpect(header("Authorization", "Bearer fresh"))
                .andRespond(withStatus(HttpStatus.CREATED));

        client.createComment(5, REPO, 7, "hi");

        verify(auth).invalidate(5);
        verify(auth, times(2)).installationToken(5);
        server.verify();
    }

    @Test
    void aSecond401IsAnAuthenticationFailure() {
        server.expect(ExpectedCount.times(2), requestTo(API + "/issues/7/comments"))
                .andRespond(withStatus(HttpStatus.UNAUTHORIZED));

        AnalysisException e = assertThrows(AnalysisException.class, () -> client.createComment(5, REPO, 7, "hi"));

        assertEquals(ErrorCode.INTERNAL_ERROR, e.code());
        assertEquals("GitHub App authentication failed.", e.getMessage());
    }

    @Test
    void errorsAreMappedToTheFlatCodes() {
        server.expect(requestTo(API + "/pulls/7/files?per_page=100&page=1")).andRespond(withStatus(HttpStatus.NOT_FOUND));
        AnalysisException notFound = assertThrows(AnalysisException.class, () -> client.pullRequestFiles(5, REPO, 7));
        assertEquals(ErrorCode.REPO_NOT_FOUND, notFound.code());

        server.reset();
        server.expect(requestTo(API + "/check-runs")).andRespond(withStatus(HttpStatus.FORBIDDEN));
        AnalysisException forbidden = assertThrows(AnalysisException.class,
                () -> client.createCheckRun(5, REPO, "abc", "n", "success", "t", "s"));
        assertEquals(ErrorCode.INTERNAL_ERROR, forbidden.code());

        server.reset();
        server.expect(requestTo(API + "/issues/7/comments")).andRespond(withStatus(HttpStatus.BAD_GATEWAY));
        AnalysisException other = assertThrows(AnalysisException.class, () -> client.createComment(5, REPO, 7, "x"));
        assertEquals("GitHub API error: HTTP 502.", other.getMessage());
    }

    @Test
    void aRateLimitBecomesARateLimitException() {
        server.expect(requestTo(API + "/issues/7/comments")).andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS)
                .header("Retry-After", "30"));

        RuntimeException e = assertThrows(RuntimeException.class, () -> client.createComment(5, REPO, 7, "x"));

        assertInstanceOf(GitHubRateLimitException.class, e);
    }
}
