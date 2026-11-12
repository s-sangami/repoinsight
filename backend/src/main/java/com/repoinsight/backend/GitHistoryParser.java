package com.repoinsight.backend;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Parses the output of the three git commands extract_commits.py and risk.py run. All three use -z
 * (NUL-separated, so git never quotes or escapes a path, whatever core.quotepath says), and the
 * output is decoded as UTF-8 by the caller.
 */
final class GitHistoryParser {

    private static final String COMMIT_MARK = "\u001e";
    private static final String FIELD_SEP = "\u001f";

    private GitHistoryParser() {}

    /**
     * {@code git log --no-merges --no-renames --name-only -z --date-order
     * --pretty=format:%x1e%H%x1f%an%x1f%ae%x1f%at}: per commit the header, a newline, then the
     * NUL-separated paths. Commits with no file changes are skipped.
     */
    static List<ScoringHistory.CommitEntry> parseLog(String raw) {
        List<ScoringHistory.CommitEntry> commits = new ArrayList<>();
        for (String block : raw.split(COMMIT_MARK)) {
            if (strip(block, "\n\0").isEmpty()) {
                continue;
            }
            int newline = block.indexOf('\n');
            String header = strip(newline < 0 ? block : block.substring(0, newline), "\0");
            String paths = newline < 0 ? "" : block.substring(newline + 1);
            String[] head = header.split(FIELD_SEP, -1);
            if (head.length != 4) {
                throw new IllegalArgumentException("Unexpected git log header: " + header);
            }
            List<String> files = new ArrayList<>();
            for (String path : paths.split("\0")) {
                if (!path.isBlank()) {
                    files.add(path);
                }
            }
            if (files.isEmpty()) {
                continue;
            }
            commits.add(new ScoringHistory.CommitEntry(head[0], head[1], head[2], Long.parseLong(head[3]), files));
        }
        return commits;
    }

    /**
     * {@code git log --reverse --no-merges -M --name-status -z --format=@@%H}: a stream of NUL-separated
     * tokens, "@@sha" per commit, then per changed file a status token ("A", "M", "D", "R100", ...)
     * followed by one path, or by two paths (old, new) for a rename. Paths are consumed by position,
     * so a path that looks like "@@x" or "R100" is never misread.
     */
    static ScoringHistory withRenames(List<ScoringHistory.CommitEntry> commits, String raw, Set<String> headFiles) {
        List<String> order = new ArrayList<>();
        Map<String, List<ScoringHistory.Rename>> renames = new HashMap<>();
        String[] tokens = raw.split("\0", -1);
        String current = null;
        int i = 0;
        while (i < tokens.length) {
            String t = stripLeading(tokens[i++], '\n'); // git puts a newline between the header and the first status
            if (t.startsWith("@@")) {
                current = t.substring(2);
                order.add(current);
            } else if (t.startsWith("R") && current != null) {
                if (i + 1 < tokens.length) {
                    renames.computeIfAbsent(current, k -> new ArrayList<>())
                            .add(new ScoringHistory.Rename(tokens[i], tokens[i + 1]));
                }
                i += 2;
            } else if (!t.isEmpty()) {
                i++; // A, M, D, T, ...: one path follows
            }
        }
        return new ScoringHistory(commits, order, renames, headFiles);
    }

    /** {@code git ls-tree -r --name-only -z HEAD} */
    static Set<String> parseHead(String raw) {
        Set<String> files = new HashSet<>();
        for (String path : raw.split("\0")) {
            if (!path.isEmpty()) {
                files.add(path);
            }
        }
        return files;
    }

    /** Python's s.strip(chars) */
    private static String strip(String s, String chars) {
        int from = 0;
        int to = s.length();
        while (from < to && chars.indexOf(s.charAt(from)) >= 0) from++;
        while (to > from && chars.indexOf(s.charAt(to - 1)) >= 0) to--;
        return s.substring(from, to);
    }

    private static String stripLeading(String s, char c) {
        int from = 0;
        while (from < s.length() && s.charAt(from) == c) from++;
        return s.substring(from);
    }
}
