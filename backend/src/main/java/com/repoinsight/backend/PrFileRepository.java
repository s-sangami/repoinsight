package com.repoinsight.backend;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface PrFileRepository extends JpaRepository<PrFileEntity, Long> {

    long countByRepo(String repo);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("delete from PrFileEntity f where f.repo = :repo")
    int deleteByRepo(@Param("repo") String repo);
}
