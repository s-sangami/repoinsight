package com.repoinsight.backend;

import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Makes the model-written overview safe to show: it is built from a README that anyone can write, so
 * nothing in it may turn into a live link, image or HTML in the frontend. Link and image syntax is cut
 * down to its visible text, HTML and bare URLs are removed. Plain Markdown (bold, inline code) is kept.
 * Idempotent, so it is applied both when the overview is stored and when it is served.
 */
final class OverviewSanitizer {

    /** A parenthesised link target, allowing one level of nested parentheses such as javascript:alert(1). */
    private static final String TARGET = "\\((?:[^()]|\\([^()]*\\))*\\)";
    private static final Pattern IMAGE = Pattern.compile("!\\[([^\\]]*)\\]" + TARGET);
    private static final Pattern INLINE_LINK = Pattern.compile("\\[([^\\]]*)\\]" + TARGET);
    private static final Pattern REFERENCE_LINK = Pattern.compile("\\[([^\\]]*)\\]\\[[^\\]]*\\]");
    private static final Pattern REFERENCE_DEFINITION = Pattern.compile("(?m)^[ \\t]*\\[[^\\]]+\\]:[ \\t]*\\S.*$");
    /** A tag, comment or autolink start; a lone "<" as in "a < b" is not one and stays. */
    private static final Pattern HTML = Pattern.compile("<[/!?A-Za-z][^>]*>?");
    private static final Pattern SCHEME =
            Pattern.compile("(?i)\\b(?:https?|ftp|file|mailto|javascript|data|vbscript):\\S*");
    private static final Pattern WWW = Pattern.compile("(?i)\\bwww\\.\\S+");
    private static final String REMOVED = "(link removed)";

    /**
     * A path (has a "/") or a file name with a common source or doc extension. ".js" is left out on
     * purpose so that "Node.js" is not mistaken for a file.
     */
    private static final Pattern FILE_LIKE = Pattern.compile(
            "(?<![\\w./-])(?![A-Z]+/\\d)(?:[\\w.-]+/)+[\\w.-]+|(?<![\\w./-])[\\w-]+\\.(?:py|java|md|json|ya?ml|toml|cfg|ini|sh|txt|rst)\\b");
    private static final Pattern README = Pattern.compile("(?i)readme(\\.\\w+)?");

    /** A word ending in a full stop that is an abbreviation, so the stop does not end a sentence. */
    private static final Pattern ABBREVIATION = Pattern.compile(
            "(?i)(?:^|[^\\w.])(?:e\\.g|i\\.e|etc|vs|cf|dr|mr|mrs|ms|prof|st|inc|ltd|approx)$");
    private static final Pattern SENTENCE_END = Pattern.compile("[.!?][\"')\\]*`]*(?=\\s|$)");

    private OverviewSanitizer() {}

    /**
     * The overview as stored and as served: sanitised, at most {@code OverviewGenerator.MAX_OVERVIEW_CHARS},
     * and ending on a full sentence. Null when nothing usable is left. Idempotent, so rows stored before
     * these rules existed are repaired when they are read.
     */
    static String present(String text) {
        if (text == null) {
            return null;
        }
        String s = endAtSentence(clean(text), OverviewGenerator.MAX_OVERVIEW_CHARS);
        return s.isBlank() ? null : s;
    }

    /**
     * Cuts text longer than {@code max} to {@code max}, then, if it does not end with sentence
     * punctuation, back to the last full sentence. Returns "" if there is no full sentence, so a
     * dangling fragment is never kept.
     */
    static String endAtSentence(String text, int max) {
        String s = text.strip();
        if (s.length() > max) {
            s = s.substring(0, max);
        }
        Matcher m = SENTENCE_END.matcher(s);
        int end = -1;
        while (m.find()) {
            if (!isAbbreviation(s, m.start()) || (m.end() == s.length() && endsWithEtc(s, m.start()))) {
                end = m.end();
            }
        }
        if (end == s.length()) {
            return s;
        }
        return end < 0 ? "" : s.substring(0, end).strip();
    }

    /** "etc." as the very last thing in the text is taken as the end of the sentence. */
    private static boolean endsWithEtc(String s, int dot) {
        return s.substring(Math.max(0, dot - 4), dot).toLowerCase(java.util.Locale.ROOT).matches("(?:^|.*[^\\w.])etc");
    }

    /** True if the full stop at {@code dot} closes an abbreviation such as "e.g." or "Dr." rather than a sentence. */
    private static boolean isAbbreviation(String s, int dot) {
        return s.charAt(dot) == '.' && ABBREVIATION.matcher(s.substring(Math.max(0, dot - 8), dot)).find();
    }

    /**
     * Replaces any file name or path in the model's answer that is not in the list it was given (or a
     * README), so a hostile README cannot make the overview point at files that were never shown.
     */
    static String dropUnlistedFiles(String text, List<String> listed) {
        if (text == null) {
            return null;
        }
        java.util.Set<String> allowed = new java.util.HashSet<>();
        for (String p : listed) {
            allowed.add(p.toLowerCase(Locale.ROOT));
            allowed.add(p.substring(p.lastIndexOf('/') + 1).toLowerCase(Locale.ROOT));
        }
        Matcher m = FILE_LIKE.matcher(text);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            String token = m.group().replaceAll("[.]+$", "");
            String tail = m.group().substring(token.length()); // a sentence-ending dot stays
            boolean ok = allowed.contains(token.toLowerCase(Locale.ROOT)) || README.matcher(token).matches()
                    || token.matches("(?i)(?:\\./)?readme(\\.\\w+)?");
            m.appendReplacement(out, Matcher.quoteReplacement((ok ? token : "(file name removed)") + tail));
        }
        m.appendTail(out);
        return out.toString();
    }

    /** Null stays null. */
    static String clean(String text) {
        if (text == null) {
            return null;
        }
        String s = IMAGE.matcher(text).replaceAll("$1");
        s = INLINE_LINK.matcher(s).replaceAll("$1");
        s = REFERENCE_LINK.matcher(s).replaceAll("$1");
        s = REFERENCE_DEFINITION.matcher(s).replaceAll("");
        s = HTML.matcher(s).replaceAll("");
        s = SCHEME.matcher(s).replaceAll(REMOVED);
        s = WWW.matcher(s).replaceAll(REMOVED);
        return s.replaceAll("\\n{3,}", "\n\n").strip();
    }
}
