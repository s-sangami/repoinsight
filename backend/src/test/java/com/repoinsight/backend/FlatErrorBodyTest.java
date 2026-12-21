package com.repoinsight.backend;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** Every /api error is the flat {"code","message"}; retryAfterSeconds appears only with RATE_LIMITED. */
class FlatErrorBodyTest {

    private static final String REPO = "{\"repoUrl\":\"https://github.com/pallets/flask\"}";

    private AnalysisJobService jobs;
    private GithubRepoInfoClient github;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        jobs = mock(AnalysisJobService.class);
        github = mock(GithubRepoInfoClient.class);
        AnalysisProperties props = mock(AnalysisProperties.class);
        when(props.requestsPerMinute()).thenReturn(5);
        mvc = MockMvcBuilders
                .standaloneSetup(new AnalyzeController(jobs, github, props))
                .setControllerAdvice(new ApiExceptionHandler(), new AnalyzeApiExceptionHandler())
                .build();
    }

    @Test
    void missingRepoUrlIsBadParameter() throws Exception {
        mvc.perform(post("/api/analyze").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("BAD_PARAMETER"))
                .andExpect(jsonPath("$.message").exists())
                .andExpect(jsonPath("$.error").doesNotExist())
                .andExpect(jsonPath("$.retryAfterSeconds").doesNotExist());
    }

    @Test
    void malformedJsonIsBadParameter() throws Exception {
        mvc.perform(post("/api/analyze").contentType(MediaType.APPLICATION_JSON).content("{bad"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("BAD_PARAMETER"))
                .andExpect(jsonPath("$.error").doesNotExist());
    }

    @Test
    void unknownRepoIsRepoNotFound() throws Exception {
        when(jobs.findActive(any())).thenReturn(null);
        when(github.sizeKb(any())).thenThrow(new RepoNotFoundException("pallets/flask"));

        mvc.perform(post("/api/analyze").contentType(MediaType.APPLICATION_JSON).content(REPO))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("REPO_NOT_FOUND"))
                .andExpect(jsonPath("$.message").exists())
                .andExpect(jsonPath("$.error").doesNotExist())
                .andExpect(jsonPath("$.retryAfterSeconds").doesNotExist());
    }

    @Test
    void unknownJobIsJobNotFound() throws Exception {
        when(jobs.get("nope")).thenThrow(new AnalysisException(ErrorCode.JOB_NOT_FOUND, "No analysis job with id 'nope'."));

        mvc.perform(get("/api/analyze/nope"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("JOB_NOT_FOUND"))
                .andExpect(jsonPath("$.error").doesNotExist())
                .andExpect(jsonPath("$.retryAfterSeconds").doesNotExist());
    }

    @Test
    void githubRateLimitOnSizeCheckIsRateLimited() throws Exception {
        when(jobs.findActive(any())).thenReturn(null);
        when(github.sizeKb(any())).thenThrow(new GitHubRateLimitException(42));

        mvc.perform(post("/api/analyze").contentType(MediaType.APPLICATION_JSON).content(REPO))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().string("Retry-After", "42"))
                .andExpect(jsonPath("$.code").value("RATE_LIMITED"))
                .andExpect(jsonPath("$.message").exists())
                .andExpect(jsonPath("$.retryAfterSeconds").value(42))
                .andExpect(jsonPath("$.error").doesNotExist());
    }

    @Test
    void failedJobErrorIsFlatWithoutRetryAfter() throws Exception {
        AnalysisJob failed = new AnalysisJob("f1", RepoUrl.parse("https://github.com/a/b"));
        failed.markFailed(ErrorCode.ANALYSIS_TIMEOUT, "Analysis did not finish within the time limit.");
        when(jobs.get("f1")).thenReturn(failed);

        mvc.perform(get("/api/analyze/f1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("failed"))
                .andExpect(jsonPath("$.error.code").value("ANALYSIS_TIMEOUT"))
                .andExpect(jsonPath("$.error.message").exists())
                .andExpect(jsonPath("$.error.error").doesNotExist())
                .andExpect(jsonPath("$.error.retryAfterSeconds").doesNotExist());
    }
}
