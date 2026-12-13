package com.repoinsight.backend;

import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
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

    private static OnboardingResponse.IndexInfo info(String state) {
        return new OnboardingResponse.IndexInfo(state, "a".repeat(40), 104, 1957, null, "2026-11-15T10:00:00Z");
    }

    @Test
    void readyGuideIsTheDocumentedShapeAndNotCached() throws Exception {
        when(service.guide(any())).thenReturn(new OnboardingResponse("pytest-dev/pytest", "a".repeat(40), false,
                info("ready"), "A framework.", "gemini-3.8-flash",
                List.of(new OnboardingResponse.RiskyFile("src/a.py", 81.2, "high", true, List.of("r"), "Ann",
                        List.of(new OnboardingResponse.Owner("Ann", 62.0)), List.of("src/b.py"))),
                List.of(new OnboardingResponse.WhoToAsk("Ann", List.of("src/a.py"))),
                "# Onboarding guide", "note"));

        mvc.perform(get("/api/repos/pytest-dev/pytest/onboarding"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.repo").value("pytest-dev/pytest"))
                .andExpect(jsonPath("$.resultStale").value(false))
                .andExpect(jsonPath("$.indexStatus.state").value("ready"))
                .andExpect(jsonPath("$.indexStatus.chunkCount").value(1957))
                .andExpect(jsonPath("$.overview").value("A framework."))
                .andExpect(jsonPath("$.riskyFiles[0].path").value("src/a.py"))
                .andExpect(jsonPath("$.riskyFiles[0].riskScore").value(81.2))
                .andExpect(jsonPath("$.riskyFiles[0].ownership[0].percent").value(62.0))
                .andExpect(jsonPath("$.whoToAsk[0].files[0]").value("src/a.py"))
                .andExpect(jsonPath("$.guide").value("# Onboarding guide"))
                .andExpect(jsonPath("$.status").doesNotExist()); // the old mock's field is gone
        verify(service).guide(new RepoUrl("pytest-dev", "pytest"));
    }

    @Test
    void aPendingIndexIs200WithNullGuideAndEmptyListsNotNulls() throws Exception {
        when(service.guide(any())).thenReturn(new OnboardingResponse("o/r", null, false, info("pending"), null, null,
                List.of(), List.of(), null, "note"));

        mvc.perform(get("/api/repos/o/r/onboarding"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.indexStatus.state").value("pending"))
                .andExpect(jsonPath("$.guide").value(nullValue()))
                .andExpect(jsonPath("$.overview").value(nullValue()))
                .andExpect(jsonPath("$.commitSha").value(nullValue()))
                .andExpect(jsonPath("$.riskyFiles", hasSize(0)))
                .andExpect(jsonPath("$.whoToAsk", hasSize(0)));
    }

    @Test
    void aRepoThatWasNeverAnalysedIsTheFlat404() throws Exception {
        when(service.guide(any())).thenThrow(new AnalysisException(ErrorCode.REPO_NOT_FOUND, "No analysis was found."));

        mvc.perform(get("/api/repos/o/r/onboarding"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("REPO_NOT_FOUND"))
                .andExpect(jsonPath("$.message").value("No analysis was found."))
                .andExpect(jsonPath("$.error").doesNotExist());
    }

    @Test
    void anInvalidOwnerIsBadParameterAndNeverReachesTheService() throws Exception {
        mvc.perform(get("/api/repos/-bad/r/onboarding"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("BAD_PARAMETER"));
        mvc.perform(get("/api/repos/o/../onboarding")).andExpect(status().is4xxClientError());
        org.mockito.Mockito.verifyNoInteractions(service);
    }

    @Test
    void theOldQueryParameterRouteIsGone() throws Exception {
        mvc.perform(get("/api/onboarding").param("repoUrl", "https://github.com/o/r"))
                .andExpect(status().isNotFound());
    }

    @Test
    void failedAndNotIndexedStatesAreReportedInIndexStatusOnly() throws Exception {
        when(service.guide(any())).thenReturn(new OnboardingResponse("o/r", null, false,
                new OnboardingResponse.IndexInfo("failed", "a".repeat(40), null, null, "Indexing failed unexpectedly.", null),
                null, null, List.of(), List.of(), null, "note"));
        mvc.perform(get("/api/repos/o/r/onboarding"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.indexStatus.state").value("failed"))
                .andExpect(jsonPath("$.indexStatus.error").value("Indexing failed unexpectedly."))
                .andExpect(jsonPath("$.status").doesNotExist());

        when(service.guide(any())).thenReturn(new OnboardingResponse("o/r", "b".repeat(40), false,
                new OnboardingResponse.IndexInfo("not_indexed", null, null, null, null, null),
                null, null, List.of(new OnboardingResponse.RiskyFile("a.py", 50.0, "medium", true, List.of(), null,
                        List.of(), List.of())), List.of(), "# not indexed yet", "note"));
        mvc.perform(get("/api/repos/o/r/onboarding"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.indexStatus.state").value("not_indexed"))
                .andExpect(jsonPath("$.overview").value(nullValue()))
                .andExpect(jsonPath("$.riskyFiles[0].path").value("a.py"));
    }

    @Test
    void readyWithANullOverviewIs200AndTheGuideDoesNotMentionNull() throws Exception {
        when(service.guide(any())).thenReturn(new OnboardingResponse("o/r", "a".repeat(40), false,
                new OnboardingResponse.IndexInfo("ready", "a".repeat(40), 3, 40, null, "2026-11-15T10:00:00Z"),
                null, null, List.of(), List.of(), "# Onboarding guide\n\n_No overview is available yet._", "note"));
        mvc.perform(get("/api/repos/o/r/onboarding"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.indexStatus.state").value("ready"))
                .andExpect(jsonPath("$.overview").value(nullValue()))
                .andExpect(jsonPath("$.guide").value(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("null"))));
    }
}
