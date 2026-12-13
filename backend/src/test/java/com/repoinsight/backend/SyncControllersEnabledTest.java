package com.repoinsight.backend;

import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class SyncControllersEnabledTest {

    private IssueService issueService;
    private PrService prService;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        issueService = mock(IssueService.class);
        prService = mock(PrService.class);
        mvc = MockMvcBuilders
                .standaloneSetup(new IssueController(issueService), new PrController(prService))
                .build();
    }

    @Test
    void issuesSyncReturnsOk() throws Exception {
        when(issueService.sync(anyString())).thenReturn(Map.of("synced", 10));
        mvc.perform(post("/issues/sync").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"repoUrl\":\"https://github.com/a/b\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.synced").value(10));
    }

    @Test
    void issuesListReturnsOk() throws Exception {
        when(issueService.list(anyString(), anyInt(), anyInt())).thenReturn(Map.of("total", 5));
        mvc.perform(get("/issues").param("repo", "a/b"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(5));
    }

    @Test
    void prsSyncReturnsOk() throws Exception {
        when(prService.sync(anyString(), anyInt())).thenReturn(Map.of("prs", 3));
        mvc.perform(post("/prs/sync").param("repo", "a/b"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.prs").value(3));
    }

    @Test
    void prsListReturnsOk() throws Exception {
        when(prService.list(anyString(), anyInt(), anyInt())).thenReturn(Map.of("total", 7));
        mvc.perform(get("/prs").param("repo", "a/b"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(7));
    }
}
