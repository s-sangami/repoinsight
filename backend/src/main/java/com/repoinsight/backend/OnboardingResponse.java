package com.repoinsight.backend;

import java.util.List;

/**
 * The GET /api/repos/{owner}/{repo}/onboarding body. Always the same shape: when the index is not
 * ready {@code guide} and {@code overview} are null, the lists are empty and {@code indexStatus}
 * says why. Every number and name in it comes from the stored scoring result; only {@code overview}
 * is model-written (once, at index time).
 */
public record OnboardingResponse(
        String repo,
        /** The commit the risky files and owners were scored at; null when there is no guide. */
        String commitSha,
        /** True when {@code commitSha} is not the commit {@code indexStatus} reports, so the guide may be out of date. */
        boolean resultStale,
        IndexInfo indexStatus,
        String overview,
        String overviewModel,
        List<RiskyFile> riskyFiles,
        List<WhoToAsk> whoToAsk,
        /** The same content as Markdown (docs/api-contract.md section 2), built from the fields above. */
        String guide,
        String note) {

    /** State is ready, pending, failed or not_indexed (analysed, but no index run was ever recorded). */
    public record IndexInfo(String state, String commitSha, Integer fileCount, Integer chunkCount, String error,
                            String updatedAt) {}

    public record Owner(String author, double percent) {}

    public record RiskyFile(String path, double riskScore, String riskLevel, boolean reliable, List<String> reasons,
                            String topOwner, List<Owner> ownership, List<String> coChanged) {}

    public record WhoToAsk(String author, List<String> files) {}
}
