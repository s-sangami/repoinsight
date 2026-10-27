package com.repoinsight.backend;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

public interface IssueRepository extends JpaRepository<IssueEntity, Long> {

    boolean existsByRepo(String repo);

    long countByRepo(String repo);

    void deleteByRepo(String repo);

    Page<IssueEntity> findByRepoOrderByIssueNumberDesc(String repo, Pageable pageable);
}