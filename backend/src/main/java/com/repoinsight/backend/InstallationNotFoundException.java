package com.repoinsight.backend;

/**
 * The GitHub App installation does not exist (removed, or never made). Reported as REPO_NOT_FOUND
 * for now: the contract has no installation code yet. When it gets one (the contract update is
 * pending), change the code here and nowhere else.
 */
public class InstallationNotFoundException extends AnalysisException {

    public InstallationNotFoundException(long installationId) {
        super(ErrorCode.REPO_NOT_FOUND, "GitHub App installation " + installationId + " was not found.");
    }
}
