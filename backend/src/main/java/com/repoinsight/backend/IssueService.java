package com.repoinsight.backend;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;

@Service
public class IssueService {

    private static final int PER_PAGE = 100;
    private static final int MAX_PAGES = 10; // 1000 items max for now

    private final RestClient client;
    private final IssueRepository issueRepository;

    public IssueService(IssueRepository issueRepository,
                        @Value("${github.token:}") String token) {
        this.issueRepository = issueRepository;

        RestClient.Builder builder = RestClient.builder()
                .baseUrl("https://api.github.com")
                .defaultHeader("Accept", "application/vnd.github+json")
                .defaultHeader("X-GitHub-Api-Version", "2022-11-28")
                .defaultHeader("User-Agent", "RepoInsight");
        if (token != null && !token.isBlank()) {
            builder.defaultHeader("Authorization", "Bearer " + token);
        }
        this.client = builder.build();
    }

    @Transactional
    public Map<String, Object> sync(String repoUrl) {
        String[] parts = ownerAndName(repoUrl);
        String owner = parts[0];
        String name = parts[1];
        String repoKey = owner + "-" + name;

        // 1. Fetch everything first, so a failure never wipes existing data
        List<IssueEntity> toSave = new ArrayList<>();
        int fetchedItems = 0;

        for (int page = 1; page <= MAX_PAGES; page++) {
            GithubIssue[] batch;
            try {
                batch = client.get()
                        .uri("/repos/{o}/{r}/issues?state=all&per_page={pp}&page={p}",
                                owner, name, PER_PAGE, page)
                        .retrieve()
                        .body(GithubIssue[].class);
            } catch (HttpClientErrorException e) {
                throw new ResponseStatusException(e.getStatusCode(),
                        "GitHub API error: " + e.getStatusText());
            }
            if (batch == null || batch.length == 0) break;
            fetchedItems += batch.length;

            for (GithubIssue g : batch) {
                if (g.pullRequest() != null) continue; // skip pull requests
                IssueEntity e = new IssueEntity();
                e.setRepo(repoKey);
                e.setIssueNumber(g.number());
                String title = g.title() == null ? "" : g.title();
                e.setTitle(title.length() > 1000 ? title.substring(0, 1000) : title);
                e.setState(g.state());
                e.setCreatedAt(g.createdAt());
                e.setClosedAt(g.closedAt());
                String labels = g.labels() == null ? "" : g.labels().stream()
                        .map(GithubIssue.Label::name)
                        .collect(Collectors.joining(","));
                e.setLabels(labels.length() > 1000 ? labels.substring(0, 1000) : labels);
                toSave.add(e);
            }
            if (batch.length < PER_PAGE) break;
        }

        // 2. Replace stored issues for this repo
        issueRepository.deleteByRepo(repoKey);
        issueRepository.flush();
        issueRepository.saveAll(toSave);

        return Map.of(
                "repo", repoKey,
                "fetchedItems", fetchedItems,
                "issuesStored", toSave.size()
        );
    }

    @Transactional(readOnly = true)
    public Map<String, Object> list(String repo, int page, int size) {
        if (!issueRepository.existsByRepo(repo)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND,
                    "No issues stored for: " + repo + " (call POST /issues/sync first)");
        }
        int safePage = Math.max(page, 0);
        int safeSize = Math.min(Math.max(size, 1), 200);

        Page<IssueEntity> result = issueRepository.findByRepoOrderByIssueNumberDesc(
                repo, PageRequest.of(safePage, safeSize));

        List<IssueDto> issues = result.getContent().stream()
                .map(i -> new IssueDto(
                        i.getIssueNumber(),
                        i.getTitle() == null ? "" : i.getTitle(),
                        i.getState() == null ? "" : i.getState(),
                        i.getLabels() == null || i.getLabels().isBlank()
                                ? List.of() : List.of(i.getLabels().split(",")),
                        i.getCreatedAt(),
                        i.getClosedAt()))
                .toList();

        return Map.of(
                "repo", repo,
                "page", safePage,
                "size", safeSize,
                "totalElements", result.getTotalElements(),
                "totalPages", result.getTotalPages(),
                "issues", issues
        );
    }

    // "https://github.com/owner/name(.git)" -> ["owner", "name"]
    private String[] ownerAndName(String url) {
        String cleaned = url.replaceAll("/+$", "").replaceAll("\\.git$", "");
        String[] parts = cleaned.split("/");
        if (parts.length < 2) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid repo URL");
        }
        return new String[] { parts[parts.length - 2], parts[parts.length - 1] };
    }
}