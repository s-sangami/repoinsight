package com.repoinsight.backend;

/** Hook for a new GitHub App installation. To be implemented; runs on the job executor. */
public interface InstallationHandler {

    void onInstalled(WebhookEvents.InstallationEvent event);
}
