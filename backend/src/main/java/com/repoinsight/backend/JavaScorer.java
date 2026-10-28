package com.repoinsight.backend;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;

import org.springframework.stereotype.Component;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The Java port of risk.py --frontend-json, used when analysis.scorer=java. The weights file is
 * read at startup, so a missing or malformed config stops the app instead of failing every job.
 */
@Component
public class JavaScorer {

    private final AnalysisProperties props;
    private final JsonMapper json;
    private final ScoringConfig config; // null unless analysis.scorer=java

    public JavaScorer(AnalysisProperties props, JsonMapper json) throws IOException {
        this.props = props;
        this.json = json;
        this.config = props.scorer() == AnalysisProperties.Scorer.JAVA
                ? ScoringConfig.load(Path.of(props.weightsConfig()).toAbsolutePath().normalize(), json)
                : null;
    }

    public JsonNode score(RepoUrl repo, GitHistorySource source) throws IOException, InterruptedException {
        if (config == null) {
            throw new IllegalStateException("analysis.scorer is not 'java'");
        }
        FileScorer.Result result = FileScorer.score(source.read(), config);
        return json.valueToTree(
                FrontendResultBuilder.build(result, config, repo.fullName(), props.months(), Instant.now()));
    }
}
