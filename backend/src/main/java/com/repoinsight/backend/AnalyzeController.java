package com.repoinsight.backend;

import java.util.Map;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import jakarta.servlet.http.HttpServletRequest;

@RestController
public class AnalyzeController {

    private final AnalysisJobService jobs;
    private final GithubRepoInfoClient githubInfo;
    private final AnalysisProperties props;
    private final FixedWindowLimiter limiter;

    @org.springframework.beans.factory.annotation.Autowired
    public AnalyzeController(AnalysisJobService jobs, GithubRepoInfoClient githubInfo, AnalysisProperties props) {
        this(jobs, githubInfo, props, new FixedWindowLimiter(props.requestsPerMinute(), "analysis.requests-per-minute"));
    }

    AnalyzeController(AnalysisJobService jobs, GithubRepoInfoClient githubInfo, AnalysisProperties props,
                      FixedWindowLimiter limiter) {
        this.jobs = jobs;
        this.githubInfo = githubInfo;
        this.props = props;
        this.limiter = limiter;
    }

    @PostMapping("/api/analyze")
    public ResponseEntity<Map<String, Object>> analyze(@RequestBody(required = false) AnalyzeRequest request,
                                                       HttpServletRequest httpRequest) {
        limiter.check(httpRequest.getRemoteAddr());
        RepoUrl repo = RepoUrl.parse(request == null ? null : request.repoUrl());

        // A repo that is already being analyzed needs no new GitHub call
        AnalysisJob job = jobs.findActive(repo);
        if (job == null) {
            long sizeKb = githubInfo.sizeKb(repo);
            long limitKb = props.maxRepoSizeMb() * 1024L;
            if (sizeKb > limitKb) {
                throw new AnalysisException(ErrorCode.REPO_TOO_LARGE,
                        "Repository is " + (sizeKb / 1024) + " MB; the limit is " + props.maxRepoSizeMb() + " MB.");
            }
            job = jobs.submit(repo);
        }
        return ResponseEntity.accepted().body(Map.of("jobId", job.id()));
    }

    @GetMapping("/api/analyze/{jobId}")
    public Map<String, Object> job(@PathVariable String jobId) {
        return jobs.get(jobId).toResponse();
    }
}
