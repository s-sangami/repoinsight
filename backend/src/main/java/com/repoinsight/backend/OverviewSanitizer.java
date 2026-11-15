package com.repoinsight.backend;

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

    private OverviewSanitizer() {}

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
