package com.repoinsight.backend;

import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class OnboardingControllerTest {

    private OnboardingService service;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        service = mock(OnboardingService.class);
        mvc = MockMvcBuilders.standaloneSetup(new OnboardingController(service))
                .setControllerAdvice(new ApiExceptionHandler(), new AnalyzeApiExceptionHandler())
                .build();
    }

    private static OnboardingResponse empty(String state) {
        return new OnboardingResponse(state, "o/r", null, null, null, List.of(), List.of(), false, "2026-11-15T10:00:00Z");
    }

    @Test
    void readyIsTheDocumentedShapeAndNotCached() throws Exception {
        when(service.guide(any())).thenReturn(new OnboardingResponse("ready", "pytest-dev/pytest", "a".repeat(40),
                "A framework.", "gemini-3.8-flash",
                List.of(new OnboardingResponse.RiskyFile("src/a.py", 81.2, "high")),
                List.of(new OnboardingResponse.WhoToAsk("Ann", 62.0, List.of("src/a.py"))),
                false, "2026-11-15T10:00:00Z"));

        mvc.perform(get("/api/repos/pytest-dev/pytest/onboarding"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.status").value("ready"))
                .andExpect(jsonPath("$.repo").value("pytest-dev/pytest"))
                .andExpect(jsonPath("$.overview").value("A framework."))
                .andExpect(jsonPath("$.overviewModel").value("gemini-3.8-flash"))
                .andExpect(jsonPath("$.riskyFiles[0].file").value("src/a.py"))
                .andExpect(jsonPath("$.riskyFiles[0].riskScore").value(81.2))
                .andExpect(jsonPath("$.riskyFiles[0].riskLevel").value("high"))
                .andExpect(jsonPath("$.whoToAsk[0].share").value(62.0))
                .andExpect(jsonPath("$.resultStale").value(false))
                .andExpect(jsonPath("$.generatedAt").value("2026-11-15T10:00:00Z"));
        verify(service).guide(new RepoUrl("pytest-dev", "pytest"));
    }

    @Test
    void pendingAndNotIndexedAre200WithNullsAndEmptyLists() throws Exception {
        for (String state : List.of("pending", "not_indexed")) {
            when(service.guide(any())).thenReturn(empty(state));
            mvc.perform(get("/api/repos/o/r/onboarding"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value(state))
                    .andExpect(jsonPath("$.commitSha").value(nullValue()))
                    .andExpect(jsonPath("$.overview").value(nullValue()))
                    .andExpect(jsonPath("$.riskyFiles", hasSize(0)))
                    .andExpect(jsonPath("$.whoToAsk", hasSize(0)));
        }
    }

    @Test
    void aRepoThatWasNeverAnalysedIsTheFlat404() throws Exception {
        when(service.guide(any())).thenThrow(new AnalysisException(ErrorCode.REPO_NOT_FOUND, "No analysis was found."));

        mvc.perform(get("/api/repos/o/r/onboarding"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("REPO_NOT_FOUND"))
                .andExpect(jsonPath("$.message").value("No analysis was found."))
                .andExpect(jsonPath("$.retryAfterSeconds").doesNotExist()); // only RATE_LIMITED / LLM_UNAVAILABLE carry it
    }

    @Test
    void anInvalidOwnerIsBadParameterAndNeverReachesTheService() throws Exception {
        mvc.perform(get("/api/repos/-bad/r/onboarding"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("BAD_PARAMETER"));
        verifyNoInteractions(service);
    }
}
