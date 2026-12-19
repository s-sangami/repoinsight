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

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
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
    void noChoicesResponseDoesNotLogBodyText() {
        String secretBody = "{\"secret_detail\":\"internal-account-7\",\"model\":\"m1\"}";
        replies.add(new Reply(200, secretBody, null, 0));

        ListAppender<ILoggingEvent> logs = attachLogCapture();
        assertThrows(LlmUnavailableException.class,
                () -> client(Duration.ofSeconds(5), "m1").complete("s", "u"));
        detachLogCapture(logs);

        String allLogs = logs.list.stream().map(ILoggingEvent::getFormattedMessage)
                .reduce("", (a, b) -> a + "\n" + b);
        assertFalse(allLogs.contains("internal-account-7"), "response body must not appear in logs");
        assertFalse(allLogs.contains("secret_detail"), "response body keys must not appear in logs");
        assertTrue(allLogs.contains("m1"), "model name should be logged");
        assertTrue(allLogs.contains("no choices"), "log should mention no choices");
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
    void a404FallsToTheNextModelAndTheSecondModelAnswers() {
        replies.add(Reply.status(404, "{\"error\":\"model not found\"}"));
        replies.add(Reply.ok("from fallback", "m2-served"));
        LlmClient.Completion c = client(Duration.ofSeconds(5), "bad-model", "m2").complete("s", "u");
        assertEquals("from fallback", c.text());
        assertEquals("m2-served", c.model(), "response metadata must name the model that answered");
        assertEquals(List.of("bad-model", "m2"), requestedModels);
    }

    @Test
    void allModels404ProducesGenericMessageAndOneErrorPerModel() {
        replies.add(Reply.status(404, "{\"error\":\"not found\"}"));

        ListAppender<ILoggingEvent> logs = attachLogCapture();
        LlmUnavailableException e = assertThrows(LlmUnavailableException.class,
                () -> client(Duration.ofSeconds(5), "m1", "m2").complete("s", "u"));
        detachLogCapture(logs);

        assertEquals(List.of("m1", "m2"), requestedModels, "both models must be tried");
        assertEquals("The language model is busy; try again shortly.", e.getMessage(),
                "must be the exact generic LlmUnavailable message");
        assertFalse(e.getMessage().contains("m1"), "model name must not leak to the client");
        assertFalse(e.getMessage().contains("APP_CHAT_MODELS"), "internal config hint must not leak to the client");

        List<ILoggingEvent> errors = logs.list.stream()
                .filter(ev -> ev.getLevel().toString().equals("ERROR"))
                .toList();
        assertEquals(2, errors.size(), "one ERROR log per 404 model");
        assertTrue(errors.get(0).getFormattedMessage().contains("m1"), "first ERROR names model m1");
        assertTrue(errors.get(0).getFormattedMessage().contains("APP_CHAT_MODELS"), "first ERROR mentions APP_CHAT_MODELS");
        assertTrue(errors.get(1).getFormattedMessage().contains("m2"), "second ERROR names model m2");
        assertTrue(errors.get(1).getFormattedMessage().contains("APP_CHAT_MODELS"), "second ERROR mentions APP_CHAT_MODELS");
    }

    @Test
    void providerErrorLogDoesNotContainResponseText() {
        String secretBody = "{\"error\":{\"code\":\"RATE_LIMIT\",\"message\":\"secret account detail XYZ\"}}";
        replies.add(Reply.status(429, secretBody));

        ListAppender<ILoggingEvent> logs = attachLogCapture();
        assertThrows(LlmUnavailableException.class,
                () -> client(Duration.ofSeconds(5), "m1").complete("s", "u"));
        detachLogCapture(logs);

        String allLogs = logs.list.stream()
                .map(ILoggingEvent::getFormattedMessage)
                .reduce("", (a, b) -> a + "\n" + b);
        assertFalse(allLogs.contains("secret account detail"), "provider message text must not appear in logs");
        assertTrue(allLogs.contains("RATE_LIMIT"), "error code should be logged");
        assertTrue(allLogs.contains("429"), "HTTP status should be logged");
    }

    private ListAppender<ILoggingEvent> attachLogCapture() {
        var logger = (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory
                .getLogger(OpenAiCompatibleClient.class);
        var appender = new ListAppender<ILoggingEvent>();
        appender.start();
        logger.addAppender(appender);
        return appender;
    }

    private void detachLogCapture(ListAppender<ILoggingEvent> appender) {
        var logger = (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory
                .getLogger(OpenAiCompatibleClient.class);
        logger.detachAppender(appender);
        appender.stop();
    }

    @Test
    void extractsErrorCodeFromArrayShapedBody() {
        String arrayBody = "[{\"error\":{\"code\":\"MODEL_RETIRED\",\"message\":\"secret\"}}]";
        replies.add(Reply.status(400, arrayBody));

        ListAppender<ILoggingEvent> logs = attachLogCapture();
        assertThrows(LlmUnavailableException.class,
                () -> client(Duration.ofSeconds(5), "m1").complete("s", "u"));
        detachLogCapture(logs);

        String allLogs = logs.list.stream().map(ILoggingEvent::getFormattedMessage)
                .reduce("", (a, b) -> a + "\n" + b);
        assertTrue(allLogs.contains("MODEL_RETIRED"), "error code from array body");
        assertFalse(allLogs.contains("secret"), "message text must not appear");
    }

    @Test
    void malformedAndHtmlBodiesDoNotThrow() {
        replies.add(Reply.status(502, "<html><body>Bad Gateway</body></html>"));
        replies.add(Reply.ok("ok", "m2"));

        ListAppender<ILoggingEvent> logs = attachLogCapture();
        assertThrows(LlmUnavailableException.class,
                () -> client(Duration.ofSeconds(5), "m1").complete("s", "u"));
        detachLogCapture(logs);

        String allLogs = logs.list.stream().map(ILoggingEvent::getFormattedMessage)
                .reduce("", (a, b) -> a + "\n" + b);
        assertTrue(allLogs.contains("502"), "HTTP status logged even for unparseable body");
        assertFalse(allLogs.contains("Bad Gateway"), "HTML body must not leak into log");
    }

    @Test
    void errorCodeWithNewlineIsSanitisedInLog() {
        String body = "{\"error\":{\"code\":\"BROKEN\\nINJECTED_LINE\",\"message\":\"x\"}}";
        replies.add(Reply.status(400, body));

        ListAppender<ILoggingEvent> logs = attachLogCapture();
        assertThrows(LlmUnavailableException.class,
                () -> client(Duration.ofSeconds(5), "m1").complete("s", "u"));
        detachLogCapture(logs);

        for (ILoggingEvent ev : logs.list) {
            assertFalse(ev.getFormattedMessage().contains("\n"),
                    "log line must not contain a line break from the error code");
        }
    }

    @Test
    void prefersStatusOverCodeWhenBothExist() {
        String body = "{\"error\":{\"code\":400,\"status\":\"INVALID_ARGUMENT\",\"message\":\"secret\"}}";
        replies.add(Reply.status(400, body));

        ListAppender<ILoggingEvent> logs = attachLogCapture();
        assertThrows(LlmUnavailableException.class,
                () -> client(Duration.ofSeconds(5), "m1").complete("s", "u"));
        detachLogCapture(logs);

        String allLogs = logs.list.stream().map(ILoggingEvent::getFormattedMessage)
                .reduce("", (a, b) -> a + "\n" + b);
        assertTrue(allLogs.contains("INVALID_ARGUMENT"), "status field preferred over code");
        assertFalse(allLogs.contains("secret"), "message text must not appear");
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
