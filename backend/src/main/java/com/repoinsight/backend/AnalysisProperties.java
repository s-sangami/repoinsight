package com.repoinsight.backend;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Settings for POST /api/analyze. Relative paths resolve against the working directory
 * the app is started from (the defaults assume repoinsight-shared/backend).
 */
@ConfigurationProperties(prefix = "analysis")
public record AnalysisProperties(
        @DefaultValue("python") String pythonPath,
        @DefaultValue("../risk.py") String riskScript,
        @DefaultValue("../extract_commits.py") String extractScript,
        @DefaultValue("git") String gitPath,
        @DefaultValue("repos") String reposDir,
        @DefaultValue("repos/_work") String workDir,
        @DefaultValue("500") int maxRepoSizeMb,
        @DefaultValue("15000") int maxCommits,
        @DefaultValue("10m") Duration jobTimeout,
        @DefaultValue("2") int maxConcurrentJobs,
        @DefaultValue("20") int queueCapacity,
        @DefaultValue("1h") Duration jobTtl,
        @DefaultValue("52428800") long maxResultBytes,
        @DefaultValue("12") int months,
        @DefaultValue("python") Scorer scorer,
        @DefaultValue("../config/weights.json") String weightsConfig,
        @DefaultValue("5") int requestsPerMinute
) {

    /** Which implementation scores a repo: the risk.py job, or the Java port of it. */
    public enum Scorer { PYTHON, JAVA }
}
