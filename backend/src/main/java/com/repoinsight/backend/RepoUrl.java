package com.repoinsight.backend;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** A validated https://github.com/owner/repo URL. Nothing else is accepted. */
public record RepoUrl(String owner, String name) {

    private static final Pattern PATTERN = Pattern.compile(
            "^https://github\\.com/([A-Za-z0-9][A-Za-z0-9-]{0,38})/([A-Za-z0-9._-]+?)(?:\\.git)?/?$");

    public static RepoUrl parse(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new AnalysisException(ErrorCode.BAD_PARAMETER, "repoUrl is required.");
        }
        Matcher m = PATTERN.matcher(raw.trim());
        if (!m.matches()) {
            throw invalid();
        }
        String name = m.group(2);
        if (name.equals(".") || name.equals("..") || name.startsWith("-")) {
            throw invalid();
        }
        return new RepoUrl(m.group(1), name);
    }

    /** From separate path segments; any invalid owner or name is a BAD_PARAMETER. */
    public static RepoUrl of(String owner, String name) {
        try {
            return parse("https://github.com/" + owner + "/" + name);
        } catch (AnalysisException e) {
            throw new AnalysisException(ErrorCode.BAD_PARAMETER, "owner and repo must name a GitHub repository.");
        }
    }

    private static AnalysisException invalid() {
        return new AnalysisException(ErrorCode.BAD_PARAMETER,
                "repoUrl must look like https://github.com/owner/repo.");
    }

    /** owner/name, as used in the API responses. */
    public String fullName() { return owner + "/" + name; }

    /** owner-name, the repo key used elsewhere in the project. */
    public String key() { return owner + "-" + name; }

    /** Case-insensitive identity, used to merge duplicate jobs and to lock a clone. */
    public String lockKey() { return (owner + "/" + name).toLowerCase(Locale.ROOT); }

    public String cloneUrl() { return "https://github.com/" + owner + "/" + name + ".git"; }
}
