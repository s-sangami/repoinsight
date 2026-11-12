package com.repoinsight.backend;

import java.io.IOException;

/** Where the scorer gets the git history from: the git CLI in production, fixtures in the parity test. */
public interface GitHistorySource {

    ScoringHistory read() throws IOException, InterruptedException;
}
