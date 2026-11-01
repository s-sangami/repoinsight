package com.repoinsight.backend;

import java.util.Map;

/** Fake OAuth configuration for tests. Nothing here is a real credential. */
final class SettingsAuthTestSupport {

    static final String CLIENT_ID = "Iv1.testclientid";
    static final String CLIENT_SECRET = "test-client-secret-0123456789abcdef";
    static final String CALLBACK = "https://api.example.com/auth/github/callback";
    static final String USER_TOKEN = "gho_FakeUserToken0123456789abcdefABCDEF";
    static final String CODE = "fake-oauth-code-123";

    private SettingsAuthTestSupport() {
    }

    static Map<String, String> env() {
        return Map.of(
                GitHubOAuthCredentials.CLIENT_ID_VARIABLE, CLIENT_ID,
                GitHubOAuthCredentials.CLIENT_SECRET_VARIABLE, CLIENT_SECRET,
                GitHubOAuthCredentials.CALLBACK_VARIABLE, CALLBACK);
    }

    static GitHubOAuthCredentials credentials() {
        Map<String, String> env = env();
        return new GitHubOAuthCredentials(env::get);
    }

    static GitHubOAuthCredentials missingCredentials() {
        return new GitHubOAuthCredentials(name -> null);
    }
}
