package com.repoinsight.backend;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import jakarta.persistence.*;

@Entity
@Table(name = "commits",
        uniqueConstraints = @UniqueConstraint(columnNames = {"repo", "hash"}))
public class CommitEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    private String repo;
    private String hash;
    private String author;
    private String email;

    @Column(name = "committed_at")
    private Instant committedAt;

    @Column(length = 2000)
    private String message;

    @OneToMany(mappedBy = "commit", cascade = CascadeType.ALL)
    private List<CommitFile> files = new ArrayList<>();

    public Long getId() { return id; }
    public String getRepo() { return repo; }
    public void setRepo(String repo) { this.repo = repo; }
    public String getHash() { return hash; }
    public void setHash(String hash) { this.hash = hash; }
    public String getAuthor() { return author; }
    public void setAuthor(String author) { this.author = author; }
    public String getEmail() { return email; }
    public void setEmail(String email) { this.email = email; }
    public Instant getCommittedAt() { return committedAt; }
    public void setCommittedAt(Instant committedAt) { this.committedAt = committedAt; }
    public String getMessage() { return message; }
    public void setMessage(String message) { this.message = message; }
    public List<CommitFile> getFiles() { return files; }
}