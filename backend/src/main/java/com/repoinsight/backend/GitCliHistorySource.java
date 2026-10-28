package com.repoinsight.backend;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * Reads the history with the same git commands the Python path uses, so the rename and merge
 * handling is git's own. Every command passes -z, so paths are NUL-separated and never quoted or
 * escaped (a non-ASCII name stays as the UTF-8 bytes git stored).
 */
public final class GitCliHistorySource implements GitHistorySource {

    /** Runs {@code git <args>} in the clone and returns the file that holds its complete stdout. */
    public interface Git {
        Path run(List<String> args, String label) throws IOException, InterruptedException;
    }

    private final Git git;

    public GitCliHistorySource(Git git) {
        this.git = git;
    }

    @Override
    public ScoringHistory read() throws IOException, InterruptedException {
        String log = text(git.run(List.of("log", "HEAD", "--no-merges", "--no-renames", "--name-only",
                "-z", "--date-order", "--pretty=format:%x1e%H%x1f%an%x1f%ae%x1f%at"), "history"));
        String renames = text(git.run(List.of("log", "HEAD", "--reverse", "--no-merges", "-M",
                "--name-status", "-z", "--format=@@%H"), "renames"));
        String head = text(git.run(List.of("ls-tree", "-r", "--name-only", "-z", "HEAD"), "head"));
        return GitHistoryParser.withRenames(GitHistoryParser.parseLog(log), renames, GitHistoryParser.parseHead(head));
    }

    private static String text(Path file) throws IOException {
        return new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
    }
}
