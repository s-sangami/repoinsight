package com.repoinsight.backend;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

import tools.jackson.databind.json.JsonMapper;

/**
 * Which files are test code, by the same rule as search.py is_test_path() and the test part of
 * risk.py in_scope(): any folder in the path is named like a test folder (any depth, any case), or
 * the lower-cased file name starts with a test prefix, ends with a test suffix, or is a test file
 * name. Names must match whole, so latest_util.py and a folder called tests_helpers are kept.
 *
 * <p>The lists come from config/weights.json ({@code excluded}). Only the test-like folders count
 * (names starting with "test", plus __tests__); docs, vendor and build folders are scoring
 * exclusions, not test code. Checked against eval/test_path_cases.json.
 */
public final class TestPathRule {

    private final Set<String> dirs;
    private final List<String> prefixes;
    private final List<String> suffixes;
    private final Set<String> names;

    public TestPathRule(Set<String> dirs, List<String> prefixes, List<String> suffixes, Set<String> names) {
        this.dirs = dirs;
        this.prefixes = prefixes;
        this.suffixes = suffixes;
        this.names = names;
    }

    public static TestPathRule from(ScoringConfig cfg) {
        Set<String> testDirs = cfg.excludedDirs().stream()
                .filter(d -> d.startsWith("test") || d.equals("__tests__"))
                .collect(Collectors.toUnmodifiableSet());
        return new TestPathRule(testDirs, cfg.excludedFilePrefixes(), cfg.excludedFileSuffixes(),
                cfg.excludedFileNames());
    }

    public static TestPathRule load(Path weightsConfig, JsonMapper json) throws IOException {
        return from(ScoringConfig.load(weightsConfig, json));
    }

    /** True when {@code path} (repo-relative, forward slashes) is test code. */
    public boolean isTest(String path) {
        String[] parts = path.toLowerCase(Locale.ROOT).split("/", -1);
        String base = parts[parts.length - 1];
        for (int i = 0; i < parts.length - 1; i++) {
            if (dirs.contains(parts[i])) {
                return true;
            }
        }
        for (String prefix : prefixes) {
            if (base.startsWith(prefix)) return true;
        }
        for (String suffix : suffixes) {
            if (base.endsWith(suffix)) return true;
        }
        return names.contains(base);
    }
}
