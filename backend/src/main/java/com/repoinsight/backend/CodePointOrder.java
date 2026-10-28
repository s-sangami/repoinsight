package com.repoinsight.backend;

import java.util.Comparator;

/**
 * Orders strings by Unicode code point, like Python's str comparison: case-sensitive, with no
 * locale, collation or normalization. String.compareTo compares UTF-16 code units instead, which
 * puts a character above U+FFFF (a surrogate pair, D800..DFFF) before U+E000..U+FFFF.
 */
public final class CodePointOrder {

    public static final Comparator<String> INSTANCE = CodePointOrder::compare;

    private CodePointOrder() {}

    public static int compare(String a, String b) {
        int i = 0;
        int j = 0;
        while (i < a.length() && j < b.length()) {
            int ca = a.codePointAt(i);
            int cb = b.codePointAt(j);
            if (ca != cb) {
                return Integer.compare(ca, cb);
            }
            i += Character.charCount(ca);
            j += Character.charCount(cb);
        }
        // one string is a prefix of the other: the shorter one comes first
        return Boolean.compare(i < a.length(), j < b.length());
    }
}
