package com.repoinsight.backend;

import java.util.Map;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class IngestController {

    private final IngestService ingestService;
    private final CommitQueryService commitQueryService;

    public IngestController(IngestService ingestService, CommitQueryService commitQueryService) {
        this.ingestService = ingestService;
        this.commitQueryService = commitQueryService;
    }

    @PostMapping("/ingest")
    public Map<String, Object> ingest(@RequestBody IngestRequest request) throws Exception {
        return ingestService.ingest(request.repoUrl());
    }

    @GetMapping("/commits")
    public Map<String, Object> commits(
            @RequestParam String repo,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size) {
        return commitQueryService.getCommits(repo, page, size);
    }
}

record IngestRequest(String repoUrl) {}