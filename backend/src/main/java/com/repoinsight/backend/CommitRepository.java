package com.repoinsight.backend;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

public interface CommitRepository extends JpaRepository<CommitEntity, Long> {

    boolean existsByRepo(String repo);

    long countByRepo(String repo);

    Page<CommitEntity> findByRepoOrderByCommittedAtDesc(String repo, Pageable pageable);
}