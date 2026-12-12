package com.repoinsight.backend;

import java.util.List;

/**
 * The GET /api/repos/{owner}/{repo}/onboarding body (docs/api-contract.md section 3.7). Always the
 * same shape. {@code status} is "ready", "pending" or "not_indexed"; unless it is "ready",
 * {@code commitSha}, {@code overview} and {@code overviewModel} are null and both lists are empty.
 * Every number and name comes from the stored scoring result; only {@code overview} is model-written
 * (once, at index time).
 */
public record OnboardingResponse(
        String status,
        String repo,
        /** The commit the risky files and owners were scored at. */
        String commitSha,
        String overview,
        String overviewModel,
        List<RiskyFile> riskyFiles,
        List<WhoToAsk> whoToAsk,
        /** True when the scored result is not for the newest index run, so the guide may be out of date. */
        boolean resultStale,
        String generatedAt) {

    public record RiskyFile(String file, double riskScore, String riskLevel) {}

    /** {@code share} is the mean ownership percent (0-100) this person holds across {@code files}. */
    public record WhoToAsk(String author, double share, List<String> files) {}
}
