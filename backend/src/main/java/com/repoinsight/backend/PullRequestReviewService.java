package com.repoinsight.backend;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import tools.jackson.databind.JsonNode;

/**
 * Scores the repo's default branch (a fresh fetch; the SHA scored is recorded) and picks out the
 * files a pull request touches. Levels are judged by the repo's {@code highThreshold}; at the
 * config's own threshold the stored level is used, so the comment cannot disagree with the dashboard.
 */
@Service
public class PullRequestReviewService implements PullRequestReviewer {

    static final int MAX_REVIEWERS = 3;
    static final int MAX_PARTNERS = 10;

    private static final Logger log = LoggerFactory.getLogger(PullRequestReviewService.class);

    private final GitHubInstallationClient github;
    private final ScoredResultService results;
    private final SettingsProvider settings;
    private final JavaScorer scorer;

    public PullRequestReviewService(GitHubInstallationClient github, ScoredResultService results,
                                    SettingsProvider settings, JavaScorer scorer) {
        this.github = github;
        this.results = results;
        this.settings = settings;
        this.scorer = scorer;
    }

    @Override
    public PullRequestReview review(WebhookEvents.PullRequestEvent event) {
        try {
            RepoUrl repo = RepoUrl.parse("https://github.com/" + event.repoFullName());
            List<GitHubInstallationClient.PrFile> changed =
                    github.pullRequestFiles(event.installationId(), repo, event.number());
            ScoredResultService.ScoredResult scored = results.scoreIfMissing(repo);
            return build(event, changed, scored, settings.forRepo(repo.fullName()));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AnalysisException(ErrorCode.INTERNAL_ERROR, "Review was interrupted.");
        }
    }

    PullRequestReview build(WebhookEvents.PullRequestEvent event, List<GitHubInstallationClient.PrFile> changed,
                            ScoredResultService.ScoredResult scored, RepoSettings repoSettings) {
        Set<String> inPr = new HashSet<>();    // every path the PR names, deleted or renamed-away included
        Set<String> present = new HashSet<>(); // paths that exist after the PR
        for (GitHubInstallationClient.PrFile f : changed) {
            inPr.add(f.filename());
            if (f.previousFilename() != null) {
                inPr.add(f.previousFilename());
            }
            if (!"removed".equals(f.status())) {
                present.add(f.filename());
            }
        }

        double medium = scorer.mediumRisk();
        boolean useStored = repoSettings.highThreshold() == scorer.highRisk();

        List<PullRequestReview.FileReview> files = new ArrayList<>();
        for (JsonNode file : scored.result().path("files")) { // already highest risk first
            String path = file.path("path").asString("");
            if (!present.contains(path)) {
                continue;
            }
            double score = file.path("riskScore").asDouble(0);
            String level = useStored
                    ? file.path("riskLevel").asString("low").toUpperCase(Locale.ROOT)
                    : levelFor(score, repoSettings.highThreshold(), medium);
            List<String> coChanged = new ArrayList<>();
            file.path("coChanged").forEach(n -> coChanged.add(n.asString("")));
            files.add(new PullRequestReview.FileReview(path, score, level,
                    file.path("reliable").asBoolean(true), topOwner(file.path("ownership")), coChanged,
                    repoSettings.mutedFiles().contains(path)));
        }

        PullRequestReview draft = new PullRequestReview(event.repoFullName(), event.number(), scored.commitSha(),
                repoSettings.highThreshold(), files, List.of(), List.of());
        PullRequestReview review = new PullRequestReview(draft.repo(), draft.number(), draft.baseSha(),
                draft.highThreshold(), files, missingPartners(draft, inPr, repoSettings.mutedFiles()),
                reviewers(draft, event.authorLogin()));
        log.info("Reviewed {}#{} at {}: {} scored files, {} blocking, {} muted", event.repoFullName(),
                event.number(), scored.commitSha(), files.size(), review.blockingFiles().size(), review.mutedCount());
        return review;
    }

    static String levelFor(double score, int high, double medium) {
        return score >= high ? "HIGH" : score >= medium ? "MEDIUM" : "LOW";
    }

    /** The first listed owner who is a person: not "Others" and not a bot. */
    static String topOwner(JsonNode ownership) {
        for (JsonNode o : ownership) {
            String name = o.path("author").asString("");
            if (!name.isBlank() && !name.equals("Others") && !isBot(name)) {
                return name;
            }
        }
        return null;
    }

    static boolean isBot(String name) {
        return name.toLowerCase(Locale.ROOT).endsWith("[bot]");
    }

    /**
     * Top owners of the blocking files, highest risk first, without duplicates, the PR author or
     * bots, at most {@value #MAX_REVIEWERS}. Owners are git author names, so the author is matched by
     * login case-insensitively; a miss just leaves the author in the list.
     */
    static List<String> reviewers(PullRequestReview review, String authorLogin) {
        Set<String> seen = new HashSet<>();
        List<String> out = new ArrayList<>();
        for (PullRequestReview.FileReview f : review.blockingFiles()) {
            String owner = f.topOwner();
            if (owner == null || isBot(owner)) {
                continue;
            }
            String key = owner.toLowerCase(Locale.ROOT);
            if (authorLogin != null && !authorLogin.isBlank() && key.equals(authorLogin.toLowerCase(Locale.ROOT))) {
                continue;
            }
            if (seen.add(key)) {
                out.add(owner);
                if (out.size() == MAX_REVIEWERS) {
                    break;
                }
            }
        }
        return out;
    }

    /** Partners of the shown files that the PR does not touch, file order then strength, muted ones left out. */
    static List<String> missingPartners(PullRequestReview review, Set<String> inPr, Set<String> muted) {
        Set<String> out = new LinkedHashSet<>();
        for (PullRequestReview.FileReview f : review.shownFiles()) {
            for (String partner : f.coChanged()) {
                if (!partner.isBlank() && !inPr.contains(partner) && !muted.contains(partner)) {
                    out.add(partner);
                }
            }
        }
        return out.stream().limit(MAX_PARTNERS).toList();
    }
}
