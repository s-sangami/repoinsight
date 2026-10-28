package com.repoinsight.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import tools.jackson.databind.json.JsonMapper;

/**
 * GitCliHistorySource on a real throwaway repo (the history of tests/test_nonascii_paths.py): paths
 * must come out as the UTF-8 names git stored, never quoted or escaped, and a renamed non-ASCII file
 * keeps its history. Needs git on the PATH, like the backend itself. No non-ASCII text is passed on a
 * command line (the OS may re-encode arguments); files are created and moved from Java.
 */
class GitCliHistorySourceTest {

    private static final String UPPER = "src/Z.py";
    private static final String LOWER = "src/a.py";
    private static final String E_ACUTE = "src/é.py";
    private static final String FULLWIDTH_Z = "src/ｚ.py";
    private static final String EMOJI = "src/😀.py";
    /** Code-point order of the tied paths: Z < a < é < ｚ < 😀 (UTF-16 order would put 😀 before ｚ). */
    private static final List<String> TIED = List.of(UPPER, LOWER, E_ACUTE, FULLWIDTH_Z, EMOJI);
    private static final String RENAMED_FROM = "src/café.py";
    private static final String RENAMED_TO = "src/naïve.py";
    private static final int SHARED_COMMITS = 6; // >= minCoChangeSupport, so every file gets partners

    private static ScoringConfig config;

    @BeforeAll
    static void setUp() throws Exception {
        config = ScoringConfig.load(Path.of("../config/weights.json"), JsonMapper.builder().build());
        boolean hasGit;
        try {
            hasGit = new ProcessBuilder("git", "--version").start().waitFor() == 0;
        } catch (IOException e) {
            hasGit = false;
        }
        assumeTrue(hasGit, "git is not on the PATH");
    }

    @Test
    void nonAsciiPathsAreReadUnquotedAndRenamesAreJoined(@TempDir Path dir) throws Exception {
        Path repo = Files.createDirectory(dir.resolve("repo"));
        buildRepo(repo);

        ScoringHistory history = new GitCliHistorySource((args, label) -> run(repo, dir.resolve(label + ".out"), args))
                .read();

        Set<String> expectedHead = new HashSet<>(TIED);
        expectedHead.add(RENAMED_TO);
        assertEquals(expectedHead, history.headFiles(), "HEAD files, not quoted or escaped");
        assertTrue(history.renames().values().stream().flatMap(List::stream)
                .anyMatch(r -> r.oldPath().equals(RENAMED_FROM) && r.newPath().equals(RENAMED_TO)), "rename recorded");

        FileScorer.Result result = FileScorer.score(history, config);
        Map<String, Integer> churn = new java.util.HashMap<>();
        result.files().forEach(f -> churn.put(f.path(), f.churn()));
        assertEquals(expectedHead, churn.keySet());
        assertEquals(SHARED_COMMITS + 2, churn.get(RENAMED_TO), "history joined across the rename, counted once per commit");
        TIED.forEach(p -> assertEquals(SHARED_COMMITS, churn.get(p), p));

        // the five tied files share risk and churn, so only the code-point path order decides
        Map<String, Object> body = FrontendResultBuilder.build(result, config, "o/r", 12, Instant.EPOCH);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> files = (List<Map<String, Object>>) body.get("files");
        List<String> tiedInOrder = files.stream().map(f -> (String) f.get("path")).filter(TIED::contains).toList();
        assertEquals(TIED, tiedInOrder);
    }

    // --- helpers

    private static void buildRepo(Path repo) throws Exception {
        git(repo, "init", "-q", "-b", "main");
        List<String> shared = new ArrayList<>(TIED);
        shared.add(RENAMED_FROM);
        for (int i = 0; i < SHARED_COMMITS; i++) {
            for (String path : shared) {
                write(repo, path, "v" + i + "\n");
            }
            git(repo, "add", "-A");
            git(repo, "commit", "-q", "-m", "change " + i);
        }
        Files.move(repo.resolve(RENAMED_FROM), repo.resolve(RENAMED_TO)); // unchanged content: git sees R100
        git(repo, "add", "-A");
        git(repo, "commit", "-q", "-m", "rename");
        write(repo, RENAMED_TO, "after rename\n");
        git(repo, "add", "-A");
        git(repo, "commit", "-q", "-m", "edit after rename");
    }

    private static void write(Path repo, String path, String text) throws IOException {
        Path file = repo.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, text, StandardCharsets.UTF_8);
    }

    private static void git(Path repo, String... args) throws Exception {
        List<String> command = new ArrayList<>(List.of("git", "-c", "core.autocrlf=false", "-c", "core.quotepath=true",
                "-c", "user.name=T", "-c", "user.email=t@example.com"));
        command.addAll(List.of(args));
        Process p = new ProcessBuilder(command).directory(repo.toFile())
                .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        assertEquals(0, p.waitFor(), String.join(" ", command));
    }

    private static Path run(Path repo, Path out, List<String> args) throws IOException, InterruptedException {
        List<String> command = new ArrayList<>();
        command.add("git");
        command.addAll(args);
        Process p = new ProcessBuilder(command).directory(repo.toFile()).redirectOutput(out.toFile()).start();
        assertEquals(0, p.waitFor(), String.join(" ", command));
        return out;
    }
}
