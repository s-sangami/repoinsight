package com.repoinsight.backend;

import java.time.Instant;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import jakarta.persistence.*;

@Entity
@Table(name = "scored_results",
        uniqueConstraints = @UniqueConstraint(columnNames = {"repo", "commit_sha", "config_version"}),
        indexes = @Index(columnList = "repo, scored_at"))
public class ScoredResultEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private String repo;

    @Column(name = "commit_sha", nullable = false, length = 64)
    private String commitSha;

    @Column(name = "config_version", nullable = false)
    private String configVersion;

    @Column(name = "scored_at", nullable = false)
    private Instant scoredAt;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "result_json", nullable = false, columnDefinition = "jsonb")
    private String resultJson;

    protected ScoredResultEntity() {
    }

    public ScoredResultEntity(String repo, String commitSha, String configVersion, Instant scoredAt, String resultJson) {
        this.repo = repo;
        this.commitSha = commitSha;
        this.configVersion = configVersion;
        this.scoredAt = scoredAt;
        this.resultJson = resultJson;
    }

    public Long getId() { return id; }
    public String getRepo() { return repo; }
    public String getCommitSha() { return commitSha; }
    public String getConfigVersion() { return configVersion; }
    public Instant getScoredAt() { return scoredAt; }
    public String getResultJson() { return resultJson; }
}
