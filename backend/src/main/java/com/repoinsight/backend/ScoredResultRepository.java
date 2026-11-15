package com.repoinsight.backend;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ScoredResultRepository extends JpaRepository<ScoredResultEntity, Long> {

    Optional<ScoredResultEntity> findByRepoAndCommitShaAndConfigVersion(String repo, String commitSha, String configVersion);

    /** The newest stored result of a commit, whichever config version scored it. */
    Optional<ScoredResultEntity> findFirstByRepoAndCommitShaOrderByScoredAtDescIdDesc(String repo, String commitSha);

    /** The newest stored result of the repo. */
    Optional<ScoredResultEntity> findFirstByRepoOrderByScoredAtDescIdDesc(String repo);

    /** The ids of a repo's stored results, newest first. */
    @Query("select r.id from ScoredResultEntity r where r.repo = :repo order by r.scoredAt desc, r.id desc")
    List<Long> findIdsNewestFirst(@Param("repo") String repo);

    /** Holds a transaction-scoped lock on the repo, so concurrent saves for it run one after another. */
    @Query(value = "select count(*) from (select pg_advisory_xact_lock(hashtext(:repo))) l", nativeQuery = true)
    long lockRepo(@Param("repo") String repo);
}
