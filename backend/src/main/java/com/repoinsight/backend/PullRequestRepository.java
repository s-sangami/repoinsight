package com.repoinsight.backend;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface PullRequestRepository extends JpaRepository<PullRequestEntity, Long> {

    long countByRepo(String repo);

    // Bulk delete: runs as a single SQL statement right away instead of loading and removing entities one by one
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("delete from PullRequestEntity p where p.repo = :repo")
    int deleteByRepo(@Param("repo") String repo);

    Page<PullRequestEntity> findByRepoOrderByPrNumberDesc(String repo, Pageable pageable);
}
