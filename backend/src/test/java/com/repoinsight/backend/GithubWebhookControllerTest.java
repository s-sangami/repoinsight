package com.repoinsight.backend;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import tools.jackson.databind.json.JsonMapper;

class GithubWebhookControllerTest {

    private static final String SECRET = "test-secret";
    private static final String PR_OPENED =
            "{\"action\":\"opened\",\"number\":7,\"repository\":{\"full_name\":\"a/b\"},"
                    + "\"pull_request\":{\"head\":{\"sha\":\"abc\"}},\"installation\":{\"id\":99}}";

    private static final PullRequestReview REVIEW =
            new PullRequestReview("a/b", 7, "0".repeat(40), 65, List.of(), List.of(), List.of());

    private AnalysisJobService jobs;
    private PullRequestReviewer reviewer;
    private ReviewCommentPoster commenter;
    private CheckRunPublisher checks;
    private InstallationHandler installations;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        jobs = mock(AnalysisJobService.class);
        runTasksInline();
        reviewer = mock(PullRequestReviewer.class);
        when(reviewer.review(any())).thenReturn(REVIEW);
        commenter = mock(ReviewCommentPoster.class);
        checks = mock(CheckRunPublisher.class);
        installations = mock(InstallationHandler.class);
        mvc = mvcFor(SECRET, 1024 * 1024);
    }

    private void runTasksInline() {
        doAnswer(inv -> {
            ((Runnable) inv.getArgument(0)).run();
            return null;
        }).when(jobs).submitTask(any());
    }

    private MockMvc mvcFor(String secret, long maxBody) {
        GithubWebhookService service = new GithubWebhookService(JsonMapper.builder().build(),
                new InMemoryWebhookDeliveryStore(Duration.ofHours(1)), jobs,
                reviewer, commenter, checks, installations);
        return MockMvcBuilders
                .standaloneSetup(new GithubWebhookController(new WebhookSignatureVerifier(secret), service, maxBody))
                .setControllerAdvice(new ApiExceptionHandler(), new AnalyzeApiExceptionHandler())
                .build();
    }

    private static String sign(String body) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return "sha256=" + HexFormat.of().formatHex(mac.doFinal(body.getBytes(StandardCharsets.UTF_8)));
    }

    private static MockHttpServletRequestBuilder delivery(String event, String id, String body, String signature) {
        MockHttpServletRequestBuilder req = post("/api/github/webhook")
                .contentType(MediaType.APPLICATION_JSON)
                .header("X-GitHub-Event", event)
                .header("X-GitHub-Delivery", id)
                .content(body);
        return signature == null ? req : req.header("X-Hub-Signature-256", signature);
    }

    private static MockHttpServletRequestBuilder signed(String event, String id, String body) throws Exception {
        return delivery(event, id, body, sign(body));
    }

    @Test
    void validSignatureIsAcceptedAndRunsTheThreeHandlers() throws Exception {
        mvc.perform(signed("pull_request", "d1", PR_OPENED))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("accepted"));

        verify(reviewer).review(any());
        verify(commenter).postComments(any(), eq(REVIEW));
        verify(checks).createCheckRun(any(), eq(REVIEW));
    }

    @Test
    void invalidSignatureIsUnauthorizedWithFlatBody() throws Exception {
        mvc.perform(delivery("pull_request", "d1", PR_OPENED, "sha256=" + "00".repeat(32)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"))
                .andExpect(jsonPath("$.message").exists())
                .andExpect(jsonPath("$.error").doesNotExist());

        verifyNoInteractions(reviewer, commenter, checks);
    }

    @Test
    void signatureOverADifferentBodyIsRejected() throws Exception {
        mvc.perform(delivery("pull_request", "d1", PR_OPENED, sign(PR_OPENED + " ")))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void missingSignatureHeaderIsUnauthorized() throws Exception {
        mvc.perform(delivery("pull_request", "d1", PR_OPENED, null))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"))
                .andExpect(jsonPath("$.error").doesNotExist());
    }

    @Test
    void unconfiguredSecretRejectsEvenAMatchingSignature() throws Exception {
        MockMvc noSecret = mvcFor("", 1024 * 1024);

        noSecret.perform(signed("pull_request", "d1", PR_OPENED))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
        verifyNoInteractions(reviewer);
    }

    @Test
    void duplicateDeliveryIsProcessedOnce() throws Exception {
        mvc.perform(signed("pull_request", "same", PR_OPENED)).andExpect(status().isAccepted());
        mvc.perform(signed("pull_request", "same", PR_OPENED))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("duplicate"));

        verify(reviewer, times(1)).review(any());
        verify(jobs, times(1)).submitTask(any());
    }

    @Test
    void ignoredEventReturnsOkWithoutWork() throws Exception {
        mvc.perform(signed("issues", "d1", "{\"action\":\"opened\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ignored"));

        verify(jobs, never()).submitTask(any());
        verifyNoInteractions(reviewer, commenter, checks, installations);
    }

    @Test
    void ignoredPullRequestActionReturnsOk() throws Exception {
        String closed = PR_OPENED.replace("\"opened\"", "\"closed\"");

        mvc.perform(signed("pull_request", "d1", closed))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ignored"));

        verify(jobs, never()).submitTask(any());
    }

    @Test
    void installationCreatedCallsTheHook() throws Exception {
        mvc.perform(signed("installation", "d1", "{\"action\":\"created\",\"installation\":{\"id\":5}}"))
                .andExpect(status().isAccepted());

        verify(installations).onInstalled(new WebhookEvents.InstallationEvent("created", 5));
    }

    @Test
    void installationDeletedIsIgnored() throws Exception {
        mvc.perform(signed("installation", "d1", "{\"action\":\"deleted\",\"installation\":{\"id\":5}}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ignored"));
        verifyNoInteractions(installations);
    }

    @Test
    void rejectedExecutorReleasesTheDeliveryClaim() throws Exception {
        doThrow(new AnalysisException(ErrorCode.INTERNAL_ERROR, "full")).when(jobs).submitTask(any());

        mvc.perform(signed("pull_request", "retry", PR_OPENED))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("INTERNAL_ERROR"))
                .andExpect(jsonPath("$.error").doesNotExist());

        runTasksInline();
        mvc.perform(signed("pull_request", "retry", PR_OPENED))
                .andExpect(status().isAccepted());
        verify(reviewer, times(1)).review(any());
    }

    @Test
    void aFailingReviewSkipsThePostsAndStillAcceptsTheDelivery() throws Exception {
        doThrow(new IllegalStateException("boom")).when(reviewer).review(any());

        mvc.perform(signed("pull_request", "d1", PR_OPENED)).andExpect(status().isAccepted());

        verifyNoInteractions(commenter);
        verify(checks).createUnavailableCheckRun(argThat(e -> e.number() == 7 && "abc".equals(e.headSha())));
        verify(checks, never()).createCheckRun(any(), any());
    }

    @Test
    void aFailingUnavailableCheckDoesNotEscape() throws Exception {
        doThrow(new IllegalStateException("boom")).when(reviewer).review(any());
        doThrow(new IllegalStateException("boom")).when(checks).createUnavailableCheckRun(any());

        mvc.perform(signed("pull_request", "d1", PR_OPENED)).andExpect(status().isAccepted());
    }

    @Test
    void aSuccessfulReviewDoesNotCreateTheUnavailableCheck() throws Exception {
        mvc.perform(signed("pull_request", "d1", PR_OPENED)).andExpect(status().isAccepted());

        verify(checks, never()).createUnavailableCheckRun(any());
    }

    @Test
    void aFailingCommentDoesNotSkipTheCheck() throws Exception {
        doThrow(new IllegalStateException("boom")).when(commenter).postComments(any(), any());

        mvc.perform(signed("pull_request", "d1", PR_OPENED)).andExpect(status().isAccepted());

        verify(checks).createCheckRun(any(), eq(REVIEW));
    }

    @Test
    void theHandlersGetThePrAuthorLogin() throws Exception {
        String body = PR_OPENED.replace("\"head\"", "\"user\":{\"login\":\"octo\"},\"head\"");
        mvc.perform(signed("pull_request", "d1", body)).andExpect(status().isAccepted());

        verify(reviewer).review(argThat(e -> "octo".equals(e.authorLogin()) && e.number() == 7));
    }

    @Test
    void nonJsonContentTypeIsUnsupported() throws Exception {
        mvc.perform(signed("pull_request", "d1", PR_OPENED).contentType(MediaType.APPLICATION_FORM_URLENCODED))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.code").value("BAD_PARAMETER"));
    }

    @Test
    void oversizedBodyIsRejectedWith413() throws Exception {
        MockMvc small = mvcFor(SECRET, 32);

        small.perform(signed("pull_request", "d1", PR_OPENED))
                .andExpect(status().isContentTooLarge())
                .andExpect(jsonPath("$.code").value("BAD_PARAMETER"));
    }

    @Test
    void missingEventOrDeliveryHeaderIsBadParameter() throws Exception {
        mvc.perform(post("/api/github/webhook").contentType(MediaType.APPLICATION_JSON)
                        .header("X-Hub-Signature-256", sign(PR_OPENED)).content(PR_OPENED))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("BAD_PARAMETER"));
    }

    @Test
    void malformedJsonOnAHandledEventIsBadParameterAndNotClaimed() throws Exception {
        mvc.perform(signed("pull_request", "d1", "{bad"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("BAD_PARAMETER"))
                .andExpect(jsonPath("$.message").value("The webhook payload is not valid JSON."));
        verify(jobs, never()).submitTask(any());
    }
}
