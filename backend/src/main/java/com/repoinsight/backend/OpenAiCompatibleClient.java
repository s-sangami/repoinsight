package com.repoinsight.backend;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.net.http.HttpClient;
import java.net.http.HttpTimeoutException;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * One OpenAI-compatible /chat/completions client (Gemini's OpenAI endpoint in production, OmniRoute
 * for local development) with an ordered model list, as in ask.py: the next model is tried when one
 * answers 503, takes longer than the timeout, or returns a blank answer. Any other failure stops at
 * once with {@link LlmUnavailableException}.
 *
 * <p>The key goes in the Authorization header only. Headers are never logged, and provider error
 * text is never logged or copied into the exception message; only the HTTP status and a sanitised
 * error code are logged.
 */
@Component
@ConditionalOnProperty(prefix = "app.chat", name = "enabled", havingValue = "true")
public class OpenAiCompatibleClient implements LlmClient {

    private static final Logger log = LoggerFactory.getLogger(OpenAiCompatibleClient.class);
    private static final Pattern RETRY_AFTER_IN_BODY = Pattern.compile("\"retry_after\"\\s*:\\s*(\\d+)");

    /** A failure worth retrying with the next model. */
    private static final class ModelFailed extends Exception {
        final Long retryAfterSeconds;

        ModelFailed(String message, Long retryAfterSeconds) {
            super(message);
            this.retryAfterSeconds = retryAfterSeconds;
        }
    }

    private final ChatProperties props;
    private final JsonMapper json;
    private final RestClient client;

    @Autowired
    public OpenAiCompatibleClient(ChatProperties props, JsonMapper json) {
        this(props, json, withTimeouts(RestClient.builder(), props));
    }

    private static RestClient.Builder withTimeouts(RestClient.Builder builder, ChatProperties props) {
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(props.timeout()).build());
        factory.setReadTimeout(props.timeout());
        return builder.requestFactory(factory);
    }

    OpenAiCompatibleClient(ChatProperties props, JsonMapper json, RestClient.Builder builder) {
        this.props = props;
        this.json = json;
        String base = props.baseUrl().endsWith("/") ? props.baseUrl() : props.baseUrl() + "/";
        builder.baseUrl(base).defaultHeader("User-Agent", "RepoInsight");
        if (props.keyConfigured()) {
            builder.defaultHeader("Authorization", "Bearer " + props.apiKey());
        }
        this.client = builder.build();
    }

    @Override
    public Completion complete(String system, String user) {
        Long retryAfter = null;
        List<String> models = props.models();
        for (int i = 0; i < models.size(); i++) {
            String model = models.get(i);
            try {
                return call(model, system, user);
            } catch (ModelFailed e) {
                log.warn("Model {} failed ({}){}", model, e.getMessage(),
                        i + 1 < models.size() ? ", trying " + models.get(i + 1) : "");
                if (e.retryAfterSeconds != null) {
                    retryAfter = e.retryAfterSeconds;
                }
            }
        }
        throw new LlmUnavailableException("The language model is busy; try again "
                + (retryAfter == null ? "shortly." : "in " + retryAfter + " seconds."), retryAfter);
    }

    private Completion call(String model, String system, String user) throws ModelFailed {
        Map<String, Object> body = Map.of(
                "model", model,
                "max_tokens", props.maxOutputTokens(),
                "temperature", ChatProperties.TEMPERATURE,
                "stream", false,
                "messages", List.of(Map.of("role", "system", "content", system),
                                    Map.of("role", "user", "content", user)));
        String raw;
        try {
            raw = client.post().uri("chat/completions").contentType(MediaType.APPLICATION_JSON)
                    .body(json.writeValueAsString(body)).retrieve().body(String.class);
        } catch (RestClientResponseException e) {
            int status = e.getStatusCode().value();
            Long retry = retryAfter(e);
            if (status == 503) {
                throw new ModelFailed("503", retry);
            }
            if (status == 404) {
                log.error("Model {} is not available for this key; check APP_CHAT_MODELS", model);
                throw new ModelFailed("404", null);
            }
            String errorCode = extractErrorCode(e.getResponseBodyAsString());
            if (errorCode != null) {
                log.warn("Model {} returned HTTP {} (error code: {})", model, status, errorCode);
            } else {
                log.warn("Model {} returned HTTP {}", model, status);
            }
            throw new LlmUnavailableException(switch (status) {
                case 401, 403 -> "The language model service rejected our credentials.";
                case 429 -> "The language model is rate limited; try again later.";
                default -> "The language model service returned an error (HTTP " + status + ").";
            }, retry);
        } catch (ResourceAccessException e) {
            if (isTimeout(e)) {
                throw new ModelFailed("no answer within " + props.timeout().toSeconds() + "s", null);
            }
            log.warn("Could not reach the language model service: {}", e.getMessage());
            throw new LlmUnavailableException("The language model service could not be reached.", null);
        }

        JsonNode data;
        try {
            data = json.readTree(raw == null ? "" : raw);
        } catch (RuntimeException e) {
            throw new LlmUnavailableException("The language model service returned an unreadable response.", null);
        }
        JsonNode choice = data.path("choices").path(0);
        String text = choice.path("message").path("content").asString("");
        if (text.isBlank()) {
            if (choice.isMissingNode()) {
                String errorCode = extractErrorCode(raw);
                if (errorCode != null) {
                    log.warn("Model {} response had no choices (error code: {})", model, errorCode);
                } else {
                    log.warn("Model {} response had no choices", model);
                }
                throw new LlmUnavailableException("The language model service returned an unexpected response.", null);
            }
            throw new ModelFailed("empty answer (finish_reason: " + choice.path("finish_reason").asString("?") + ")", null);
        }
        if ("length".equals(choice.path("finish_reason").asString(""))) {
            text += "\n\n[answer cut off at the max_tokens limit]";
        }
        String served = data.path("model").asString("");
        return new Completion(text, served.isBlank() ? model : served);
    }

    private static boolean isTimeout(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof HttpTimeoutException || t instanceof SocketTimeoutException) {
                return true;
            }
        }
        return false;
    }

    /** Retry-After header (seconds), else a retry_after field in the error body; null when neither is there. */
    private static Long retryAfter(RestClientResponseException e) {
        String header = e.getResponseHeaders() == null ? null : e.getResponseHeaders().getFirst("Retry-After");
        if (header != null && header.trim().matches("\\d+")) {
            return Long.parseLong(header.trim());
        }
        Matcher m = RETRY_AFTER_IN_BODY.matcher(e.getResponseBodyAsString());
        return m.find() ? Long.parseLong(m.group(1)) : null;
    }

    private String extractErrorCode(String body) {
        if (body == null || body.isBlank()) return null;
        try {
            JsonNode root = json.readTree(body);
            JsonNode errorNode;
            if (root.isArray()) {
                errorNode = root.path(0).path("error");
            } else {
                errorNode = root.path("error");
            }
            if (errorNode.isMissingNode()) return null;
            String status = errorNode.path("status").asString("");
            if (!status.isBlank()) return sanitiseCode(status);
            String code = errorNode.path("code").asString("");
            return code.isBlank() ? null : sanitiseCode(code);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static String sanitiseCode(String s) {
        String clean = s.codePoints()
                .filter(cp -> cp >= 0x20 && cp != 0x7F && cp != 0x85 && cp != 0x2028 && cp != 0x2029)
                .collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append)
                .toString()
                .strip();
        return clean.length() <= 64 ? clean : clean.substring(0, 64);
    }

}
