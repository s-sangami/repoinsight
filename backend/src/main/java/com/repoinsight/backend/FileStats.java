package com.repoinsight.backend;

import java.time.Instant;

public interface FileStats {
    String getFilePath();
    Long getTimesChanged();
    Long getAuthorCount();
    Instant getFirstSeen();
    Instant getLastChanged();
}