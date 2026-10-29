package com.repoinsight.backend;

/** The few fields of a webhook payload the handlers need. None of it is logged. */
public final class WebhookEvents {

    private WebhookEvents() {
    }

    public record PullRequestEvent(String action, String repoFullName, long number, String headSha,
                                   long installationId) {
    }

    public record InstallationEvent(String action, long installationId) {
    }
}
