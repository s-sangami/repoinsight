package com.repoinsight.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import tools.jackson.databind.json.JsonMapper;

/** withPinnedCheckout against a real git repo in a temp dir (needs git on the PATH). */
class PinnedCheckoutTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final RepoUrl REPO = new RepoUrl("acme", "widget");

    @TempDir Path temp;
    private Path clone;
    private Path work;
    private AnalysisRunner runner;
    private String sha1;
    private String sha2;

    private String git(Path dir, String... args) throws IOException, InterruptedException {
        List<String> cmd = new ArrayList<>(List.of("git", "-c", "user.name=t", "-c", "user.email=t@example.com",
                "-c", "commit.gpgsign=false", "-c", "core.autocrlf=false"));
        cmd.addAll(List.of(args));
        Process p = new ProcessBuilder(cmd).directory(dir.toFile()).redirectErrorStream(true).start();
        String out = new String(p.getInputStream().readAllBytes());
        assertEquals(0, p.waitFor(), "git " + String.join(" ", args) + ": " + out);
        return out.trim();
    }

    @BeforeEach
    void setUp() throws Exception {
        try {
            assumeTrue(new ProcessBuilder("git", "--version").start().waitFor() == 0, "git is not available");
        } catch (IOException e) {
            assumeTrue(false, "git is not available");
        }
        Path repos = temp.resolve("repos");
        work = temp.resolve("work");
        clone = repos.resolve("acme").resolve("widget");
        Files.createDirectories(clone);
        git(clone, "init", "-q");
        Files.writeString(clone.resolve("a.py"), "version = 1\n");
        git(clone, "add", ".");
        git(clone, "commit", "-q", "-m", "one");
        sha1 = git(clone, "rev-parse", "HEAD");
        Files.writeString(clone.resolve("a.py"), "version = 2\n");
        git(clone, "commit", "-q", "-am", "two");
        sha2 = git(clone, "rev-parse", "HEAD");

        AnalysisProperties props = new AnalysisProperties("python", "../risk.py", "../extract_commits.py", "git",
                repos.toString(), work.toString(), 500, 15000, Duration.ofMinutes(2), 2, 20, Duration.ofHours(1),
                52428800L, 12, AnalysisProperties.Scorer.PYTHON, "../config/weights.json", 5);
        runner = new AnalysisRunner(props, new ProcessRunner(), JSON, new JavaScorer(props, JSON));
    }

    /** Windows git applies core.autocrlf to checkouts; compare content, not line endings. */
    private static String read(Path p) throws IOException {
        return Files.readString(p).replace("\r\n", "\n");
    }

    private long worktrees() throws Exception {
        return git(clone, "worktree", "list").lines().count();
    }

    private long leftovers() throws IOException {
        if (!Files.exists(work)) {
            return 0;
        }
        try (Stream<Path> s = Files.list(work)) {
            return s.count();
        }
    }

    @Test
    void checksOutExactlyThePinnedCommitEvenWhenTheCacheMovesOn() throws Exception {
        String seen = runner.withPinnedCheckout(REPO, sha1, root -> {
            String before = read(root.resolve("a.py"));
            // the next analysis resets the cached clone to its newest commit while we are still reading
            try {
                git(clone, "reset", "-q", "--hard", sha2);
            } catch (InterruptedException e) {
                throw e;
            }
            return before + "|" + read(root.resolve("a.py"));
        });

        assertEquals("version = 1\n|version = 1\n", seen);
        assertEquals("version = 2\n", read(clone.resolve("a.py"))); // the cache did move
    }

    @Test
    void removesTheCheckoutAndItsGitMetadataAfterwards() throws Exception {
        Path[] used = new Path[1];
        runner.withPinnedCheckout(REPO, sha1, root -> {
            used[0] = root;
            assertTrue(Files.isRegularFile(root.resolve("a.py")));
            return null;
        });

        assertFalse(Files.exists(used[0]));
        assertEquals(1, worktrees()); // only the main working tree is left registered
        assertEquals(0, leftovers());
    }

    @Test
    void cleansUpWhenTheActionFails() throws Exception {
        assertThrows(AnalysisException.class, () -> runner.withPinnedCheckout(REPO, sha1, root -> {
            throw new IOException("disk on fire");
        }));

        assertEquals(1, worktrees());
        assertEquals(0, leftovers());
    }

    @Test
    void anUnknownCommitFailsWithoutLeavingAnythingBehind() throws Exception {
        AnalysisException e = assertThrows(AnalysisException.class,
                () -> runner.withPinnedCheckout(REPO, "f".repeat(40), root -> "unreachable"));

        assertEquals(ErrorCode.INTERNAL_ERROR, e.code());
        assertEquals(1, worktrees());
        assertEquals(0, leftovers());
    }

    @Test
    void rejectsAShaThatIsNotAFullHexObjectId() {
        AnalysisException e = assertThrows(AnalysisException.class,
                () -> runner.withPinnedCheckout(REPO, "HEAD; rm -rf /", root -> "no"));

        assertEquals(ErrorCode.BAD_PARAMETER, e.code());
    }
}
