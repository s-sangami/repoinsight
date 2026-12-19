package com.repoinsight.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.sun.net.httpserver.HttpServer;

import tools.jackson.databind.json.JsonMapper;

/** The fallback rules of ask.py against a local fake server. No real model and no real key. */
class OpenAiCompatibleClientTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String PLACEHOLDER_KEY = "placeholder-not-a-real-key";

    /** One canned reply: status, body, optional Retry-After header, optional delay in ms. */
    private record Reply(int status, String body, String retryAfter, long delayMs) {
        static Reply ok(String content, String model) {
            return new Reply(200, "{\"model\":\"" + model + "\",\"choices\":[{\"message\":{\"content\":\"" + content
                    + "\"},\"finish_reason\":\"stop\"}]}", null, 0);
        }
        static Reply status(int code, String body) { return new Reply(code, body, null, 0); }
    }

    private HttpServer server;
    private final List<Reply> replies = new ArrayList<>();
    private final List<String> requestedModels = new CopyOnWriteArrayList<>();
    private final List<String> authHeaders = new CopyOnWriteArrayList<>();

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1beta/openai/chat/completions", ex -> {
            String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            requestedModels.add(JSON.readTree(body).path("model").asString());
            authHeaders.add(String.valueOf(ex.getRequestHeaders().getFirst("Authorization")));
            Reply r = replies.get(Math.min(requestedModels.size() - 1, replies.size() - 1));
            try {
                if (r.delayMs() > 0) {
                    Thread.sleep(r.delayMs());
                }
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            byte[] out = r.body().getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            if (r.retryAfter() != null) {
                ex.getResponseHeaders().add("Retry-After", r.retryAfter());
            }
            try {
                ex.sendResponseHeaders(r.status(), out.length);
                ex.getResponseBody().write(out);
            } catch (IOException ignored) { // the client gave up (timeout test)
            } finally {
                ex.close();
            }
        });
        server.setExecutor(java.util.concurrent.Executors.newCachedThreadPool()); // a slow reply must not block the next request
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private OpenAiCompatibleClient client(Duration timeout, String... models) {
        ChatProperties props = new ChatProperties(true, PLACEHOLDER_KEY,
                "http://127.0.0.1:" + server.getAddress().getPort() + "/v1beta/openai/", List.of(models), timeout,
                4096, 5, 2, 0.5, 20000, 3, 10);
        return new OpenAiCompatibleClient(props, JSON);
    }

    @Test
    void answersFromTheFirstModelAndSendsTheKeyAsABearerToken() {
        replies.add(Reply.ok("hello [1]", "m1-served"));
        LlmClient.Completion c = client(Duration.ofSeconds(5), "m1", "m2").complete("sys", "user");
        assertEquals("hello [1]", c.text());
        assertEquals("m1-served", c.model());
        assertEquals(List.of("m1"), requestedModels);
        assertEquals(List.of("Bearer " + PLACEHOLDER_KEY), authHeaders);
    }

    @Test
    void movesToTheNextModelOn503() {
        replies.add(Reply.status(503, "{\"error\":\"busy\"}"));
        replies.add(Reply.ok("from the second", "m2"));
        LlmClient.Completion c = client(Duration.ofSeconds(5), "m1", "m2").complete("sys", "user");
        assertEquals("from the second", c.text());
        assertEquals(List.of("m1", "m2"), requestedModels);
    }

    @Test
    void movesToTheNextModelOnABlankAnswer() {
        replies.add(Reply.ok("   ", "m1"));
        replies.add(Reply.ok("real answer", "m2"));
        assertEquals("real answer", client(Duration.ofSeconds(5), "m1", "m2").complete("s", "u").text());
        assertEquals(List.of("m1", "m2"), requestedModels);
    }

    @Test
    void movesToTheNextModelOnATimeout() {
        replies.add(new Reply(200, "{}", null, 1500)); // slower than the 300 ms timeout
        replies.add(Reply.ok("fast one", "m2"));
        assertEquals("fast one", client(Duration.ofMillis(300), "m1", "m2").complete("s", "u").text());
        assertEquals(List.of("m1", "m2"), requestedModels);
    }

    @Test
    void whenEveryModelFailsItIsLlmUnavailableWithTheProvidersRetryAfter() {
        replies.add(new Reply(503, "{\"error\":{\"message\":\"secret account detail\"}}", "24", 0));
        LlmUnavailableException e = assertThrows(LlmUnavailableException.class,
                () -> client(Duration.ofSeconds(5), "m1", "m2").complete("s", "u"));
        assertEquals(24L, e.retryAfterSeconds());
        assertEquals(List.of("m1", "m2"), requestedModels);
        assertTrue(e.getMessage().contains("24 seconds"));
        assertFalse(e.getMessage().contains("secret"), "provider text must not reach the caller");
    }

    @Test
    void retryAfterCanComeFromTheErrorBody() {
        replies.add(Reply.status(503, "{\"error\":{\"retry_after\": 7}}"));
        LlmUnavailableException e = assertThrows(LlmUnavailableException.class,
                () -> client(Duration.ofSeconds(5), "m1").complete("s", "u"));
        assertEquals(7L, e.retryAfterSeconds());
    }

    @Test
    void anyOtherErrorStopsAtOnceWithoutTryingTheNextModel() {
        replies.add(Reply.status(401, "{\"error\":\"bad key " + PLACEHOLDER_KEY + "\"}"));
        replies.add(Reply.ok("should not be reached", "m2"));
        LlmUnavailableException e = assertThrows(LlmUnavailableException.class,
                () -> client(Duration.ofSeconds(5), "m1", "m2").complete("s", "u"));
        assertEquals(List.of("m1"), requestedModels);
        assertNull(e.retryAfterSeconds());
        assertFalse(e.getMessage().contains(PLACEHOLDER_KEY), "the key must never appear in a message");
    }

    @Test
    void anAnswerCutOffAtTheTokenLimitSaysSo() {
        replies.add(new Reply(200, "{\"choices\":[{\"message\":{\"content\":\"partial\"},\"finish_reason\":\"length\"}]}", null, 0));
        LlmClient.Completion c = client(Duration.ofSeconds(5), "m1").complete("s", "u");
        assertTrue(c.text().endsWith("[answer cut off at the max_tokens limit]"));
        assertEquals("m1", c.model(), "falls back to the requested model when the reply names none");
    }

    @Test
    void anUnreachableServerIsLlmUnavailable() {
        server.stop(0);
        assertThrows(LlmUnavailableException.class, () -> client(Duration.ofSeconds(2), "m1").complete("s", "u"));
    }

    @Test
    void fallbackModelNameAppearsInResponseMetadataOn503() {
        replies.add(Reply.status(503, "{\"error\":\"busy\"}"));
        replies.add(Reply.ok("fallback answer", "fallback-served"));
        LlmClient.Completion c = client(Duration.ofSeconds(5), "primary", "fallback").complete("sys", "user");
        assertEquals("fallback answer", c.text());
        assertEquals("fallback-served", c.model());
        assertEquals(List.of("primary", "fallback"), requestedModels);
    }

    @Test
    void fallbackModelNameAppearsInResponseMetadataOnTimeout() {
        replies.add(new Reply(200, "{}", null, 1500));
        replies.add(Reply.ok("fast fallback", "fallback-served"));
        LlmClient.Completion c = client(Duration.ofMillis(300), "primary", "fallback").complete("sys", "user");
        assertEquals("fast fallback", c.text());
        assertEquals("fallback-served", c.model());
        assertEquals(List.of("primary", "fallback"), requestedModels);
    }

    @Test
    void a404StopsTheChainAndMentionsTheModelAndAppChatModels() {
        replies.add(Reply.status(404, "{\"error\":\"model not found\"}"));
        replies.add(Reply.ok("should not be reached", "m2"));
        LlmUnavailableException e = assertThrows(LlmUnavailableException.class,
                () -> client(Duration.ofSeconds(5), "bad-model", "m2").complete("s", "u"));
        assertEquals(List.of("bad-model"), requestedModels, "404 must not try the next model");
        assertFalse(e.getMessage().contains("bad-model"), "model name must not leak to the client");
        assertFalse(e.getMessage().contains("APP_CHAT_MODELS"), "internal config hint must not leak to the client");
    }

    @Test
    void fallbackWithThoughtSignatureInResponseBody() {
        replies.add(Reply.status(503, "{\"error\":\"busy\"}"));
        String body = "{\"model\":\"fallback-served\",\"choices\":[{\"message\":{\"content\":\"thought answer\"},"
                + "\"finish_reason\":\"stop\"}],\"extra_content\":{\"google\":{\"thought_signature\":\"abc123sig\"}}}";
        replies.add(new Reply(200, body, null, 0));
        LlmClient.Completion c = client(Duration.ofSeconds(5), "primary", "fallback").complete("sys", "user");
        assertEquals("thought answer", c.text());
        assertEquals("fallback-served", c.model());
        assertEquals(List.of("primary", "fallback"), requestedModels);
    }
}
