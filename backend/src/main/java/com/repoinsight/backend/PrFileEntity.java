package com.repoinsight.backend;

import jakarta.persistence.*;

@Entity
@Table(name = "pr_files",
        indexes = @Index(name = "idx_pr_files_repo_pr", columnList = "repo, pr_number"))
public class PrFileEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    private String repo;

    @Column(name = "pr_number")
    private long prNumber;

    @Column(name = "file_path", length = 1000)
    private String filePath;

    public Long getId() { return id; }
    public String getRepo() { return repo; }
    public void setRepo(String repo) { this.repo = repo; }
    public long getPrNumber() { return prNumber; }
    public void setPrNumber(long prNumber) { this.prNumber = prNumber; }
    public String getFilePath() { return filePath; }
    public void setFilePath(String filePath) { this.filePath = filePath; }
}
