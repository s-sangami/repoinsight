package com.repoinsight.backend;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Mock onboarding guide. Not in docs/api-contract.md yet. */
@RestController
public class OnboardingController {

    @GetMapping("/api/onboarding")
    public Map<String, Object> onboarding(@RequestParam String repoUrl) {
        RepoUrl repo = RepoUrl.parse(repoUrl);

        String guide = """
                # Getting started with %s

                _This guide is a placeholder; real onboarding content is not generated yet._

                1. Clone the repository and read its README.
                2. Run the analysis (`POST /api/analyze`) to see which files are the riskiest.
                3. Start with the high-risk files' recent history before changing them.
                """.formatted(repo.fullName());

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("repo", repo.fullName());
        body.put("status", "mock");
        body.put("generatedAt", Instant.now().truncatedTo(ChronoUnit.SECONDS).toString());
        body.put("guide", guide);
        return body;
    }
}
