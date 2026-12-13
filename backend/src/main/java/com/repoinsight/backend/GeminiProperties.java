package com.repoinsight.backend;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Gemini settings for the once-per-index overview paragraph. The key comes from the GEMINI_API_KEY
 * environment variable only (see application.properties); with it unset the overview is skipped.
 */
@ConfigurationProperties(prefix = "gemini")
public record GeminiProperties(
        @DefaultValue("") String apiKey,
        @DefaultValue("https://generativelanguage.googleapis.com") String baseUrl,
        @DefaultValue("gemini-3.8-flash") String model,
        @DefaultValue("45s") Duration timeout,
        @DefaultValue("4096") int maxOutputTokens
) {
    public boolean configured() {
        return apiKey != null && !apiKey.isBlank();
    }
}
