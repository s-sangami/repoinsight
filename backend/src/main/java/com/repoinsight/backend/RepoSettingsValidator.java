package com.repoinsight.backend;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import tools.jackson.databind.JsonNode;

/**
 * Turns a settings request body into {@link RepoSettings} or a BAD_PARAMETER. The body is read as a
 * tree so the types are exact (a threshold of 65.5 or "65" is rejected, not coerced) and unknown
 * fields are refused. Omitted fields take their defaults, so a POST replaces the whole record.
 */
final class RepoSettingsValidator {

    static final int MAX_MUTED_FILES = 500;
    static final int MAX_PATH_LENGTH = 1024;

    private RepoSettingsValidator() {
    }

    static RepoSettings validate(JsonNode body) {
        if (body == null || !body.isObject()) {
            throw bad("The request body must be a JSON object.");
        }
        body.propertyNames().forEach(name -> {
            if (!name.equals("highThreshold") && !name.equals("mutedFiles")) {
                throw bad("Unknown field '" + safe(name) + "'.");
            }
        });

        int threshold = RepoSettings.DEFAULT_HIGH_THRESHOLD;
        JsonNode t = body.get("highThreshold");
        if (t != null) {
            if (!t.isIntegralNumber() || !t.canConvertToInt()) {
                throw bad("highThreshold must be an integer.");
            }
            threshold = t.intValue();
            if (threshold <= RepoSettings.MEDIUM_FLOOR) {
                throw bad("highThreshold must be greater than 40");
            }
            if (threshold > 100) {
                throw bad("highThreshold must be at most 100");
            }
        }

        Set<String> muted = new LinkedHashSet<>();
        JsonNode m = body.get("mutedFiles");
        if (m != null) {
            if (!m.isArray()) {
                throw bad("mutedFiles must be a list of paths.");
            }
            if (m.size() > MAX_MUTED_FILES) {
                throw bad("mutedFiles can have at most " + MAX_MUTED_FILES + " entries.");
            }
            for (JsonNode p : m) {
                if (!p.isString()) {
                    throw bad("mutedFiles must be a list of paths.");
                }
                muted.add(checkPath(p.asString()));
            }
        }
        return new RepoSettings(threshold, muted);
    }

    /** The trimmed path, or BAD_PARAMETER: exact repo-relative paths only, no glob characters. */
    static String checkPath(String raw) {
        String path = raw.trim();
        if (path.isEmpty()) {
            throw bad("mutedFiles entries must not be empty.");
        }
        if (path.length() > MAX_PATH_LENGTH) {
            throw bad("mutedFiles entries can have at most " + MAX_PATH_LENGTH + " characters.");
        }
        if (path.startsWith("/") || path.endsWith("/") || path.contains("\\") || path.contains("//")) {
            throw bad("mutedFiles entries must be repo-relative paths with forward slashes.");
        }
        if (path.chars().anyMatch(c -> c < 0x20 || c == 0x7f)) {
            throw bad("mutedFiles entries must not contain control characters.");
        }
        if (path.indexOf('*') >= 0 || path.indexOf('?') >= 0) {
            throw bad("mutedFiles entries must be exact paths; * and ? are not supported.");
        }
        for (String segment : path.split("/")) {
            if (segment.equals(".") || segment.equals("..")) {
                throw bad("mutedFiles entries must not contain '.' or '..' segments.");
            }
        }
        return path;
    }

    /** Code-point order, the same order the scored files use. */
    static List<String> sorted(Set<String> paths) {
        List<String> list = new ArrayList<>(paths);
        list.sort(Comparator.comparing(s -> s, CodePointOrder::compare));
        return list;
    }

    private static String safe(String s) {
        String cut = s.length() > 40 ? s.substring(0, 40) : s;
        return cut.replaceAll("[^A-Za-z0-9_.-]", "?");
    }

    private static AnalysisException bad(String message) {
        return new AnalysisException(ErrorCode.BAD_PARAMETER, message);
    }
}
