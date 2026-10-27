package com.repoinsight.backend;

import java.time.Instant;

public record PrDto(
        long number,
        String title,
        String state,
        String author,
        Instant createdAt,
        Instant mergedAt,
        Instant closedAt
) {}
