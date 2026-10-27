package com.repoinsight.backend;

import java.time.Instant;
import java.util.List;

public record IssueDto(
        long number,
        String title,
        String state,
        List<String> labels,
        Instant createdAt,
        Instant closedAt
) {}