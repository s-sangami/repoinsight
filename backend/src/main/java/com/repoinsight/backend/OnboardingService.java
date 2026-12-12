package com.repoinsight.backend;

import java.time.Instant;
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
        if (newest.isPresent() && newest.get().state() == IndexStatusStore.State.PENDING) {
            return withoutGuide("pending", repo);
        }
        // no row, or the only rows failed
        if (newest.isPresent() || scoredResults.findLatest(key).isPresent()) {
            return withoutGuide("not_indexed", repo);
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

        List<OnboardingGuideBuilder.Picked> picked = result == null ? List.of()
                : OnboardingGuideBuilder.riskyFiles(result, OnboardingGuideBuilder.MAX_RISKY_FILES,
                        settings.forRepo(repo.fullName()).mutedFiles(), chunker::isTestPath);
        // sanitised again on the way out, so rows stored before the sanitiser existed are covered too
        String overview = OverviewSanitizer.clean(indexed.overview());

        return new OnboardingResponse(
                "ready",
                repo.fullName(),
                scoredSha,
                overview,
                overview == null ? null : indexed.overviewModel(),
                picked.stream().map(OnboardingGuideBuilder.Picked::file).toList(),
                OnboardingGuideBuilder.whoToAsk(picked, OnboardingGuideBuilder.MAX_ASK),
                result == null || !scoredSha.equals(newest.commitSha()),
                now());
    }

    private static OnboardingResponse withoutGuide(String status, RepoUrl repo) {
        return new OnboardingResponse(status, repo.fullName(), null, null, null, List.of(), List.of(), false, now());
    }

    private static String now() {
        return Instant.now().truncatedTo(ChronoUnit.SECONDS).toString();
    }
}
