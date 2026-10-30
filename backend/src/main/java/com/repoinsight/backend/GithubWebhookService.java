package com.repoinsight.backend;

import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Routes a verified webhook delivery and runs the work on the job executor. Logs only the
 * delivery id, event and action (plus the installation id for installation events), never the payload.
 */
@Service
public class GithubWebhookService {

    public enum Outcome { ACCEPTED, DUPLICATE, IGNORED, BUSY }

    private static final Logger log = LoggerFactory.getLogger(GithubWebhookService.class);
    private static final Set<String> PR_ACTIONS = Set.of("opened", "synchronize", "reopened");

    private final JsonMapper json;
    private final WebhookDeliveryStore deliveries;
    private final AnalysisJobService jobs;
    private final PullRequestReviewer reviewer;
    private final ReviewCommentPoster commenter;
    private final CheckRunPublisher checks;
    private final InstallationHandler installations;

    public GithubWebhookService(JsonMapper json, WebhookDeliveryStore deliveries, AnalysisJobService jobs,
                                PullRequestReviewer reviewer, ReviewCommentPoster commenter,
                                CheckRunPublisher checks, InstallationHandler installations) {
        this.json = json;
        this.deliveries = deliveries;
        this.jobs = jobs;
        this.reviewer = reviewer;
        this.commenter = commenter;
        this.checks = checks;
        this.installations = installations;
    }

    public Outcome handle(String event, String deliveryId, byte[] body) {
        Runnable work;
        String action;
        switch (event) {
            case "pull_request" -> {
                JsonNode root = parse(body);
                action = root.path("action").asString("");
                if (!PR_ACTIONS.contains(action)) {
                    return Outcome.IGNORED;
                }
                WebhookEvents.PullRequestEvent pr = new WebhookEvents.PullRequestEvent(action,
                        root.path("repository").path("full_name").asString(""),
                        root.path("number").asLong(0),
                        root.path("pull_request").path("head").path("sha").asString(""),
                        root.path("installation").path("id").asLong(0),
                        root.path("pull_request").path("user").path("login").asString(""));
                work = () -> {
                    PullRequestReview[] review = new PullRequestReview[1];
                    try {
                        review[0] = reviewer.review(pr);
                    } catch (RuntimeException e) {
                        // the message is ours or GitHub's status text, never the payload or a token
                        log.error("GitHub webhook {}: review failed: {}: {}", deliveryId,
                                e.getClass().getSimpleName(), e.getMessage());
                    }
                    if (review[0] == null) {
                        step("unavailable check run", deliveryId, () -> checks.createUnavailableCheckRun(pr));
                        return;
                    }
                    step("comments", deliveryId, () -> commenter.postComments(pr, review[0]));
                    step("check run", deliveryId, () -> checks.createCheckRun(pr, review[0]));
                };
            }
            case "installation" -> {
                JsonNode root = parse(body);
                action = root.path("action").asString("");
                if (!"created".equals(action)) {
                    return Outcome.IGNORED;
                }
                WebhookEvents.InstallationEvent installation = new WebhookEvents.InstallationEvent(action,
                        root.path("installation").path("id").asLong(0));
                work = () -> {
                    log.info("GitHub webhook {}: event={} action={} installation={}",
                            deliveryId, event, installation.action(), installation.installationId());
                    step("installation hook", deliveryId, () -> installations.onInstalled(installation));
                };
            }
            default -> {
                return Outcome.IGNORED;
            }
        }

        if (!deliveries.claim(deliveryId)) {
            log.info("GitHub webhook {}: duplicate delivery of event={} action={}", deliveryId, event, action);
            return Outcome.DUPLICATE;
        }
        try {
            jobs.submitTask(work);
        } catch (AnalysisException e) {
            deliveries.release(deliveryId);
            log.warn("GitHub webhook {}: executor is full, event={} action={}", deliveryId, event, action);
            return Outcome.BUSY;
        }
        log.info("GitHub webhook {}: accepted event={} action={}", deliveryId, event, action);
        return Outcome.ACCEPTED;
    }

    private JsonNode parse(byte[] body) {
        try {
            JsonNode root = json.readTree(body);
            if (root.isObject()) {
                return root;
            }
        } catch (JacksonException e) {
            // fall through; the parser message can quote the payload, so it is not logged or returned
        }
        throw new AnalysisException(ErrorCode.BAD_PARAMETER, "The webhook payload is not valid JSON.");
    }

    /** One failing step must not skip the others or escape the pool thread. */
    private void step(String name, String deliveryId, Runnable step) {
        try {
            step.run();
        } catch (RuntimeException e) {
            log.error("GitHub webhook {}: {} failed: {}", deliveryId, name, e.getClass().getSimpleName());
        }
    }
}
