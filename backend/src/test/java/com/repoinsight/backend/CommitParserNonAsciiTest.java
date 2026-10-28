package com.repoinsight.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import org.eclipse.jgit.api.Git;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The JGit-based CommitParser (used by ingest) must report non-ASCII paths as they are stored, not
 * quoted or escaped the way the git CLI does by default. Paths are written with \\u escapes so the
 * test does not depend on the source file encoding.
 */
class CommitParserNonAsciiTest {

    private static final String CAFE = "café/日本語.py";      // café/日本語.py
    private static final String EMOJI = "src/😀.py";                 // a character above U+FFFF
    private static final String FULLWIDTH_Z = "src/ｚ.py";                 // ｚ
    private static final String ASCII = "src/plain.py";

    @Test
    void addedModifiedAndDeletedNonAsciiPathsKeepTheirNames(@TempDir Path dir) throws Exception {
        try (Git git = Git.init().setDirectory(dir.toFile()).setInitialBranch("main").call()) {
            for (String path : List.of(CAFE, EMOJI, FULLWIDTH_Z, ASCII)) {
                write(dir, path, "one\n");
            }
            commit(git, "add");

            write(dir, CAFE, "two\n");
            commit(git, "modify");

            Files.delete(dir.resolve(EMOJI));
            commit(git, "delete");
        }

        List<CommitInfo> commits = new CommitParser().parse(dir.toFile()); // newest first
        assertEquals(3, commits.size());
        assertEquals(Set.of(EMOJI), Set.copyOf(commits.get(0).files()), "a deleted file is listed under its old path");
        assertEquals(Set.of(CAFE), Set.copyOf(commits.get(1).files()));
        assertEquals(Set.of(CAFE, EMOJI, FULLWIDTH_Z, ASCII), Set.copyOf(commits.get(2).files()));
    }

    private static void write(Path dir, String path, String text) throws IOException {
        Path file = dir.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, text, StandardCharsets.UTF_8);
    }

    private static void commit(Git git, String message) throws Exception {
        git.add().addFilepattern(".").call();
        git.add().setUpdate(true).addFilepattern(".").call(); // also stage deletions
        git.commit().setMessage(message).setAuthor("Ann", "ann@example.com")
                .setCommitter("Ann", "ann@example.com").call();
    }
}
