package com.repoinsight.backend;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Placeholders so the context starts; delete each bean when its real implementation is added. */
@Configuration
public class NoopWebhookHandlers {

    @Bean
    PullRequestReviewer pullRequestReviewer() {
        return event -> { };
    }

    @Bean
    ReviewCommentPoster reviewCommentPoster() {
        return event -> { };
    }

    @Bean
    CheckRunPublisher checkRunPublisher() {
        return event -> { };
    }

    @Bean
    InstallationHandler installationHandler() {
        return event -> { };
    }
}
