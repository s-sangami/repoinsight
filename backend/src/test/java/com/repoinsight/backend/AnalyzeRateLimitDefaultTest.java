package com.repoinsight.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class AnalyzeRateLimitDefaultTest {

    private static final String URL = "/api/analyze";
    private static final String BODY = "{\"repoUrl\":\"https://github.com/a/b\"}";

    private static AnalysisProperties bindDefaults() {
        return new Binder(new MapConfigurationPropertySource(Map.of()))
                .bindOrCreate("analysis", AnalysisProperties.class);
    }

    private static RequestPostProcessor ip(String addr) {
        return request -> {
            request.setRemoteAddr(addr);
            return request;
        };
    }

    @Test
    void defaultRateLimitIsFivePerMinute() {
        assertEquals(5, bindDefaults().requestsPerMinute());
    }

    @Test
    void defaultLimitAllowsFiveThenRejects() throws Exception {
        AnalysisProperties props = bindDefaults();

        AnalysisJobService jobs = mock(AnalysisJobService.class);
        GithubRepoInfoClient githubInfo = mock(GithubRepoInfoClient.class);
        when(githubInfo.sizeKb(any())).thenReturn(1000L);
        AnalysisJob job = mock(AnalysisJob.class);
        when(job.id()).thenReturn("test-id");
        when(jobs.findActive(any())).thenReturn(null);
        when(jobs.submit(any())).thenReturn(job);

        MockMvc mvc = MockMvcBuilders
                .standaloneSetup(new AnalyzeController(jobs, githubInfo, props))
                .setControllerAdvice(new ApiExceptionHandler(), new AnalyzeApiExceptionHandler())
                .build();

        for (int i = 0; i < 5; i++) {
            mvc.perform(post(URL).contentType(MediaType.APPLICATION_JSON).content(BODY).with(ip("10.9.9.1")))
                    .andExpect(status().isAccepted());
        }

        mvc.perform(post(URL).contentType(MediaType.APPLICATION_JSON).content(BODY).with(ip("10.9.9.1")))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("RATE_LIMITED"));
    }
}
