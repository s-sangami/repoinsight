package com.repoinsight.backend;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Identity merging from ownership.py and risk.py: two author identities are the same person when
 * they share an email or a name. Bots are recognised by name or email.
 *
 * <p>The bot hints and the noreply pattern are not in config/weights.json; they mirror
 * ownership.py (BOT_HINTS, NOREPLY).
 */
final class PersonResolver {

    private static final Pattern NOREPLY = Pattern.compile("(?U)\\d+\\+(.+@users\\.noreply\\.github\\.com)");
    private static final List<String> BOT_HINTS = List.of("[bot]", "dependabot", "pre-commit-ci", "github-actions");

    private final Map<String, String> parent = new HashMap<>();

    static boolean isBot(String name, String email) {
        String s = (name + " " + email).toLowerCase(Locale.ROOT);
        return BOT_HINTS.stream().anyMatch(s::contains);
    }

    static String personId(String email) {
        String e = email.strip().toLowerCase(Locale.ROOT);
        Matcher m = NOREPLY.matcher(e);
        return m.matches() ? m.group(1) : e;
    }

    /** Records that this author's name and email belong to one person. */
    void merge(String author, String email) {
        String root = find("email:" + personId(email));
        parent.put(find("name:" + author.strip().toLowerCase(Locale.ROOT)), root);
    }

    /** The person (a stable key) for an email, once all identities have been merged. */
    String person(String email) {
        return find("email:" + personId(email));
    }

    private String find(String x) {
        parent.putIfAbsent(x, x);
        while (!parent.get(x).equals(x)) {
            parent.put(x, parent.get(parent.get(x)));
            x = parent.get(x);
        }
        return x;
    }
}
