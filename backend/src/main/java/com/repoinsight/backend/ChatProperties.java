package com.repoinsight.backend;

import java.time.Duration;
import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Settings for POST /api/repos/{owner}/{repo}/chat (docs/chat-api.md). The API key comes from the
 * GEMINI_API_KEY environment variable only (see application.properties) and is never printed:
 * {@link #toString()} leaves it out.
 */
@ConfigurationProperties(prefix = "app.chat")
public record ChatProperties(
        @DefaultValue("false") boolean enabled,
        @DefaultValue("") String apiKey,
        @DefaultValue("https://generativelanguage.googleapis.com/v1beta/openai/") String baseUrl,
        @DefaultValue({"gemini-3.8-flash", "gemini-3.5-flash-lite"}) List<String> models,
        @DefaultValue("45s") Duration timeout,
        @DefaultValue("4096") int maxOutputTokens,
        @DefaultValue("5") int topK,
        @DefaultValue("2") int maxPerFile,
        @DefaultValue("0.5") double bm25Weight,
        @DefaultValue("20000") int maxChunks,
        @DefaultValue("3") int cacheRepos,
        @DefaultValue("10") int requestsPerMinute
) {
    static final double TEMPERATURE = 0.1;

    public boolean keyConfigured() {
        return apiKey != null && !apiKey.isBlank();
    }

    @Override
    public String toString() {
        return "ChatProperties[enabled=" + enabled + ", baseUrl=" + baseUrl + ", models=" + models
                + ", topK=" + topK + ", maxPerFile=" + maxPerFile + ", bm25Weight=" + bm25Weight + "]";
    }
}
