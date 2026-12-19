package com.repoinsight.backend;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

class SyncControllersDisabledTest {

    @Configuration(proxyBeanMethods = false)
    static class Deps {
        @Bean IssueService issueService() { return org.mockito.Mockito.mock(IssueService.class); }
        @Bean PrService prService() { return org.mockito.Mockito.mock(PrService.class); }
    }

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(Deps.class)
            .withUserConfiguration(IssueController.class, PrController.class);

    @Test
    void whenSyncDisabledControllersAreNotCreated() {
        runner.withPropertyValues("app.sync.enabled=false").run(ctx -> {
            assertThat(ctx).doesNotHaveBean(IssueController.class);
            assertThat(ctx).doesNotHaveBean(PrController.class);
        });
    }

    @Configuration(proxyBeanMethods = false)
    @EnableWebMvc
    static class Web {}

    @Test
    void whenSyncDisabledRequestsAre404() {
        new WebApplicationContextRunner()
                .withUserConfiguration(Web.class, Deps.class, IssueController.class, PrController.class)
                .withPropertyValues("app.sync.enabled=false")
                .run(ctx -> {
                    MockMvc mvc = MockMvcBuilders.webAppContextSetup(ctx).build();
                    mvc.perform(get("/issues").param("repo", "a/b")).andExpect(status().isNotFound());
                    mvc.perform(post("/issues/sync").contentType(MediaType.APPLICATION_JSON)
                            .content("{\"repoUrl\":\"https://github.com/a/b\"}")).andExpect(status().isNotFound());
                    mvc.perform(get("/prs").param("repo", "a/b")).andExpect(status().isNotFound());
                    mvc.perform(post("/prs/sync").param("repo", "a/b")).andExpect(status().isNotFound());
                });
    }

    @Test
    void whenSyncEnabledControllersAreCreated() {
        runner.withPropertyValues("app.sync.enabled=true").run(ctx -> {
            assertThat(ctx).hasSingleBean(IssueController.class);
            assertThat(ctx).hasSingleBean(PrController.class);
        });
    }

    @Test
    void whenPropertyMissingControllersAreCreatedByDefault() {
        runner.run(ctx -> {
            assertThat(ctx).hasSingleBean(IssueController.class);
            assertThat(ctx).hasSingleBean(PrController.class);
        });
    }
}
