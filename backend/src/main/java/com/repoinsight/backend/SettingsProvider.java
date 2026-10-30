package com.repoinsight.backend;

/** Where a repo's review settings come from. Replaced by the settings endpoint's store when it exists. */
public interface SettingsProvider {

    /** The settings for {@code owner/name}; never null. Defaults when nothing is saved. */
    RepoSettings forRepo(String repoFullName);
}
