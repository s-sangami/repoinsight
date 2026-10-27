package com.repoinsight.backend;

import java.time.Instant;
import java.util.List;

public record CommitDto(
        String hash,
        String author,
        String email,
        Instant committedAt,
        String message,
        List<String> files
) {}