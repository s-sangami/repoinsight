package com.repoinsight.backend;

import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import tools.jackson.databind.JsonNode;

/**
 * The onboarding guide of a repo, read from what the index step already stored: the overview from
 * repo_index_status, the risky files and owners from the stored scoring result. It never calls the
 * model and never scores or indexes anything.
 */
@Service
public class OnboardingService {

    private static final Logger log = LoggerFactory.getLogger(OnboardingService.class);

    private final IndexStatusStore status;
    private final ScoredResultService scoredResults;
    private final SettingsProvider settings;
    private final RepoChunker chunker;

    public OnboardingService(IndexStatusStore status, ScoredResultService scoredResults, SettingsProvider settings,
                             RepoChunker chunker) {
        this.chunker = chunker;
        this.status = status;
        this.scoredResults = scoredResults;
        this.settings = settings;
    }

    public OnboardingResponse guide(RepoUrl repo) {
        String key = ScoredResultService.repoKey(repo.fullName());
        Optional<IndexStatusStore.IndexStatus> newest = status.latest(key);
        Optional<IndexStatusStore.IndexStatus> ready = status.latestReady(key);

        if (ready.isPresent()) {
            return ready(repo, key, ready.get(), newest.orElse(ready.get()));
        }
        if (newest.isPresent()) {
            return withoutGuide(repo, info(newest.get())); // pending, or failed
        }
        Optional<ScoredResultService.ScoredResult> latest = scoredResults.findLatest(key);
        if (latest.isPresent()) {
            return notIndexed(repo, latest.get());
        }
        throw new AnalysisException(ErrorCode.REPO_NOT_FOUND,
                "No analysis was found for '" + repo.fullName() + "'. Analyse it first.");
    }

    private OnboardingResponse ready(RepoUrl repo, String key, IndexStatusStore.IndexStatus indexed,
                                     IndexStatusStore.IndexStatus newest) {
        Optional<ScoredResultService.ScoredResult> scored = scoredResults.findLatestForCommit(key, indexed.commitSha());
        if (scored.isEmpty()) {
            // retention keeps only the newest few results, so the indexed commit's can be gone
            scored = scoredResults.findLatest(key);
            log.warn("No stored result for {} at indexed commit {}; using the newest stored result", key,
                    indexed.commitSha());
        }
        JsonNode result = scored.map(ScoredResultService.ScoredResult::result).orElse(null);
        String scoredSha = scored.map(ScoredResultService.ScoredResult::commitSha).orElse(indexed.commitSha());

        // the repo's muted files are left out, as in the PR check
        List<OnboardingResponse.RiskyFile> files = result == null ? List.of()
                : OnboardingGuideBuilder.riskyFiles(result, OnboardingGuideBuilder.MAX_RISKY_FILES,
                        settings.forRepo(repo.fullName()).mutedFiles(), chunker::isTestPath);
        // sanitised again on the way out, so rows stored before the sanitiser existed are covered too
        String overview = OverviewSanitizer.present(indexed.overview());
        List<OnboardingResponse.WhoToAsk> ask = OnboardingGuideBuilder.whoToAsk(files, OnboardingGuideBuilder.MAX_ASK);
        OnboardingResponse.IndexInfo info = info(newest);

        return new OnboardingResponse(
                repo.fullName(),
                scoredSha,
                result == null || !scoredSha.equals(info.commitSha()),
                info,
                overview,
                overview == null ? null : indexed.overviewModel(),
                files,
                ask,
                OnboardingGuideBuilder.markdown(repo.fullName(), overview, files, ask),
                OnboardingGuideBuilder.NOTE);
    }

    /** Scored but never indexed: the model-free parts only, no overview. */
    private OnboardingResponse notIndexed(RepoUrl repo, ScoredResultService.ScoredResult scored) {
        List<OnboardingResponse.RiskyFile> files = OnboardingGuideBuilder.riskyFiles(scored.result(),
                OnboardingGuideBuilder.MAX_RISKY_FILES, settings.forRepo(repo.fullName()).mutedFiles(),
                chunker::isTestPath);
        List<OnboardingResponse.WhoToAsk> ask = OnboardingGuideBuilder.whoToAsk(files, OnboardingGuideBuilder.MAX_ASK);
        return new OnboardingResponse(repo.fullName(), scored.commitSha(), false,
                new OnboardingResponse.IndexInfo("not_indexed", null, null, null, null, null),
                null, null, files, ask,
                OnboardingGuideBuilder.markdownNotIndexed(repo.fullName(), files, ask), OnboardingGuideBuilder.NOTE);
    }

    private static OnboardingResponse withoutGuide(RepoUrl repo, OnboardingResponse.IndexInfo info) {
        return new OnboardingResponse(repo.fullName(), null, false, info, null, null, List.of(), List.of(), null,
                OnboardingGuideBuilder.NOTE);
    }

    private static OnboardingResponse.IndexInfo info(IndexStatusStore.IndexStatus s) {
        return new OnboardingResponse.IndexInfo(
                s.state().name().toLowerCase(java.util.Locale.ROOT), s.commitSha(), s.fileCount(), s.chunkCount(),
                s.errorMessage(), s.updatedAt() == null ? null : s.updatedAt().truncatedTo(ChronoUnit.SECONDS).toString());
    }
}
