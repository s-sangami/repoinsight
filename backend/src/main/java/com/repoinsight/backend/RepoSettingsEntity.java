package com.repoinsight.backend;

import java.time.Instant;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** One row per repo (lower-case owner/name): the review settings of docs/github-app.md section 4. */
@Entity
@Table(name = "repo_settings")
public class RepoSettingsEntity {

    @Id
    @Column(nullable = false)
    private String repo;

    @Column(name = "high_threshold", nullable = false)
    private int highThreshold;

    /** A JSON array of exact paths. */
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "muted_files", nullable = false, columnDefinition = "jsonb")
    private String mutedFilesJson;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected RepoSettingsEntity() {
    }

    public RepoSettingsEntity(String repo, int highThreshold, String mutedFilesJson, Instant updatedAt) {
        this.repo = repo;
        this.highThreshold = highThreshold;
        this.mutedFilesJson = mutedFilesJson;
        this.updatedAt = updatedAt;
    }

    public String getRepo() { return repo; }
    public int getHighThreshold() { return highThreshold; }
    public String getMutedFilesJson() { return mutedFilesJson; }
    public Instant getUpdatedAt() { return updatedAt; }
}
