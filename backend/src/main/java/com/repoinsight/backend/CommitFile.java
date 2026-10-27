package com.repoinsight.backend;

import jakarta.persistence.*;

@Entity
@Table(name = "commit_files")
public class CommitFile {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "commit_id")
    private CommitEntity commit;

    @Column(name = "file_path", length = 1000)
    private String filePath;

    public Long getId() { return id; }
    public CommitEntity getCommit() { return commit; }
    public void setCommit(CommitEntity commit) { this.commit = commit; }
    public String getFilePath() { return filePath; }
    public void setFilePath(String filePath) { this.filePath = filePath; }
}