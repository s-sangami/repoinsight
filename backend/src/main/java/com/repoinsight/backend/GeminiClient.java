package com.repoinsight.backend;

import java.net.http.HttpClient;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * A minimal client for Gemini's generateContent REST call, used for the once-per-index overview.
 * It fails soft: any problem (no key, timeout, error status, blocked or empty answer) returns an
 * empty result and a log line, never an exception, and there are no retries. The key goes in a
 * header (never the URL) and is never logged.
 */
@Component
public class GeminiClient {

    private static final Logger log = LoggerFactory.getLogger(GeminiClient.class);
    private static final double TEMPERATURE = 0.1;

    private final GeminiProperties props;
    private final JsonMapper json;
    private final RestClient client;

    @Autowired
    public GeminiClient(GeminiProperties props, JsonMapper json) {
        this(props, json, withTimeouts(RestClient.builder(), props));
    }

    private static RestClient.Builder withTimeouts(RestClient.Builder builder, GeminiProperties props) {
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(props.timeout()).build());
        factory.setReadTimeout(props.timeout());
        return builder.requestFactory(factory);
    }

    /** Tests pass a builder bound to a mock server; it keeps that builder's request factory. */
    GeminiClient(GeminiProperties props, JsonMapper json, RestClient.Builder builder) {
        this.props = props;
        this.json = json;
        builder.baseUrl(props.baseUrl()).defaultHeader("User-Agent", "RepoInsight");
        if (props.configured()) {
            builder.defaultHeader("x-goog-api-key", props.apiKey());
        }
        this.client = builder.build();
    }

    public boolean configured() {
        return props.configured();
    }

    public String model() {
        return props.model();
    }

    /** The answer text, or empty if Gemini is not configured or the call failed. */
    public Optional<String> generate(String system, String user) {
        if (!props.configured()) {
            log.info("GEMINI_API_KEY is not set; skipping the Gemini call");
            return Optional.empty();
        }
        Map<String, Object> body = Map.of(
                "systemInstruction", Map.of("parts", List.of(Map.of("text", system))),
                "contents", List.of(Map.of("role", "user", "parts", List.of(Map.of("text", user)))),
                "generationConfig", Map.of("temperature", TEMPERATURE, "maxOutputTokens", props.maxOutputTokens()));
        try {
            String response = client.post()
                    .uri("/v1beta/models/{model}:generateContent", props.model())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(json.writeValueAsString(body))
                    .retrieve()
                    .body(String.class);
            return text(response);
        } catch (RestClientResponseException e) {
            log.warn("Gemini returned HTTP {} for model {}", e.getStatusCode().value(), props.model());
        } catch (RestClientException e) {
            log.warn("Gemini call failed ({})", e.getClass().getSimpleName());
        } catch (RuntimeException e) {
            log.warn("Gemini response could not be used ({})", e.getClass().getSimpleName());
        }
        return Optional.empty();
    }

    private Optional<String> text(String response) {
        if (response == null || response.isBlank()) {
            return Optional.empty();
        }
        JsonNode parts = json.readTree(response).path("candidates").path(0).path("content").path("parts");
        StringBuilder sb = new StringBuilder();
        for (JsonNode part : parts) {
            sb.append(part.path("text").asString(""));
        }
        String finish = json.readTree(response).path("candidates").path(0).path("finishReason").asString("");
        if ("MAX_TOKENS".equals(finish)) {
            log.warn("Gemini stopped at the output token limit ({} tokens, which may include reasoning); "
                    + "the answer may be cut mid-sentence", props.maxOutputTokens());
        }
        String answer = sb.toString().strip();
        if (answer.isEmpty()) {
            log.warn("Gemini returned no text (finishReason: {})",
                    json.readTree(response).path("candidates").path(0).path("finishReason").asString("none"));
            return Optional.empty();
        }
        return Optional.of(answer);
    }
}
