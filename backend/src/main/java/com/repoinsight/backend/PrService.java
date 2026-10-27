package com.repoinsight.backend;

import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class PrService {

    private static final Logger log = LoggerFactory.getLogger(PrService.class);
    private static final int MAX_PRS_LIMIT = 1000;

    private final PrFetchService fetchService;
    private final PrStoreService storeService;
    private final PullRequestRepository pullRequestRepository;

    public PrService(PrFetchService fetchService,
                     PrStoreService storeService,
                     PullRequestRepository pullRequestRepository) {
        this.fetchService = fetchService;
        this.storeService = storeService;
        this.pullRequestRepository = pullRequestRepository;
    }

    // Not @Transactional: GitHub fetching must not hold a DB transaction open.
    public Map<String, Object> sync(String repo, int maxPrs) {
        String[] parts = repo == null ? new String[0] : repo.split("/", -1);
        if (parts.length != 2 || parts[0].isBlank() || parts[1].isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "repo must be in the form owner/name");
        }
        if (maxPrs < 1) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "maxPrs must be at least 1");
        }
        int cap = Math.min(maxPrs, MAX_PRS_LIMIT);
        String owner = parts[0];
        String name = parts[1];
        String repoKey = owner + "-" + name;

        // 1. Fetch everything first (no transaction), so a failure never wipes existing data
        PrFetchService.FetchResult fetched = fetchService.fetch(owner, name, repoKey, cap);

        // 2. Delete + re-insert in one transaction
        storeService.replace(repoKey, fetched.prs(), fetched.files());

        log.info("PR sync for {}: {} PRs, {} files, maxPrsReached={}",
                repoKey, fetched.prs().size(), fetched.files().size(), fetched.maxPrsReached());

        return Map.of(
                "repo", repoKey,
                "prs", fetched.prs().size(),
                "files", fetched.files().size(),
                "maxPrsReached", fetched.maxPrsReached()
        );
    }

    @Transactional(readOnly = true)
    public Map<String, Object> list(String repo, int page, int size) {
        int safePage = Math.max(page, 0);
        int safeSize = Math.min(Math.max(size, 1), 200);

        Page<PullRequestEntity> result = pullRequestRepository.findByRepoOrderByPrNumberDesc(
                repo, PageRequest.of(safePage, safeSize));

        List<PrDto> prs = result.getContent().stream()
                .map(p -> new PrDto(
                        p.getPrNumber(),
                        p.getTitle() == null ? "" : p.getTitle(),
                        p.getState() == null ? "" : p.getState(),
                        p.getAuthor(),
                        p.getCreatedAt(),
                        p.getMergedAt(),
                        p.getClosedAt()))
                .toList();

        return Map.of(
                "repo", repo,
                "page", safePage,
                "size", safeSize,
                "totalElements", result.getTotalElements(),
                "totalPages", result.getTotalPages(),
                "prs", prs
        );
    }
}
