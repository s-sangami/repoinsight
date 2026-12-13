package com.repoinsight.backend;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The store of scored results, keyed by (repo, commit SHA, config version), keeping the latest
 * {@value #KEEP_PER_REPO} per repo. Foundation only: nothing calls {@link #scoreIfMissing} yet.
 */
@Service
public class ScoredResultService {

    static final int KEEP_PER_REPO = 3;

    private static final Logger log = LoggerFactory.getLogger(ScoredResultService.class);
    private static final Pattern SHA = Pattern.compile("[0-9a-f]{40}([0-9a-f]{24})?");

    /** A stored result. {@code commitSha} is the SHA that was actually scored. */
    public record ScoredResult(String repo, String commitSha, String configVersion, Instant scoredAt, JsonNode result) {}

    private final ScoredResultRepository repository;
    private final AnalysisRunner runner;
    private final JavaScorer scorer;
    private final GithubRepoInfoClient githubInfo;
    private final AnalysisProperties props;
    private final JsonMapper json;
    private final TransactionTemplate tx;
    private final Clock clock;

    @Autowired
    public ScoredResultService(ScoredResultRepository repository, AnalysisRunner runner, JavaScorer scorer,
                               GithubRepoInfoClient githubInfo, AnalysisProperties props, JsonMapper json,
                               TransactionTemplate tx) {
        this(repository, runner, scorer, githubInfo, props, json, tx, Clock.systemUTC());
    }

    ScoredResultService(ScoredResultRepository repository, AnalysisRunner runner, JavaScorer scorer,
                        GithubRepoInfoClient githubInfo, AnalysisProperties props, JsonMapper json,
                        TransactionTemplate tx, Clock clock) {
        this.repository = repository;
        this.runner = runner;
        this.scorer = scorer;
        this.githubInfo = githubInfo;
        this.props = props;
        this.json = json;
        this.tx = tx;
        this.clock = clock;
    }

    /** The same case-insensitive identity as {@link RepoUrl#lockKey()}: owner/name, lower case. */
    static String repoKey(String repo) {
        if (repo == null || repo.isBlank()) {
            throw new AnalysisException(ErrorCode.BAD_PARAMETER, "repo is required.");
        }
        return repo.trim().toLowerCase(Locale.ROOT);
    }

    static String normalizeSha(String sha) {
        String normalized = sha == null ? "" : sha.trim().toLowerCase(Locale.ROOT);
        if (!SHA.matcher(normalized).matches()) {
            throw new AnalysisException(ErrorCode.BAD_PARAMETER, "commit SHA must be a full hex object id.");
        }
        return normalized;
    }

    private static void requireVersion(String configVersion) {
        if (configVersion == null || configVersion.isBlank()) {
            throw new AnalysisException(ErrorCode.BAD_PARAMETER, "configVersion is required.");
        }
    }

    public Optional<ScoredResult> findForHead(String repo, String sha, String configVersion) {
        requireVersion(configVersion);
        return repository.findByRepoAndCommitShaAndConfigVersion(repoKey(repo), normalizeSha(sha), configVersion)
                .map(this::toResult);
    }

    /** The newest stored result of a commit under any config version (the onboarding guide reads this). */
    public Optional<ScoredResult> findLatestForCommit(String repo, String sha) {
        return repository.findFirstByRepoAndCommitShaOrderByScoredAtDescIdDesc(repoKey(repo), normalizeSha(sha))
                .map(this::toResult);
    }

    /** The newest stored result of the repo, whatever its commit. */
    public Optional<ScoredResult> findLatest(String repo) {
        return repository.findFirstByRepoOrderByScoredAtDescIdDesc(repoKey(repo)).map(this::toResult);
    }

    /**
     * Stores a result and, in the same transaction, deletes the repo's results beyond the newest
     * {@value #KEEP_PER_REPO}. Saving a key that is already stored changes nothing and returns the
     * stored row.
     *
     * <p>Retention counts rows across config versions (simple, bounded storage), so a save can evict
     * a result stored under the current config version, for example when older-config results are
     * written after newer ones.
     */
    public ScoredResult save(String repo, String sha, String configVersion, JsonNode result) {
        String repoKey = repoKey(repo);
        String commitSha = normalizeSha(sha);
        requireVersion(configVersion);
        if (result == null || !result.isObject()) {
            throw new AnalysisException(ErrorCode.BAD_PARAMETER, "result must be a JSON object.");
        }
        byte[] bytes = json.writeValueAsBytes(result);
        if (bytes.length > props.maxResultBytes()) {
            log.warn("Result for {} is {} bytes, over the limit of {}", repoKey, bytes.length, props.maxResultBytes());
            throw new AnalysisException(ErrorCode.INTERNAL_ERROR, "The analysis result is too large.");
        }

        String resultJson = new String(bytes, StandardCharsets.UTF_8);
        // A template rather than @Transactional: scoreIfMissing calls this on itself, which would skip a proxy.
        return tx.execute(status -> {
            repository.lockRepo(repoKey);
            Optional<ScoredResultEntity> existing =
                    repository.findByRepoAndCommitShaAndConfigVersion(repoKey, commitSha, configVersion);
            if (existing.isPresent()) {
                return toResult(existing.get());
            }
            ScoredResultEntity saved = repository.saveAndFlush(
                    new ScoredResultEntity(repoKey, commitSha, configVersion, clock.instant(), resultJson));

            List<Long> newestFirst = repository.findIdsNewestFirst(repoKey);
            if (newestFirst.size() > KEEP_PER_REPO) {
                repository.deleteAllById(newestFirst.subList(KEEP_PER_REPO, newestFirst.size()));
            }
            return toResult(saved);
        });
    }

    /**
     * Fetches the cached clone, then returns the stored result for its real HEAD under the current
     * config version, scoring and storing it first if there is none. The SHA a caller expects is
     * deliberately not an input: the result is for the SHA that was fetched, and the returned
     * {@code commitSha} says which one that was. A failed fetch fails the call.
     *
     * <p>Not transactional: the clone work can take minutes and must not hold a database connection.
     */
    public ScoredResult scoreIfMissing(RepoUrl repo) throws InterruptedException {
        long sizeKb = githubInfo.sizeKb(repo);
        long limitKb = props.maxRepoSizeMb() * 1024L;
        if (sizeKb > limitKb) {
            throw new AnalysisException(ErrorCode.REPO_TOO_LARGE,
                    "Repository is " + (sizeKb / 1024) + " MB; the limit is " + props.maxRepoSizeMb() + " MB.");
        }
        String configVersion = scorer.configVersion();
        return runner.withFreshClone(repo, clone -> {
            Optional<ScoredResult> stored = findForHead(repo.fullName(), clone.headSha(), configVersion);
            if (stored.isPresent()) {
                return stored.get();
            }
            JsonNode result = scorer.score(repo, clone.history());
            return save(repo.fullName(), clone.headSha(), configVersion, result);
        });
    }

    private ScoredResult toResult(ScoredResultEntity e) {
        return new ScoredResult(e.getRepo(), e.getCommitSha(), e.getConfigVersion(), e.getScoredAt(),
                json.readTree(e.getResultJson()));
    }
}
