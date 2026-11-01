package com.repoinsight.backend;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.function.Function;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * The OAuth client id, secret and callback URL, read only from the process environment
 * (GITHUB_CLIENT_ID, GITHUB_CLIENT_SECRET, GITHUB_OAUTH_CALLBACK_URL), never from
 * application.properties. Read on first use, so an app without them still starts; a missing or
 * unusable value then fails closed with INTERNAL_ERROR. A failure is not cached, so fixing the
 * environment takes effect on the next call. Nothing here is logged or put in a message.
 */
@Component
public class GitHubOAuthCredentials {

    static final String CLIENT_ID_VARIABLE = "GITHUB_CLIENT_ID";
    static final String CLIENT_SECRET_VARIABLE = "GITHUB_CLIENT_SECRET";
    static final String CALLBACK_VARIABLE = "GITHUB_OAUTH_CALLBACK_URL";

    private record Loaded(String clientId, String clientSecret, String callbackUrl) {
        @Override
        public String toString() {
            return "Loaded[redacted]";
        }
    }

    private final Function<String, String> env;
    private volatile Loaded loaded;

    @Autowired
    public GitHubOAuthCredentials() {
        this(System::getenv);
    }

    GitHubOAuthCredentials(Function<String, String> env) {
        this.env = env;
    }

    public String clientId() {
        return load().clientId();
    }

    public String callbackUrl() {
        return load().callbackUrl();
    }

    /** Sends the code and secret to GitHub: only the exchange client should call this. */
    String clientSecret() {
        return load().clientSecret();
    }

    /**
     * A signing key for one purpose ("state", "session"), derived from the client secret so there is
     * no extra secret to manage. Rotating the secret signs everyone out.
     */
    byte[] signingKey(String purpose) {
        return hmac(load().clientSecret().getBytes(StandardCharsets.UTF_8),
                ("repoinsight/" + purpose + "/v1").getBytes(StandardCharsets.UTF_8));
    }

    static byte[] hmac(byte[] key, byte[] data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(data);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256 is not available", e);
        }
    }

    private Loaded load() {
        Loaded current = loaded;
        if (current != null) {
            return current;
        }
        String id = value(CLIENT_ID_VARIABLE);
        String secret = value(CLIENT_SECRET_VARIABLE);
        String callback = value(CALLBACK_VARIABLE);
        if (!isUsableCallback(callback)) {
            throw notConfigured();
        }
        current = new Loaded(id, secret, callback);
        loaded = current;
        return current;
    }

    private String value(String name) {
        String v = env.apply(name);
        if (v == null || v.isBlank()) {
            throw notConfigured();
        }
        return v.trim();
    }

    /** https, or http only for localhost development. */
    private static boolean isUsableCallback(String url) {
        try {
            URI uri = URI.create(url);
            String host = uri.getHost();
            if (host == null || uri.getFragment() != null) {
                return false;
            }
            return "https".equals(uri.getScheme())
                    || ("http".equals(uri.getScheme()) && (host.equals("localhost") || host.equals("127.0.0.1")));
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static AnalysisException notConfigured() {
        return new AnalysisException(ErrorCode.INTERNAL_ERROR, "GitHub sign-in is not configured.");
    }

    @Override
    public String toString() {
        return "GitHubOAuthCredentials[redacted]";
    }
}
