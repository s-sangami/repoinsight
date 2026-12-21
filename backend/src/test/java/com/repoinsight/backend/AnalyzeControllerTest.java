package com.repoinsight.backend;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Bean;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

/** POST /api/analyze request handling, with the real Spring Boot JSON mapper. */
@WebMvcTest(controllers = AnalyzeController.class)
class AnalyzeControllerTest {

    @Autowired MockMvc mvc;
    @MockitoBean AnalysisJobService jobs;
    @MockitoBean GithubRepoInfoClient githubInfo;
    @Autowired AnalysisProperties props;

    /** The controller reads the limit while the context starts, too early to stub a @MockitoBean. */
    @TestConfiguration
    static class Props {
        @Bean AnalysisProperties analysisProperties() {
            AnalysisProperties props = mock(AnalysisProperties.class);
            when(props.requestsPerMinute()).thenReturn(5);
            return props;
        }
    }

    private static final String URL = "https://github.com/pallets/flask";

    @Test
    void unknownJsonFieldsAreIgnored() throws Exception {
        when(props.maxRepoSizeMb()).thenReturn(500);
        when(githubInfo.sizeKb(any())).thenReturn(1024L);
        when(jobs.submit(any())).thenReturn(new AnalysisJob("job-1", RepoUrl.parse(URL)));

        mvc.perform(post("/api/analyze").with(ip("10.0.0.1")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"repoUrl\":\"" + URL + "\",\"extra\":42,\"nested\":{\"a\":1}}"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.jobId").value("job-1"));
    }

    @Test
    void aRepoAlreadyBeingAnalysedReturns202WithTheExistingJobIdAndNoGithubCall() throws Exception {
        when(jobs.findActive(any())).thenReturn(new AnalysisJob("running-7", RepoUrl.parse(URL)));

        mvc.perform(post("/api/analyze").with(ip("10.0.0.2")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"repoUrl\":\"" + URL + ".git/\"}"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.jobId").value("running-7"));
        verify(githubInfo, never()).sizeKb(any());
        verify(jobs, never()).submit(any());
    }

    @Test
    void aMissingOrMalformedBodyIsBadParameter() throws Exception {
        mvc.perform(post("/api/analyze").with(ip("10.0.0.3")).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("BAD_PARAMETER"));
        mvc.perform(post("/api/analyze").with(ip("10.0.0.3")).contentType(MediaType.APPLICATION_JSON).content("{not json"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("BAD_PARAMETER"));
        mvc.perform(post("/api/analyze").with(ip("10.0.0.3")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"repoUrl\":\"http://github.com/a/b\"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("BAD_PARAMETER"));
    }

    @Test
    void aRepoThatDoesNotExistOnGithubIs404WithNoJob() throws Exception {
        when(githubInfo.sizeKb(any())).thenThrow(new RepoNotFoundException("pallets/flask"));

        mvc.perform(post("/api/analyze").with(ip("10.0.0.4")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"repoUrl\":\"" + URL + "\"}"))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("REPO_NOT_FOUND"));
        verify(jobs, never()).submit(any());
    }

    private static RequestPostProcessor ip(String address) {
        return request -> {
            request.setRemoteAddr(address);
            return request;
        };
    }
}
