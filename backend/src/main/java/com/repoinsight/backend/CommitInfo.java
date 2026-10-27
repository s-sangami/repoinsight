package com.repoinsight.backend;

import java.time.Instant;
import java.util.List;

public record CommitInfo(
        String hash,
        String author,
        String email,
        Instant timestamp,
        String message,
        List<String> files
) {}