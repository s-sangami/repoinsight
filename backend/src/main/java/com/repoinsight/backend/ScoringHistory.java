package com.repoinsight.backend;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Everything the scorer needs from git, in the shape risk.py reads it: the commits with their raw
 * file paths (extract_commits.py), the renames per commit in oldest-to-newest order, and the
 * files that exist at HEAD.
 */
public record ScoringHistory(
        List<CommitEntry> commits,
        List<String> renameOrder,
        Map<String, List<Rename>> renames,
        Set<String> headFiles) {

    /** One commit with file changes; {@code files} are the raw paths (a rename lists old and new). */
    public record CommitEntry(String hash, String author, String email, long epochSeconds, List<String> files) {}

    public record Rename(String oldPath, String newPath) {}
}
