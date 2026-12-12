package com.repoinsight.backend;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

import tools.jackson.databind.JsonNode;

/**
 * Builds the model-free parts of the onboarding response from a stored scoring result: the riskiest
 * files and who to ask about them. Numbers and names are copied from the result; nothing is generated.
 */
final class OnboardingGuideBuilder {

    static final int MAX_RISKY_FILES = 10;
    static final int MAX_ASK = 5;

    private OnboardingGuideBuilder() {}

    /** A risky file with its top owner, which {@code whoToAsk} needs but the response does not show per file. */
    record Picked(OnboardingResponse.RiskyFile file, String owner, double ownerPercent) {}

    /**
     * The top files by risk, highest first (ties keep the stored order), leaving out the repo's muted
     * files (exact paths, as in the PR check) and test paths (the same rule as indexing and scoring).
     */
    static List<Picked> riskyFiles(JsonNode result, int limit, Set<String> muted, Predicate<String> isTestPath) {
        List<Picked> files = new ArrayList<>();
        for (JsonNode f : result.path("files")) {
            String path = f.path("path").asString("");
            if (path.isEmpty() || muted.contains(path) || isTestPath.test(path) || !f.path("riskScore").isNumber()) {
                continue;
            }
            String owner = RepoChunker.topOwner(f);
            files.add(new Picked(
                    new OnboardingResponse.RiskyFile(path, f.path("riskScore").asDouble(),
                            f.path("riskLevel").asString("").toLowerCase(Locale.ROOT)),
                    owner, owner == null ? 0 : percentOf(f.path("ownership"), owner)));
        }
        files.sort(Comparator.comparingDouble((Picked p) -> p.file().riskScore()).reversed()); // stable
        return List.copyOf(files.subList(0, Math.min(limit, files.size())));
    }

    /**
     * Owners of those files, most files first, then by name. Each file counts once, for its top owner
     * (never "Others", a bot or the bots-only placeholder).
     */
    static List<OnboardingResponse.WhoToAsk> whoToAsk(List<Picked> files, int limit) {
        Map<String, List<Picked>> byOwner = new LinkedHashMap<>();
        for (Picked p : files) {
            if (p.owner() != null) {
                byOwner.computeIfAbsent(p.owner(), k -> new ArrayList<>()).add(p);
            }
        }
        return byOwner.entrySet().stream()
                .sorted(Comparator.<Map.Entry<String, List<Picked>>>comparingInt(e -> -e.getValue().size())
                        .thenComparing(e -> e.getKey().toLowerCase(Locale.ROOT))
                        .thenComparing(Map.Entry::getKey))
                .limit(limit)
                .map(e -> new OnboardingResponse.WhoToAsk(e.getKey(),
                        Math.round(e.getValue().stream().mapToDouble(Picked::ownerPercent).average().orElse(0) * 10) / 10.0,
                        e.getValue().stream().map(p -> p.file().file()).toList()))
                .toList();
    }

    private static double percentOf(JsonNode ownership, String author) {
        for (JsonNode o : ownership) {
            if (author.equals(o.path("author").asString(""))) {
                return o.path("percent").asDouble(0);
            }
        }
        return 0;
    }
}
