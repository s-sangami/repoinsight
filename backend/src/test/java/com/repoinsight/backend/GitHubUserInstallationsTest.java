package com.repoinsight.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

/** Listing the user's installations and their repositories, against a stubbed GitHub. */
class GitHubUserInstallationsTest {

    private static final String INSTALLATIONS = "https://api.github.com/user/installations?per_page=100&page=1";
    private static final String TOKEN = SettingsAuthTestSupport.USER_TOKEN;

    private final RestClient.Builder builder = RestClient.builder();
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    private final GitHubUserClient client = new GitHubUserClient(builder);

    private static String repos(String prefix, int from, int to, int total) {
        String items = IntStream.range(from, to)
                .mapToObj(i -> "{\"id\":" + i + ",\"full_name\":\"" + prefix + "/r" + i + "\",\"private\":true}")
                .collect(Collectors.joining(","));
        return "{\"total_count\":" + total + ",\"repository_selection\":\"all\",\"repositories\":[" + items + "]}";
    }

    private static String reposUrl(long installation, int page) {
        return "https://api.github.com/user/installations/" + installation + "/repositories?per_page=100&page=" + page;
    }

    private void expectInstallations(String json) {
        server.expect(requestTo(INSTALLATIONS))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header("Authorization", "Bearer " + TOKEN))
                .andRespond(withSuccess(json, MediaType.APPLICATION_JSON));
    }

    private void expectRepos(long installation, int page, String json) {
        server.expect(requestTo(reposUrl(installation, page)))
                .andExpect(header("Authorization", "Bearer " + TOKEN))
                .andRespond(withSuccess(json, MediaType.APPLICATION_JSON));
    }

    private static String installations(int count) {
        String items = IntStream.rangeClosed(1, count)
                .mapToObj(i -> "{\"id\":" + i + ",\"account\":{\"login\":\"acct" + i + "\",\"type\":\"User\"},\"app_id\":9}")
                .collect(Collectors.joining(","));
        return "{\"total_count\":" + count + ",\"installations\":[" + items + "]}";
    }

    @Test
    void listsEachInstallationWithItsRepositoriesUsingTheUsersToken() {
        expectInstallations("{\"total_count\":2,\"installations\":["
                + "{\"id\":123,\"account\":{\"login\":\"s-sangami\"}},{\"id\":456,\"account\":{\"login\":\"an-org\"}}]}");
        expectRepos(123, 1, "{\"total_count\":1,\"repositories\":[{\"full_name\":\"s-sangami/repoinsight\"}]}");
        expectRepos(456, 1, "{\"total_count\":2,\"repositories\":[{\"full_name\":\"an-org/a\"},{\"full_name\":\"an-org/b\"}]}");

        GitHubUserClient.InstallationList list = client.listInstallations(TOKEN);

        assertEquals(List.of(
                new GitHubUserClient.Installation(123, "s-sangami", List.of("s-sangami/repoinsight")),
                new GitHubUserClient.Installation(456, "an-org", List.of("an-org/a", "an-org/b"))), list.installations());
        assertFalse(list.truncated());
        server.verify();
    }

    @Test
    void noInstallationsIsAnEmptyListAndNoFurtherCalls() {
        expectInstallations("{\"total_count\":0,\"installations\":[]}");

        GitHubUserClient.InstallationList list = client.listInstallations(TOKEN);

        assertTrue(list.installations().isEmpty());
        assertFalse(list.truncated());
        server.verify();
    }

    @Test
    void anInstallationWithNoRepositoriesIsStillListed() {
        expectInstallations("{\"installations\":[{\"id\":5,\"account\":{\"login\":\"empty\"}}]}");
        expectRepos(5, 1, "{\"total_count\":0,\"repositories\":[]}");

        GitHubUserClient.InstallationList list = client.listInstallations(TOKEN);

        assertEquals(List.of(new GitHubUserClient.Installation(5, "empty", List.of())), list.installations());
        assertFalse(list.truncated());
    }

    @Test
    void repositoriesArePagedUntilAShortPage() {
        expectInstallations("{\"installations\":[{\"id\":7,\"account\":{\"login\":\"big\"}}]}");
        expectRepos(7, 1, repos("big", 0, 100, 150));
        expectRepos(7, 2, repos("big", 100, 150, 150));

        GitHubUserClient.InstallationList list = client.listInstallations(TOKEN);

        assertEquals(150, list.installations().get(0).repositories().size());
        assertEquals("big/r149", list.installations().get(0).repositories().get(149));
        assertFalse(list.truncated());
        server.verify();
    }

    @Test
    void exactlyTheLastAllowedPageFullIsNotTruncatedWhenGitHubSaysThereIsNothingMore() {
        expectInstallations("{\"installations\":[{\"id\":7,\"account\":{\"login\":\"big\"}}]}");
        for (int page = 1; page <= GitHubUserClient.MAX_REPOSITORY_PAGES; page++) {
            expectRepos(7, page, repos("big", (page - 1) * 100, page * 100, 500));
        }

        GitHubUserClient.InstallationList list = client.listInstallations(TOKEN);

        assertEquals(500, list.installations().get(0).repositories().size());
        assertFalse(list.truncated());
        server.verify();
    }

    @Test
    void thePageCapStopsPagingAndMarksTheListTruncated() {
        expectInstallations("{\"installations\":[{\"id\":7,\"account\":{\"login\":\"huge\"}}]}");
        for (int page = 1; page <= GitHubUserClient.MAX_REPOSITORY_PAGES; page++) {
            expectRepos(7, page, repos("huge", (page - 1) * 100, page * 100, 900));
        }
        // no sixth page is expected: a request for it would fail the test

        GitHubUserClient.InstallationList list = client.listInstallations(TOKEN);

        assertEquals(500, list.installations().get(0).repositories().size());
        assertTrue(list.truncated());
        server.verify();
    }

    @Test
    void theInstallationCapKeepsTheFirstOnesAndMarksTheListTruncated() {
        expectInstallations(installations(GitHubUserClient.MAX_INSTALLATIONS + 5));
        for (int id = 1; id <= GitHubUserClient.MAX_INSTALLATIONS; id++) {
            expectRepos(id, 1, "{\"total_count\":0,\"repositories\":[]}");
        }

        GitHubUserClient.InstallationList list = client.listInstallations(TOKEN);

        assertEquals(GitHubUserClient.MAX_INSTALLATIONS, list.installations().size());
        assertEquals("acct1", list.installations().get(0).account());
        assertTrue(list.truncated());
        server.verify();
    }

    @Test
    void theTotalRepositoryCapLeavesLaterInstallationsListedButEmptyAndTruncated() {
        expectInstallations("{\"installations\":[{\"id\":1,\"account\":{\"login\":\"a\"}},"
                + "{\"id\":2,\"account\":{\"login\":\"b\"}},{\"id\":3,\"account\":{\"login\":\"c\"}}]}");
        // 5 full pages = 500 repositories for each of the first two installations: 1000 in all
        for (long id = 1; id <= 2; id++) {
            for (int page = 1; page <= GitHubUserClient.MAX_REPOSITORY_PAGES; page++) {
                expectRepos(id, page, repos("o" + id, (page - 1) * 100, page * 100, 500));
            }
        }
        // installation 3 gets no request at all: there is no room left

        GitHubUserClient.InstallationList list = client.listInstallations(TOKEN);

        assertEquals(GitHubUserClient.MAX_TOTAL_REPOSITORIES,
                list.installations().stream().mapToInt(i -> i.repositories().size()).sum());
        assertEquals(List.of(), list.installations().get(2).repositories());
        assertEquals("c", list.installations().get(2).account());
        assertTrue(list.truncated());
        server.verify();
    }

    @Test
    void theTotalCapCutsAnInstallationInTheMiddleOfAPage() {
        expectInstallations("{\"installations\":[{\"id\":1,\"account\":{\"login\":\"a\"}},"
                + "{\"id\":2,\"account\":{\"login\":\"b\"}},{\"id\":3,\"account\":{\"login\":\"c\"}}]}");
        for (int page = 1; page <= 4; page++) {
            expectRepos(1, page, repos("a", (page - 1) * 100, page * 100, 460));
        }
        expectRepos(1, 5, repos("a", 400, 460, 460));                 // 460 in all: a short fifth page
        for (int page = 1; page <= GitHubUserClient.MAX_REPOSITORY_PAGES; page++) {
            expectRepos(2, page, repos("b", (page - 1) * 100, page * 100, 500));
        }
        expectRepos(3, 1, repos("c", 0, 100, 100));                   // room for only 40 of these 100

        GitHubUserClient.InstallationList list = client.listInstallations(TOKEN);

        assertEquals(460, list.installations().get(0).repositories().size());
        assertEquals(500, list.installations().get(1).repositories().size());
        assertEquals(40, list.installations().get(2).repositories().size());
        assertEquals("c/r39", list.installations().get(2).repositories().get(39));
        assertTrue(list.truncated());
        server.verify();
    }

    @Test
    void malformedEntriesAreSkippedWithoutFailingTheList() {
        expectInstallations("{\"installations\":[null,{\"id\":0,\"account\":{\"login\":\"zero\"}},"
                + "{\"id\":2},{\"id\":3,\"account\":{\"login\":\" \"}},{\"id\":4,\"account\":{\"login\":\"ok\"}}]}");
        expectRepos(4, 1, "{\"total_count\":2,\"repositories\":[null,{\"id\":1},{\"full_name\":\"ok/x\"}]}");

        GitHubUserClient.InstallationList list = client.listInstallations(TOKEN);

        assertEquals(List.of(new GitHubUserClient.Installation(4, "ok", List.of("ok/x"))), list.installations());
        server.verify();
    }

    @Test
    void anEmptyBodyIsAnEmptyList() {
        expectInstallations("{}");

        assertTrue(client.listInstallations(TOKEN).installations().isEmpty());
    }

    // ---- failures

    private AnalysisException failureOnInstallations(HttpStatus status) {
        server.expect(requestTo(INSTALLATIONS)).andRespond(withStatus(status));
        return assertThrows(AnalysisException.class, () -> client.listInstallations(TOKEN));
    }

    @Test
    void githubErrorsOnTheInstallationListMapToTheFlatCodes() {
        assertEquals(ErrorCode.UNAUTHORIZED, failureOnInstallations(HttpStatus.UNAUTHORIZED).code());
    }

    @Test
    void aForbiddenAnswerSaysNothingAboutARepository() {
        AnalysisException e = failureOnInstallations(HttpStatus.FORBIDDEN);

        assertEquals(ErrorCode.FORBIDDEN, e.code());
        assertEquals("GitHub did not allow listing your installations.", e.getMessage());
    }

    @Test
    void otherGitHubErrorsAreInternalAndHoldNoToken() {
        AnalysisException e = failureOnInstallations(HttpStatus.BAD_GATEWAY);

        assertEquals(ErrorCode.INTERNAL_ERROR, e.code());
        assertEquals("GitHub API error: HTTP 502.", e.getMessage());
        assertFalse(e.getMessage().contains(TOKEN));
    }

    @Test
    void aFailureOnOneInstallationsRepositoriesFailsTheWholeList() {
        expectInstallations("{\"installations\":[{\"id\":1,\"account\":{\"login\":\"a\"}},"
                + "{\"id\":2,\"account\":{\"login\":\"b\"}}]}");
        expectRepos(1, 1, "{\"total_count\":1,\"repositories\":[{\"full_name\":\"a/x\"}]}");
        server.expect(requestTo(reposUrl(2, 1))).andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR));

        AnalysisException e = assertThrows(AnalysisException.class, () -> client.listInstallations(TOKEN));

        assertEquals(ErrorCode.INTERNAL_ERROR, e.code());
        assertEquals("GitHub API error: HTTP 500.", e.getMessage());
    }

    @Test
    void aRateLimitAnywhereBecomesARateLimitException() {
        server.expect(requestTo(INSTALLATIONS))
                .andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS).header("Retry-After", "30"));

        RuntimeException e = assertThrows(RuntimeException.class, () -> client.listInstallations(TOKEN));

        assertInstanceOf(GitHubRateLimitException.class, e);
    }

    @Test
    void aRateLimitOnARepositoryPageBecomesARateLimitException() {
        expectInstallations("{\"installations\":[{\"id\":1,\"account\":{\"login\":\"a\"}}]}");
        server.expect(requestTo(reposUrl(1, 1)))
                .andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS).header("Retry-After", "30"));

        assertInstanceOf(GitHubRateLimitException.class,
                assertThrows(RuntimeException.class, () -> client.listInstallations(TOKEN)));
    }
}
