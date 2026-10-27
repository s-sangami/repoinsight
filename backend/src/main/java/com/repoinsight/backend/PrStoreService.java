package com.repoinsight.backend;

import java.util.List;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Separate bean from PrService so @Transactional applies (no self-invocation).
 */
@Service
public class PrStoreService {

    private final PullRequestRepository pullRequestRepository;
    private final PrFileRepository prFileRepository;

    public PrStoreService(PullRequestRepository pullRequestRepository,
                          PrFileRepository prFileRepository) {
        this.pullRequestRepository = pullRequestRepository;
        this.prFileRepository = prFileRepository;
    }

    @Transactional
    public void replace(String repoKey, List<PullRequestEntity> prs, List<PrFileEntity> files) {
        // Bulk deletes execute immediately; the explicit flush keeps that guarantee
        // so the inserts below can never clash with old (repo, pr_number) rows.
        prFileRepository.deleteByRepo(repoKey);
        pullRequestRepository.deleteByRepo(repoKey);
        pullRequestRepository.flush();

        pullRequestRepository.saveAll(prs);
        prFileRepository.saveAll(files);
    }
}
