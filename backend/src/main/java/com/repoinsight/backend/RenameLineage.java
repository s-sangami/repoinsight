package com.repoinsight.backend;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Maps (commit, raw path) to the file's current path by following git's rename records in time
 * order (docs/scoring-method.md section 3). A file split is not captured: one half is a rename,
 * the other starts a new history. That limitation is kept on purpose, for parity with risk.py.
 */
final class RenameLineage {

    private RenameLineage() {}

    /** commit -> raw path -> current path of the same file */
    static Map<String, Map<String, String>> labels(ScoringHistory history, Map<String, Set<String>> commitFiles) {
        Map<String, Integer> cur = new HashMap<>();   // path -> file id
        Map<Integer, String> label = new HashMap<>(); // file id -> latest path
        int next = 0;
        Map<String, Map<String, Integer>> mapping = new HashMap<>();

        for (String commit : history.renameOrder()) {
            Map<String, Integer> oldLid = new HashMap<>();
            for (ScoringHistory.Rename rename : history.renames().getOrDefault(commit, List.of())) {
                Integer lid = cur.remove(rename.oldPath());
                if (lid == null) {
                    lid = next++;
                }
                oldLid.put(rename.oldPath(), lid);
                cur.put(rename.newPath(), lid);
                label.put(lid, rename.newPath());
            }
            for (String p : commitFiles.getOrDefault(commit, Set.of())) {
                Integer lid = oldLid.get(p);
                if (lid == null) {
                    lid = cur.get(p);
                    if (lid == null) {
                        lid = next++;
                        cur.put(p, lid);
                        label.put(lid, p);
                    }
                }
                mapping.computeIfAbsent(commit, k -> new HashMap<>()).put(p, lid);
            }
        }

        // labels are read at the end, so every row gets the file's CURRENT path
        Map<String, Map<String, String>> result = new HashMap<>();
        mapping.forEach((commit, byPath) -> {
            Map<String, String> resolved = new HashMap<>();
            byPath.forEach((path, lid) -> resolved.put(path, label.get(lid)));
            result.put(commit, resolved);
        });
        return result;
    }
}
