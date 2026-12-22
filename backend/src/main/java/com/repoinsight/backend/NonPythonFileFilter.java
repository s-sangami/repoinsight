package com.repoinsight.backend;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Exclusion rules for non-.py files in the multi-language indexer. This class is used only by the
 * chunker/indexer and is never referenced by {@link TestPathRule}, OnboardingService or the scorer.
 */
final class NonPythonFileFilter {

    private static final Set<String> LOCKFILES = Set.of(
            "package-lock.json", "yarn.lock", "pnpm-lock.yaml",
            "poetry.lock", "cargo.lock", "go.sum", "composer.lock", "gemfile.lock");

    private static final Pattern GENERATED_NAME = Pattern.compile(
            ".*\\.pb\\.go$|.*\\.generated\\..*|.*\\.g\\.dart$|.*_generated\\..*",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern COMMENT_LINE = Pattern.compile(
            "^\\s*(?://|/\\*|\\*|#|--|;|%)");

    private static final Pattern GENERATED_MARKER = Pattern.compile(
            "(?i)(@generated\\b|\\bcode generated\\b|\\bauto-?generated\\b|\\bautomatically generated\\b|\\bDO NOT EDIT\\b)");

    private static final Set<String> TEST_DIRS = Set.of("test", "tests", "__tests__", "spec");

    private static final Pattern TEST_NAME = Pattern.compile(
            ".*\\.test\\..*|.*\\.spec\\..*|.*_test\\..*|.*Test\\.java$|.*Tests\\.java$");

    private final Set<String> excludeDirs;
    private final long maxBytes;

    NonPythonFileFilter(List<String> excludeDirs, long maxNonPythonFileBytes) {
        this.excludeDirs = Set.copyOf(excludeDirs);
        this.maxBytes = maxNonPythonFileBytes;
    }

    boolean isExcludedDir(String dirName) {
        return excludeDirs.contains(dirName);
    }

    boolean isExcludedFile(String relativePath, Path absolutePath) throws IOException {
        String fileName = relativePath.contains("/")
                ? relativePath.substring(relativePath.lastIndexOf('/') + 1)
                : relativePath;

        if (LOCKFILES.contains(fileName.toLowerCase(Locale.ROOT))) return true;
        if (GENERATED_NAME.matcher(fileName).matches()) return true;
        if (fileName.contains(".min.")) return true;

        long size = Files.size(absolutePath);
        if (size > maxBytes) return true;
        if (isBinary(absolutePath)) return true;

        if (isTestLikePath(relativePath)) return true;
        if (isMinifiedContent(absolutePath)) return true;
        if (isGeneratedContent(absolutePath)) return true;

        return false;
    }

    static boolean isTestLikePath(String relativePath) {
        String[] parts = relativePath.split("/");
        for (int i = 0; i < parts.length - 1; i++) {
            if (TEST_DIRS.contains(parts[i])) return true;
        }
        String fileName = parts[parts.length - 1];
        return TEST_NAME.matcher(fileName).matches();
    }

    private static boolean isBinary(Path file) throws IOException {
        byte[] head = new byte[8192];
        int read;
        try (var in = Files.newInputStream(file)) {
            read = in.readNBytes(head, 0, head.length);
        }
        for (int i = 0; i < read; i++) {
            if (head[i] == 0) return true;
        }
        return false;
    }

    private static boolean isMinifiedContent(Path file) throws IOException {
        try (var reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            char[] buf = new char[2001];
            int lineLen = 0;
            int read;
            while ((read = reader.read(buf)) > 0) {
                for (int i = 0; i < read; i++) {
                    if (buf[i] == '\n' || buf[i] == '\r') {
                        lineLen = 0;
                    } else {
                        lineLen++;
                        if (lineLen > 2000) return true;
                    }
                }
            }
        } catch (java.nio.charset.MalformedInputException e) {
            return true;
        }
        return false;
    }

    private static boolean isGeneratedContent(Path file) throws IOException {
        try (var reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            for (int line = 0; line < 5; line++) {
                String s = reader.readLine();
                if (s == null) break;
                if (COMMENT_LINE.matcher(s).find() && GENERATED_MARKER.matcher(s).find()) return true;
            }
        } catch (java.nio.charset.MalformedInputException e) {
            // binary; handled elsewhere
        }
        return false;
    }
}
