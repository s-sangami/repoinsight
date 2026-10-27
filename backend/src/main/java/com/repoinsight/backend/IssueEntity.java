package com.repoinsight.backend;

import java.time.Instant;

import jakarta.persistence.*;

@Entity
@Table(name = "issues",
        uniqueConstraints = @UniqueConstraint(columnNames = {"repo", "issue_number"}))
public class IssueEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    private String repo;

    @Column(name = "issue_number")
    private long issueNumber;

    @Column(length = 1000)
    private String title;

    private String state;

    @Column(length = 1000)
    private String labels;

    @Column(name = "created_at")
    private Instant createdAt;

    @Column(name = "closed_at")
    private Instant closedAt;

    public Long getId() { return id; }
    public String getRepo() { return repo; }
    public void setRepo(String repo) { this.repo = repo; }
    public long getIssueNumber() { return issueNumber; }
    public void setIssueNumber(long issueNumber) { this.issueNumber = issueNumber; }
    public String getTitle() { return title; }
    public void setTitle(String title) { this.title = title; }
    public String getState() { return state; }
    public void setState(String state) { this.state = state; }
    public String getLabels() { return labels; }
    public void setLabels(String labels) { this.labels = labels; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
    public Instant getClosedAt() { return closedAt; }
    public void setClosedAt(Instant closedAt) { this.closedAt = closedAt; }
}