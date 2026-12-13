package com.repoinsight.backend;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/**
 * The onboarding guide of an analysed repo. Safe to poll: a repo whose index is pending, failed or
 * missing still answers 200 with {@code indexStatus} saying so and no guide. Only a repo that was
 * never analysed is a 404.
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
