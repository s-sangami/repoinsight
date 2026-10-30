package com.repoinsight.backend;

import org.springframework.stereotype.Component;

/** Placeholder until the settings endpoint exists: every repo gets the defaults. Delete it when the real provider is added. */
@Component
public class DefaultSettingsProvider implements SettingsProvider {

    @Override
    public RepoSettings forRepo(String repoFullName) {
        return RepoSettings.DEFAULTS;
    }
}
