package com.repoinsight.backend;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import tools.jackson.databind.json.JsonMapper;

/**
 * The scoring constants, read from config/weights.json (shared with risk.py). Nothing here has a
 * default: a missing or malformed key fails loading.
 */
public record ScoringConfig(
        String version,
        double churnWeight,
        double ownershipWeight,
        double couplingWeight,
        double capPercentile,
        double highRisk,
        double mediumRisk,
        int minCommitsForReliableScore,
        int ownershipFadeInCommits,
        int maxFilesPerCommit,
        int minCoChangeSupport,
        double reasonThreshold,
        double ownershipReasonShare,
        int maxFilesReturned,
        Set<String> sourceExtensions,
        Set<String> excludedDirs,
        List<String> excludedFilePrefixes,
        List<String> excludedFileSuffixes,
        Set<String> excludedFileNames) {

    public static ScoringConfig load(Path file, JsonMapper json) throws IOException {
        Map<?, ?> root;
        try {
            root = json.readValue(Files.readAllBytes(file), Map.class);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException(file + " is not valid JSON: " + e.getMessage(), e);
        }
        Map<?, ?> weights = object(root, "weights");
        Map<?, ?> levels = object(root, "riskLevels");
        Map<?, ?> excluded = object(root, "excluded");
        return new ScoringConfig(
                string(root, "version"),
                number(weights, "weights.churn", "churn"),
                number(weights, "weights.ownership", "ownership"),
                number(weights, "weights.coupling", "coupling"),
                number(root, "capPercentile", "capPercentile"),
                number(levels, "riskLevels.high", "high"),
                number(levels, "riskLevels.medium", "medium"),
                integer(root, "minCommitsForReliableScore"),
                integer(root, "ownershipFadeInCommits"),
                integer(root, "maxFilesPerCommit"),
                integer(root, "minCoChangeSupport"),
                number(root, "reasonThreshold", "reasonThreshold"),
                number(root, "ownershipReasonShare", "ownershipReasonShare"),
                integer(root, "maxFilesReturned"),
                Set.copyOf(strings(excluded, "excluded.sourceExtensions", "sourceExtensions")),
                Set.copyOf(strings(excluded, "excluded.dirs", "dirs")),
                strings(excluded, "excluded.filePrefixes", "filePrefixes"),
                strings(excluded, "excluded.fileSuffixes", "fileSuffixes"),
                Set.copyOf(strings(excluded, "excluded.fileNames", "fileNames")));
    }

    public ScoringConfig withMaxFilesReturned(int max) {
        return new ScoringConfig(version, churnWeight, ownershipWeight, couplingWeight, capPercentile,
                highRisk, mediumRisk, minCommitsForReliableScore, ownershipFadeInCommits, maxFilesPerCommit,
                minCoChangeSupport, reasonThreshold, ownershipReasonShare, max, sourceExtensions,
                excludedDirs, excludedFilePrefixes, excludedFileSuffixes, excludedFileNames);
    }

    private static Map<?, ?> object(Map<?, ?> parent, String key) {
        if (parent.get(key) instanceof Map<?, ?> m) {
            return m;
        }
        throw missing(key);
    }

    private static String string(Map<?, ?> parent, String key) {
        if (parent.get(key) instanceof String s) {
            return s;
        }
        throw missing(key);
    }

    private static double number(Map<?, ?> parent, String path, String key) {
        if (parent.get(key) instanceof Number n) {
            return n.doubleValue();
        }
        throw missing(path);
    }

    private static int integer(Map<?, ?> parent, String key) {
        if (parent.get(key) instanceof Number n && n.doubleValue() == Math.rint(n.doubleValue())) {
            return n.intValue();
        }
        throw missing(key);
    }

    private static List<String> strings(Map<?, ?> parent, String path, String key) {
        if (parent.get(key) instanceof List<?> list && list.stream().allMatch(String.class::isInstance)) {
            return list.stream().map(String.class::cast).toList();
        }
        throw missing(path);
    }

    private static IllegalArgumentException missing(String key) {
        return new IllegalArgumentException("weights.json: '" + key + "' is missing or has the wrong type");
    }
}
