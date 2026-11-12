package com.repoinsight.backend;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The frontend response (docs/api-contract.md section 4): the summary over every scored file, and
 * the files cut to maxFilesReturned.
 *
 * <p>Order of the returned files: riskScore (1 decimal) descending, then churn descending, then
 * path ascending by Unicode code point. risk.py and the contract stop at the path; the churn step
 * is new here.
 */
final class FrontendResultBuilder {

    private FrontendResultBuilder() {}

    static final Comparator<FileScorer.ScoredFile> RETURN_ORDER = Comparator
            .<FileScorer.ScoredFile>comparingDouble(f -> -f.risk())
            .thenComparingInt(f -> -f.churn())
            .thenComparing(FileScorer.ScoredFile::path, CodePointOrder.INSTANCE);

    static Map<String, Object> build(FileScorer.Result result, ScoringConfig cfg, String repo,
                                     int months, Instant analyzedAt) {
        List<FileScorer.ScoredFile> all = result.files();
        List<String> window = window(result.lastMonth(), all.isEmpty() ? 0 : months);

        int high = 0;
        int medium = 0;
        int low = 0;
        int unreliable = 0;
        BigDecimal sum = BigDecimal.ZERO;
        for (FileScorer.ScoredFile f : all) {
            switch (FileScorer.level(f.risk(), cfg)) {
                case "high" -> high++;
                case "medium" -> medium++;
                default -> low++;
            }
            if (!f.reliable()) {
                unreliable++;
            }
            sum = sum.add(new BigDecimal(f.riskRaw()));
        }
        Map<String, Object> summary = new LinkedHashMap<>();
        // mean of the UNROUNDED risk. The sum is exact (like math.fsum): Python's sum() is naive up to 3.11
        // and compensated from 3.12, and all of them agree unless the mean sits on a rounding edge.
        summary.put("filesScored", all.size());
        summary.put("filesReturned", Math.min(all.size(), cfg.maxFilesReturned()));
        summary.put("high", high);
        summary.put("medium", medium);
        summary.put("low", low);
        summary.put("unreliable", unreliable);
        summary.put("averageRisk", all.isEmpty() ? 0.0 : PyRound.round(sum.doubleValue() / all.size(), 1));

        List<Map<String, Object>> files = new ArrayList<>();
        all.stream().sorted(RETURN_ORDER).limit(cfg.maxFilesReturned()).forEach(f -> {
            Map<String, Object> file = new LinkedHashMap<>();
            file.put("path", f.path());
            file.put("riskScore", f.risk());
            file.put("riskLevel", FileScorer.level(f.risk(), cfg));
            file.put("reliable", f.reliable());
            file.put("reasons", f.reasons());
            file.put("churnHistory", window.stream().map(m -> {
                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("month", m);
                entry.put("commits", f.commitsPerMonth().getOrDefault(m, 0));
                return entry;
            }).toList());
            file.put("ownership", f.owners().stream().map(o -> {
                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("author", o.name());
                entry.put("percent", o.percent());
                return entry;
            }).toList());
            file.put("coChanged", f.coChanged());
            files.add(file);
        });

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("repo", repo);
        body.put("analyzedAt", analyzedAt.truncatedTo(ChronoUnit.SECONDS).toString());
        body.put("summary", summary);
        body.put("files", files);
        return body;
    }

    /** The last {@code months} calendar months ending at lastMonth ("YYYY-MM"), oldest first. */
    private static List<String> window(String lastMonth, int months) {
        List<String> window = new ArrayList<>();
        if (months > 0) {
            int y = Integer.parseInt(lastMonth.substring(0, 4));
            int m = Integer.parseInt(lastMonth.substring(5, 7));
            for (int i = 0; i < months; i++) {
                window.add(String.format(Locale.ROOT, "%04d-%02d", y, m));
                if (m == 1) {
                    y--;
                    m = 12;
                } else {
                    m--;
                }
            }
        }
        Collections.reverse(window);
        return window;
    }
}
