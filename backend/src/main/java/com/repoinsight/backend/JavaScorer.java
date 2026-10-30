package com.repoinsight.backend;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The Java port of risk.py --frontend-json, used when analysis.scorer=java. In that mode the weights
 * file is read at startup, so a missing or malformed config stops the app instead of failing every
 * job. In any other mode it is read on first use (the scored-results store), so a bad file cannot
 * break startup of an app that never scores in Java.
 */
@Component
public class JavaScorer {

    private static final Logger log = LoggerFactory.getLogger(JavaScorer.class);

    private final AnalysisProperties props;
    private final JsonMapper json;
    private volatile ScoringConfig config; // loaded at startup if analysis.scorer=java, else on first use

    public JavaScorer(AnalysisProperties props, JsonMapper json) throws IOException {
        this.props = props;
        this.json = json;
        if (props.scorer() == AnalysisProperties.Scorer.JAVA) {
            this.config = load();
        }
    }

    /** The version of the weights file the next score will use (it keys the stored results). */
    public String configVersion() {
        return config().version();
    }

    /** The risk at or above which the config calls a file HIGH. */
    public double highRisk() {
        return config().highRisk();
    }

    /** The risk at or above which the config calls a file MEDIUM. */
    public double mediumRisk() {
        return config().mediumRisk();
    }

    public JsonNode score(RepoUrl repo, GitHistorySource source) throws IOException, InterruptedException {
        ScoringConfig config = config();
        FileScorer.Result result = FileScorer.score(source.read(), config);
        return json.valueToTree(
                FrontendResultBuilder.build(result, config, repo.fullName(), props.months(), Instant.now()));
    }

    private ScoringConfig config() {
        ScoringConfig loaded = config;
        if (loaded != null) {
            return loaded;
        }
        synchronized (this) {
            if (config == null) {
                try {
                    config = load(); // a failure is not cached, so fixing the file takes effect without a restart
                } catch (IOException | RuntimeException e) {
                    log.error("Could not load the scoring config {}", props.weightsConfig(), e);
                    throw new AnalysisException(ErrorCode.INTERNAL_ERROR, "Scoring configuration is not available.");
                }
            }
            return config;
        }
    }

    private ScoringConfig load() throws IOException {
        return ScoringConfig.load(Path.of(props.weightsConfig()).toAbsolutePath().normalize(), json);
    }
}
