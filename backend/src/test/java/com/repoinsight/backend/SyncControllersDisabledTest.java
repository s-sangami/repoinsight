package com.repoinsight.backend;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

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
