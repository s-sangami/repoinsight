package com.repoinsight.backend;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/**
 * The onboarding guide of an analysed repo (docs/api-contract.md section 3.7). Safe to poll: a repo
 * whose index is pending or missing still answers 200 with {@code status} saying so. Only a repo with
 * no stored analysis at all is a 404 REPO_NOT_FOUND. This replaces the old placeholder
 * {@code GET /api/onboarding?repoUrl=...}, which was removed (nothing called it).
 */
@RestController
public class OnboardingController {

    private final OnboardingService onboarding;

    public OnboardingController(OnboardingService onboarding) {
        this.onboarding = onboarding;
    }

    @GetMapping("/api/repos/{owner}/{repo}/onboarding")
    public ResponseEntity<OnboardingResponse> onboarding(@PathVariable String owner, @PathVariable String repo) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(onboarding.guide(RepoUrl.of(owner, repo)));
    }
}
