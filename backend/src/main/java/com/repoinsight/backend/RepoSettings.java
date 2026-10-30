package com.repoinsight.backend;

import java.util.Set;

/**
 * Per-repo review settings (docs/github-app.md section 4). {@code mutedFiles} are exact paths.
 * MEDIUM is fixed at the scoring config's value and is not part of the settings.
 */
public record RepoSettings(int highThreshold, Set<String> mutedFiles) {

    public static final int DEFAULT_HIGH_THRESHOLD = 65;
    static final int MEDIUM_FLOOR = 40;

    public static final RepoSettings DEFAULTS = new RepoSettings(DEFAULT_HIGH_THRESHOLD, Set.of());

    public RepoSettings {
        if (highThreshold <= MEDIUM_FLOOR || highThreshold > 100) {
            throw new IllegalArgumentException("highThreshold must be greater than 40 and at most 100");
        }
        mutedFiles = mutedFiles == null ? Set.of() : Set.copyOf(mutedFiles);
    }
}
