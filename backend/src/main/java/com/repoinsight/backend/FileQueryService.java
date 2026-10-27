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
public class FileQueryService {

    private final CommitFileRepository fileRepository;
    private final CommitRepository commitRepository;

    public FileQueryService(CommitFileRepository fileRepository, CommitRepository commitRepository) {
        this.fileRepository = fileRepository;
        this.commitRepository = commitRepository;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> getFiles(String repo, int page, int size) {
        if (!commitRepository.existsByRepo(repo)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND,
                    "Repo not ingested yet: " + repo);
        }

        int safePage = Math.max(page, 0);
        int safeSize = Math.min(Math.max(size, 1), 200);

        Page<FileStats> result = fileRepository.findFileStats(repo, PageRequest.of(safePage, safeSize));

        List<Map<String, Object>> files = result.getContent().stream()
                .map(s -> Map.<String, Object>of(
                        "path", s.getFilePath(),
                        "timesChanged", s.getTimesChanged(),
                        "authorCount", s.getAuthorCount(),
                        "firstSeen", s.getFirstSeen(),
                        "lastChanged", s.getLastChanged()))
                .toList();

        return Map.of(
                "repo", repo,
                "page", safePage,
                "size", safeSize,
                "totalElements", result.getTotalElements(),
                "totalPages", result.getTotalPages(),
                "files", files
        );
    }
}