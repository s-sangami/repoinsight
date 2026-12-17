package com.repoinsight.backend;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class AnalyzeRateLimitTest {

    private static final String URL = "/api/analyze";
    private static final String BODY = "{\"repoUrl\":\"https://github.com/a/b\"}";

    private MockMvc mvc;

    private static RequestPostProcessor ip(String addr) {
        return request -> {
            request.setRemoteAddr(addr);
            return request;
        };
    }

    @BeforeEach
    void setUp() {
        AnalysisJobService jobs = mock(AnalysisJobService.class);
        GithubRepoInfoClient githubInfo = mock(GithubRepoInfoClient.class);
        AnalysisProperties props = mock(AnalysisProperties.class);

        when(githubInfo.sizeKb(any())).thenReturn(1000L);
        when(props.maxRepoSizeMb()).thenReturn(500);
        AnalysisJob job = mock(AnalysisJob.class);
        when(job.id()).thenReturn("test-id");
        when(jobs.findActive(any())).thenReturn(null);
        when(jobs.submit(any())).thenReturn(job);

        FixedWindowLimiter limiter = new FixedWindowLimiter(2);
        mvc = MockMvcBuilders
                .standaloneSetup(new AnalyzeController(jobs, githubInfo, props, limiter))
                .setControllerAdvice(new ApiExceptionHandler(), new AnalyzeApiExceptionHandler())
                .build();
    }

    @Test
    void underLimitPasses() throws Exception {
        for (int i = 0; i < 2; i++) {
            mvc.perform(post(URL).contentType(MediaType.APPLICATION_JSON).content(BODY).with(ip("10.0.0.1")))
                    .andExpect(status().isAccepted())
                    .andExpect(jsonPath("$.jobId").value("test-id"));
        }
    }

    @Test
    void overLimitGets429() throws Exception {
        for (int i = 0; i < 2; i++) {
            mvc.perform(post(URL).contentType(MediaType.APPLICATION_JSON).content(BODY).with(ip("10.0.1.1")))
                    .andExpect(status().isAccepted());
        }
        mvc.perform(post(URL).contentType(MediaType.APPLICATION_JSON).content(BODY).with(ip("10.0.1.1")))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("RATE_LIMITED"))
                .andExpect(jsonPath("$.retryAfterSeconds").isNumber());
        // another IP is unaffected
        mvc.perform(post(URL).contentType(MediaType.APPLICATION_JSON).content(BODY).with(ip("10.0.1.2")))
                .andExpect(status().isAccepted());
    }
}
