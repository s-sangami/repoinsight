package com.repoinsight.backend;

import java.util.Map;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@ConditionalOnProperty(name = "app.sync.enabled", havingValue = "true", matchIfMissing = true)
public class PrController {

    private final PrService prService;

    public PrController(PrService prService) {
        this.prService = prService;
    }

    @PostMapping("/prs/sync")
    public Map<String, Object> sync(
            @RequestParam String repo,
            @RequestParam(defaultValue = "500") int maxPrs) {
        return prService.sync(repo, maxPrs);
    }

    @GetMapping("/prs")
    public Map<String, Object> prs(
            @RequestParam String repo,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size) {
        return prService.list(repo, page, size);
    }
}
