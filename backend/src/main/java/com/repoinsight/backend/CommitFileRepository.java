package com.repoinsight.backend;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface CommitFileRepository extends JpaRepository<CommitFile, Long> {

    @Query(value = """
        SELECT f.filePath AS filePath,
               COUNT(f) AS timesChanged,
               COUNT(DISTINCT c.author) AS authorCount,
               MIN(c.committedAt) AS firstSeen,
               MAX(c.committedAt) AS lastChanged
        FROM CommitFile f JOIN f.commit c
        WHERE c.repo = :repo
        GROUP BY f.filePath
        ORDER BY COUNT(f) DESC, f.filePath ASC
        """,
            countQuery = """
        SELECT COUNT(DISTINCT f.filePath)
        FROM CommitFile f JOIN f.commit c
        WHERE c.repo = :repo
        """)
    Page<FileStats> findFileStats(@Param("repo") String repo, Pageable pageable);
}