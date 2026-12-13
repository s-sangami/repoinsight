package com.repoinsight.backend;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import tools.jackson.databind.JsonNode;

/**
 * Builds the model-free parts of the onboarding guide from a stored scoring result: the riskiest
 * files, who to ask about them, and the Markdown that presents them. Numbers and names are copied
 * from the result; nothing here is generated.
 */
final class OnboardingGuideBuilder {

    static final int MAX_RISKY_FILES = 10;
    static final int MAX_ASK = 5;
    private static final int MAX_REASONS = 3;

    static final String NOTE = "The overview is AI-generated and may be inaccurate. Risk scores, owners and "
            + "file lists are computed from git history, not written by a model.";

    private OnboardingGuideBuilder() {}

    /** The top files by risk, highest first. Ties keep the order of the stored result. */
    static List<OnboardingResponse.RiskyFile> riskyFiles(JsonNode result, int limit) {
        return riskyFiles(result, limit, java.util.Set.of());
    }

    /**
     * As above, leaving out the repo's muted files (exact paths, the same setting the PR check uses),
     * both as entries and as co-changed partners.
     */
    static List<OnboardingResponse.RiskyFile> riskyFiles(JsonNode result, int limit, java.util.Set<String> muted) {
        return riskyFiles(result, limit, muted, p -> false);
    }

    /** As above, also leaving out test paths (the same weights.json rule indexing and scoring use). */
    static List<OnboardingResponse.RiskyFile> riskyFiles(JsonNode result, int limit, java.util.Set<String> muted,
                                                         java.util.function.Predicate<String> isTestPath) {
        List<OnboardingResponse.RiskyFile> files = new ArrayList<>();
        for (JsonNode f : result.path("files")) {
            String path = f.path("path").asString("");
            if (path.isEmpty() || muted.contains(path) || isTestPath.test(path) || !f.path("riskScore").isNumber()) {
                continue;
            }
            files.add(new OnboardingResponse.RiskyFile(
                    path,
                    f.path("riskScore").asDouble(),
                    f.path("riskLevel").asString("").toLowerCase(Locale.ROOT),
                    f.path("reliable").asBoolean(true),
                    strings(f.path("reasons")),
                    RepoChunker.topOwner(f),
                    owners(f.path("ownership")),
                    strings(f.path("coChanged")).stream().filter(c -> !muted.contains(c)).toList()));
        }
        files.sort(Comparator.comparingDouble(OnboardingResponse.RiskyFile::riskScore).reversed()); // stable
        return List.copyOf(files.subList(0, Math.min(limit, files.size())));
    }

    /**
     * Owners of those files, most files first, then by name. Each file counts once, for its top owner
     * (never "Others", a bot or the bots-only placeholder).
     */
    static List<OnboardingResponse.WhoToAsk> whoToAsk(List<OnboardingResponse.RiskyFile> files, int limit) {
        Map<String, List<String>> byOwner = new LinkedHashMap<>();
        for (OnboardingResponse.RiskyFile f : files) {
            if (f.topOwner() != null) {
                byOwner.computeIfAbsent(f.topOwner(), k -> new ArrayList<>()).add(f.path());
            }
        }
        return byOwner.entrySet().stream()
                .sorted(Comparator.<Map.Entry<String, List<String>>>comparingInt(e -> -e.getValue().size())
                        .thenComparing(e -> e.getKey().toLowerCase(Locale.ROOT))
                        .thenComparing(Map.Entry::getKey))
                .limit(limit)
                .map(e -> new OnboardingResponse.WhoToAsk(e.getKey(), List.copyOf(e.getValue())))
                .toList();
    }

    /** The guide of a repo that has a scored result but no index run: no overview, a note saying so. */
    static String markdownNotIndexed(String repo, List<OnboardingResponse.RiskyFile> files,
                                     List<OnboardingResponse.WhoToAsk> ask) {
        return markdown(repo, null, files, ask).replace(
                "_No overview is available for this repository yet._",
                "_This repository is not indexed yet, so there is no overview. The risky files and owners below "
                        + "come from its latest analysis._");
    }

    static String markdown(String repo, String overview, List<OnboardingResponse.RiskyFile> files,
                           List<OnboardingResponse.WhoToAsk> ask) {
        StringBuilder md = new StringBuilder("# Onboarding guide for ").append(repo).append("\n\n");

        md.append("## Overview\n\n");
        md.append(overview == null || overview.isBlank()
                ? "_No overview is available for this repository yet._" : overview.strip()).append("\n\n");

        md.append("## Files that need extra care\n\n");
        if (files.isEmpty()) {
            md.append("_No scored files were found._\n\n");
        } else {
            md.append("Risk comes from the repository's git history (how often a file changes, how concentrated its ")
                    .append("ownership is, and how tightly it is coupled to other files). It points at areas of ")
                    .append("concern, not guaranteed bugs.\n\n");
            for (int i = 0; i < files.size(); i++) {
                OnboardingResponse.RiskyFile f = files.get(i);
                md.append(i + 1).append(". ").append(code(f.path())).append(" - risk ")
                        .append(number(f.riskScore()));
                if (!f.riskLevel().isEmpty()) {
                    md.append(" (").append(f.riskLevel()).append(')');
                }
                md.append('.');
                if (!f.reliable()) {
                    md.append(" Little history, so the score is less reliable.");
                }
                List<String> reasons = f.reasons().subList(0, Math.min(MAX_REASONS, f.reasons().size()));
                if (!reasons.isEmpty()) {
                    md.append(' ').append(String.join("; ", reasons)).append('.');
                }
                if (f.topOwner() != null) {
                    f.ownership().stream().filter(o -> o.author().equals(f.topOwner())).findFirst().ifPresent(o ->
                            md.append(" Top owner: ").append(o.author()).append(" (")
                                    .append(number(o.percent())).append("%).")); // percent is out of 100
                }
                md.append('\n');
            }
            md.append('\n');
        }

        md.append("## Who to ask\n\n");
        if (ask.isEmpty()) {
            md.append("_No clear owners were found for these files._\n\n");
        } else {
            for (OnboardingResponse.WhoToAsk a : ask) {
                md.append("- **").append(a.author()).append("**: ");
                List<String> paths = new ArrayList<>();
                a.files().forEach(p -> paths.add(code(p)));
                md.append(String.join(", ", paths)).append('\n');
            }
            md.append('\n');
        }

        md.append("---\n\n_").append(NOTE).append("_\n");
        return md.toString();
    }

    private static List<String> strings(JsonNode array) {
        List<String> out = new ArrayList<>();
        for (JsonNode n : array) {
            String s = n.asString("");
            if (!s.isEmpty()) {
                out.add(s);
            }
        }
        return List.copyOf(out);
    }

    private static List<OnboardingResponse.Owner> owners(JsonNode array) {
        List<OnboardingResponse.Owner> out = new ArrayList<>();
        for (JsonNode o : array) {
            String author = o.path("author").asString("");
            if (!author.isEmpty()) {
                out.add(new OnboardingResponse.Owner(author, o.path("percent").asDouble(0)));
            }
        }
        return List.copyOf(out);
    }

    /** A path as inline code; a backtick in a name would end the span early. */
    private static String code(String path) {
        return '`' + path.replace('`', '\'') + '`';
    }

    /** 81.2 stays 81.2 and 62.0 prints as 62. */
    private static String number(double d) {
        return d == Math.rint(d) ? String.valueOf((long) d) : String.format(Locale.ROOT, "%.1f", d);
    }
}
