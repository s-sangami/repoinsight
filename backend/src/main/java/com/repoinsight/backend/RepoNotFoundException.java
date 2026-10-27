package com.repoinsight.backend;

public class RepoNotFoundException extends RuntimeException {

    public RepoNotFoundException(String repo) {
        super("Repository not found on GitHub: " + repo);
    }
}
