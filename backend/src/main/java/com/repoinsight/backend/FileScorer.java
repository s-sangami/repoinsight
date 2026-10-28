package com.repoinsight.backend;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Port of risk.py's score(): churn, ownership and coupling per source file, the 0..100 risk, its
 * level and the reasons (docs/scoring-method.md). Every constant that is a weight, threshold or
 * exclusion rule comes from {@link ScoringConfig}; the few that risk.py also hard-codes are named
 * below. Arithmetic keeps risk.py's operation order so the doubles match.
 */
final class FileScorer {

    /** risk.py MAX_OWNERS: owners listed before the rest are folded into "Others". */
    static final int MAX_OWNERS = 5;
    /** risk.py MAX_COCHANGED: partners listed in coChanged. */
    static final int MAX_COCHANGED = 10;
    static final String OTHERS = "Others";
    static final String BOTS_ONLY = "(bots only)";

    record Owner(String name, int commits, double percent) {}

    record ScoredFile(
            String path,
            double risk,
            double riskRaw,
            int churn,
            String topOwner,
            double topShare,
            int partners,
            double churnScore,
            double ownershipScore,
            double couplingScore,
            boolean reliable,
            List<String> reasons,
            List<Owner> owners,
            Map<String, Integer> commitsPerMonth,
            List<String> coChanged) {}

    /** {@code files} is in risk.py's order: risk descending, then path by code point. */
    record Result(List<ScoredFile> files, String lastMonth) {}

    private record Partner(double jaccard, int together, String path) {}

    private FileScorer() {}

    static Result score(ScoringHistory history, ScoringConfig cfg) {
        // commit size is measured on RAW paths (a bulk rename lists old + new path)
        Map<String, Set<String>> rawFiles = new HashMap<>();
        for (ScoringHistory.CommitEntry c : history.commits()) {
            rawFiles.computeIfAbsent(c.hash(), k -> new HashSet<>()).addAll(c.files());
        }
        Map<String, Map<String, String>> labelOf = RenameLineage.labels(history, rawFiles);

        // --- scope: current paths that are source files and exist at HEAD
        Set<String> scope = new HashSet<>();
        for (ScoringHistory.CommitEntry c : history.commits()) {
            for (String raw : c.files()) {
                String f = currentPath(labelOf, c.hash(), raw);
                if (inScope(f, cfg) && history.headFiles().contains(f)) {
                    scope.add(f);
                }
            }
        }

        // --- people: identities that share an email OR a name are one person; bots are excluded
        PersonResolver people = new PersonResolver();
        for (ScoringHistory.CommitEntry c : history.commits()) {
            if (!PersonResolver.isBot(c.author(), c.email())) {
                people.merge(c.author(), c.email());
            }
        }

        // --- per-commit facts
        Map<String, Set<String>> commitFiles = new HashMap<>();             // files, as current paths
        Map<String, String> commitPerson = new HashMap<>();                 // non-bot commits only
        Map<String, Map<String, Integer>> names = new HashMap<>();          // person -> author string -> rows
        Map<String, String> commitMonth = new HashMap<>();
        for (ScoringHistory.CommitEntry c : history.commits()) {
            boolean bot = PersonResolver.isBot(c.author(), c.email());
            String person = bot ? null : people.person(c.email());
            if (person != null) {
                commitPerson.put(c.hash(), person);
            }
            commitMonth.put(c.hash(), month(c.epochSeconds()));
            Set<String> files = commitFiles.computeIfAbsent(c.hash(), k -> new HashSet<>());
            for (String raw : c.files()) {
                files.add(currentPath(labelOf, c.hash(), raw));
                if (person != null) {
                    names.computeIfAbsent(person, k -> new HashMap<>()).merge(c.author(), 1, Integer::sum);
                }
            }
        }

        // --- churn and ownership input (per scored file)
        Map<String, Set<String>> fileCommits = new HashMap<>();
        commitFiles.forEach((commit, files) -> {
            for (String f : files) {
                if (scope.contains(f)) {
                    fileCommits.computeIfAbsent(f, k -> new HashSet<>()).add(commit);
                }
            }
        });

        // --- coupling: partners per file, among scored files only, from commits of a sane size
        Map<String, Integer> pair = new HashMap<>();   // "a\0b" with a < b by code point
        Map<String, Integer> commitsWithPartners = new HashMap<>();
        commitFiles.forEach((commit, files) -> {
            if (rawFiles.get(commit).size() > cfg.maxFilesPerCommit()) {
                return;
            }
            List<String> kept = new ArrayList<>();
            for (String f : files) {
                if (scope.contains(f)) {
                    kept.add(f);
                }
            }
            kept.sort(CodePointOrder.INSTANCE);
            for (String f : kept) {
                commitsWithPartners.merge(f, 1, Integer::sum);
            }
            for (int i = 0; i < kept.size(); i++) {
                for (int j = i + 1; j < kept.size(); j++) {
                    pair.merge(kept.get(i) + "\0" + kept.get(j), 1, Integer::sum);
                }
            }
        });
        Map<String, Integer> partners = new HashMap<>();
        Map<String, List<Partner>> strongest = new HashMap<>();
        pair.forEach((key, n) -> {
            if (n >= cfg.minCoChangeSupport()) {
                int cut = key.indexOf('\0');
                String a = key.substring(0, cut);
                String b = key.substring(cut + 1);
                partners.merge(a, 1, Integer::sum);
                partners.merge(b, 1, Integer::sum);
                double j = n / (double) (commitsWithPartners.get(a) + commitsWithPartners.get(b) - n);
                strongest.computeIfAbsent(a, k -> new ArrayList<>()).add(new Partner(j, n, b));
                strongest.computeIfAbsent(b, k -> new ArrayList<>()).add(new Partner(j, n, a));
            }
        });

        List<Integer> churnValues = new ArrayList<>();
        fileCommits.forEach((f, cs) -> churnValues.add(cs.size()));
        double churnCap = Math.max(cap(churnValues, cfg.capPercentile()), 1);
        List<Integer> partnerValues = new ArrayList<>();
        for (String f : scope) {
            partnerValues.add(partners.getOrDefault(f, 0));
        }
        double partnerCap = Math.max(cap(partnerValues, cfg.capPercentile()), 1);

        String lastMonth = Collections.max(commitMonth.values().isEmpty() ? List.of("") : commitMonth.values());

        List<ScoredFile> out = new ArrayList<>();
        fileCommits.forEach((f, cs) -> {
            Map<String, Integer> owners = new HashMap<>();
            for (String c : cs) {
                String person = commitPerson.get(c);
                if (person != null) {
                    owners.merge(person, 1, Integer::sum);
                }
            }
            int nOwned = owners.values().stream().mapToInt(Integer::intValue).sum();
            List<Owner> ownerList = new ArrayList<>();
            double topShare = 0.0;
            String topName = BOTS_ONLY;
            if (nOwned > 0) {
                // tie-breaker: highest share, then most commits, then name by code point
                // (share and commits rank the same within one file; the name makes it deterministic)
                List<Map.Entry<String, Integer>> ranked = new ArrayList<>(owners.entrySet());
                Map<String, String> display = new HashMap<>();
                owners.keySet().forEach(p -> display.put(p, displayName(names.get(p))));
                ranked.sort(Comparator
                        .<Map.Entry<String, Integer>>comparingInt(e -> -e.getValue())
                        .thenComparing(e -> display.get(e.getKey()), CodePointOrder.INSTANCE));
                Map.Entry<String, Integer> top = ranked.get(0);
                topShare = top.getValue() / (double) nOwned;
                topName = display.get(top.getKey());
                for (int i = 0; i < Math.min(MAX_OWNERS, ranked.size()); i++) {
                    Map.Entry<String, Integer> e = ranked.get(i);
                    ownerList.add(new Owner(display.get(e.getKey()), e.getValue(),
                            PyRound.round(100.0 * e.getValue() / nOwned, 1)));
                }
                int rest = 0;
                for (int i = MAX_OWNERS; i < ranked.size(); i++) {
                    rest += ranked.get(i).getValue();
                }
                if (rest > 0) {
                    ownerList.add(new Owner(OTHERS, rest, PyRound.round(100.0 * rest / nOwned, 1)));
                }
            }

            Map<String, Integer> perMonth = new HashMap<>();
            for (String c : cs) {
                perMonth.merge(commitMonth.get(c), 1, Integer::sum);
            }
            List<String> coChanged = strongest.getOrDefault(f, List.of()).stream()
                    .sorted(Comparator.comparingDouble((Partner p) -> -p.jaccard())
                            .thenComparingInt(p -> -p.together())
                            .thenComparing(Partner::path, CodePointOrder.INSTANCE))
                    .limit(MAX_COCHANGED)
                    .map(Partner::path)
                    .toList();

            int churn = cs.size();
            int partnerCount = partners.getOrDefault(f, 0);
            double sChurn = Math.min(1.0, churn / churnCap);
            double sOwn = topShare * Math.min(1.0, nOwned / (double) cfg.ownershipFadeInCommits());
            double sCoup = Math.min(1.0, partnerCount / partnerCap);
            double riskRaw =
                    100 * (cfg.churnWeight() * sChurn + cfg.ownershipWeight() * sOwn + cfg.couplingWeight() * sCoup);
            double risk = PyRound.round(riskRaw, 1);
            double topShare3 = PyRound.round(topShare, 3);
            double churnScore = PyRound.round(sChurn, 3);
            double ownershipScore = PyRound.round(sOwn, 3);
            double couplingScore = PyRound.round(sCoup, 3);

            out.add(new ScoredFile(f, risk, riskRaw, churn, topName, topShare3, partnerCount,
                    churnScore, ownershipScore, couplingScore,
                    churn >= cfg.minCommitsForReliableScore(),
                    reasons(cfg, churn, churnScore, topShare3, couplingScore, partnerCount),
                    ownerList, perMonth, coChanged));
        });
        out.sort(Comparator.<ScoredFile>comparingDouble(r -> -r.risk()).thenComparing(ScoredFile::path, CodePointOrder.INSTANCE));
        return new Result(out, lastMonth);
    }

    /** "high", "medium" or "low", from the rounded risk. */
    static String level(double risk, ScoringConfig cfg) {
        return risk >= cfg.highRisk() ? "high" : risk >= cfg.mediumRisk() ? "medium" : "low";
    }

    private static List<String> reasons(ScoringConfig cfg, int churn, double churnScore, double topShare,
                                        double couplingScore, int partners) {
        List<String> out = new ArrayList<>();
        if (churnScore >= cfg.reasonThreshold()) {
            out.add("High churn: " + churn + " commits");
        }
        if (topShare >= cfg.ownershipReasonShare()) {
            out.add("Top owner has " + PyRound.fixed0(topShare * 100) + "% of commits");
        }
        if (couplingScore >= cfg.reasonThreshold()) {
            out.add("Changes with " + partners + " other files");
        }
        if (churn < cfg.minCommitsForReliableScore()) {
            out.add("Limited history: " + churn + " commits");
        }
        return out;
    }

    /** The value at the cap percentile of the sorted values, with no interpolation. */
    private static double cap(List<Integer> values, double percentile) {
        if (values.isEmpty()) {
            return 1.0;
        }
        List<Integer> sorted = new ArrayList<>(values);
        Collections.sort(sorted);
        return sorted.get(PyRound.percentileIndex(percentile, sorted.size()));
    }

    /** A person's most-used author name; ties go to the first in code-point order. */
    private static String displayName(Map<String, Integer> counts) {
        return counts.entrySet().stream()
                .min(Comparator.<Map.Entry<String, Integer>>comparingInt(e -> -e.getValue())
                        .thenComparing(Map.Entry::getKey, CodePointOrder.INSTANCE))
                .orElseThrow().getKey();
    }

    private static String currentPath(Map<String, Map<String, String>> labelOf, String commit, String raw) {
        return labelOf.getOrDefault(commit, Map.of()).getOrDefault(raw, raw);
    }

    private static String month(long epochSeconds) {
        LocalDateTime t = LocalDateTime.ofEpochSecond(epochSeconds, 0, ZoneOffset.UTC);
        return String.format(Locale.ROOT, "%04d-%02d", t.getYear(), t.getMonthValue());
    }

    /** risk.py in_scope(): only source files, not tests, docs, vendored code or build output. */
    static boolean inScope(String path, ScoringConfig cfg) {
        String[] parts = path.toLowerCase(Locale.ROOT).split("/", -1);
        String base = parts[parts.length - 1];
        if (!cfg.sourceExtensions().contains(extension(base))) {
            return false;
        }
        for (int i = 0; i < parts.length - 1; i++) {
            if (cfg.excludedDirs().contains(parts[i])) {
                return false;
            }
        }
        for (String prefix : cfg.excludedFilePrefixes()) {
            if (base.startsWith(prefix)) return false;
        }
        for (String suffix : cfg.excludedFileSuffixes()) {
            if (base.endsWith(suffix)) return false;
        }
        return !cfg.excludedFileNames().contains(base);
    }

    /** os.path.splitext(base)[1]: a leading dot does not start an extension (".gitignore" has none). */
    private static String extension(String base) {
        int dot = base.lastIndexOf('.');
        for (int i = 0; i < dot; i++) {
            if (base.charAt(i) != '.') {
                return base.substring(dot);
            }
        }
        return "";
    }
}
