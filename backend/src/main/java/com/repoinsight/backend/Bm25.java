package com.repoinsight.backend;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Okapi BM25 over code chunks, a port of search.py's BM25 and tokenizer so the Java endpoint ranks
 * like the Python reference. Each document is the chunk's file path (slashes and dots as spaces)
 * plus its text; identifiers are indexed whole and split on snake_case and camelCase.
 */
public final class Bm25 {

    static final double K1 = 1.5;
    static final double B = 0.75;

    private static final Pattern WORD = Pattern.compile("\\w+", Pattern.UNICODE_CHARACTER_CLASS);
    private static final Pattern CAMEL = Pattern.compile("[A-Z]+(?![a-z])|[A-Z]?[a-z]+|[0-9]+");
    private static final Set<String> QUERY_STOPWORDS = Set.of(("a an and are as at be by can do does for from how i in "
            + "is it its of on or so that the their then there these this to was what when where which who why will "
            + "with without get gets got use used uses using").split(" "));

    private final int n;
    private final double[] norm;
    private final Map<String, int[]> postingDocs = new HashMap<>();
    private final Map<String, int[]> postingTf = new HashMap<>();

    /** {@code files} and {@code texts} are parallel, in index order. */
    public Bm25(List<String> files, List<String> texts) {
        n = files.size();
        double[] lengths = new double[n];
        List<Map<String, Integer>> counts = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            List<String> terms = tokenize(files.get(i).replace("/", " ").replace(".", " ") + " " + texts.get(i));
            lengths[i] = terms.size();
            Map<String, Integer> tf = new LinkedHashMap<>();
            for (String t : terms) {
                tf.merge(t, 1, Integer::sum);
            }
            counts.add(tf);
        }
        double mean = 0;
        for (double l : lengths) {
            mean += l;
        }
        mean = n == 0 ? 0 : mean / n;
        norm = new double[n];
        for (int i = 0; i < n; i++) {
            norm[i] = K1 * (1 - B + B * lengths[i] / Math.max(mean, 1e-9));
        }
        Map<String, List<int[]>> post = new HashMap<>();
        for (int i = 0; i < n; i++) {
            for (Map.Entry<String, Integer> e : counts.get(i).entrySet()) {
                post.computeIfAbsent(e.getKey(), k -> new ArrayList<>()).add(new int[] {i, e.getValue()});
            }
        }
        for (Map.Entry<String, List<int[]>> e : post.entrySet()) {
            List<int[]> rows = e.getValue();
            int[] docs = new int[rows.size()];
            int[] tfs = new int[rows.size()];
            for (int j = 0; j < docs.length; j++) {
                docs[j] = rows.get(j)[0];
                tfs[j] = rows.get(j)[1];
            }
            postingDocs.put(e.getKey(), docs);
            postingTf.put(e.getKey(), tfs);
        }
    }

    /** Lower-case terms: each identifier whole, plus its snake_case / camelCase parts. */
    static List<String> tokenize(String text) {
        List<String> terms = new ArrayList<>();
        Matcher words = WORD.matcher(text);
        while (words.find()) {
            String word = words.group();
            String whole = word.toLowerCase(Locale.ROOT);
            List<String> parts = new ArrayList<>();
            Matcher m = CAMEL.matcher(word.replace("_", " "));
            while (m.find()) {
                parts.add(m.group().toLowerCase(Locale.ROOT));
            }
            terms.add(whole);
            if (!(parts.size() == 1 && parts.get(0).equals(whole))) {
                terms.addAll(parts);
            }
        }
        return terms;
    }

    static List<String> queryTerms(String query) {
        List<String> out = new ArrayList<>();
        for (String t : tokenize(query)) {
            if (!QUERY_STOPWORDS.contains(t) && t.codePointCount(0, t.length()) > 1) {
                out.add(t);
            }
        }
        return out;
    }

    /** One score per chunk, in index order. */
    public double[] scores(String query) {
        double[] out = new double[n];
        for (String term : new LinkedHashSet<>(queryTerms(query))) {
            int[] docs = postingDocs.get(term);
            if (docs == null) {
                continue;
            }
            int[] tfs = postingTf.get(term);
            double idf = Math.log(1 + (n - docs.length + 0.5) / (docs.length + 0.5));
            for (int j = 0; j < docs.length; j++) {
                double tf = tfs[j];
                out[docs[j]] += idf * tf * (K1 + 1) / (tf + norm[docs[j]]);
            }
        }
        return out;
    }
}
