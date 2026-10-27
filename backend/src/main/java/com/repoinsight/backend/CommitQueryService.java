package com.repoinsight.backend;

import java.util.List;
import java.util.Map;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class CommitQueryService {

    private final CommitRepository commitRepository;

    public CommitQueryService(CommitRepository commitRepository) {
        this.commitRepository = commitRepository;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> getCommits(String repo, int page, int size) {
        if (!commitRepository.existsByRepo(repo)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND,
                    "Repo not ingested yet: " + repo);
        }

        int safePage = Math.max(page, 0);
        int safeSize = Math.min(Math.max(size, 1), 200);

        Page<CommitEntity> result = commitRepository
                .findByRepoOrderByCommittedAtDesc(repo, PageRequest.of(safePage, safeSize));

        List<CommitDto> commits = result.getContent().stream()
                .map(c -> new CommitDto(
                        c.getHash(),
                        c.getAuthor(),
                        c.getEmail(),
                        c.getCommittedAt(),
                        c.getMessage(),
                        c.getFiles().stream().map(CommitFile::getFilePath).toList()))
                .toList();

        return Map.of(
                "repo", repo,
                "page", safePage,
                "size", safeSize,
                "totalElements", result.getTotalElements(),
                "totalPages", result.getTotalPages(),
                "commits", commits
        );
    }
}