package com.repoinsight.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.time.Duration;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class GeminiOverviewTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String URL =
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-3.8-flash:generateContent";

    private static GeminiProperties props(String key) {
        return new GeminiProperties(key, "https://generativelanguage.googleapis.com", "gemini-3.8-flash",
                Duration.ofSeconds(5), 512);
    }

    private static final String OK = """
            {"candidates":[{"content":{"parts":[{"text":"A small demo project. "},{"text":"It runs things."}]},
             "finishReason":"STOP"}]}""";

    @Test
    void sendsTheKeyInAHeaderNotTheUrlAndReturnsTheAnswerText() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        GeminiClient client = new GeminiClient(props("secret-key"), JSON, builder);
        server.expect(requestTo(URL))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("x-goog-api-key", "secret-key"))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("\"systemInstruction\"")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("\"temperature\":0.1")))
                .andRespond(withSuccess(OK, MediaType.APPLICATION_JSON));

        Optional<String> answer = client.generate("be brief", "what is this?");

        assertEquals(Optional.of("A small demo project. It runs things."), answer);
        server.verify();
    }

    @Test
    void failsSoftOnAnErrorStatus() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        GeminiClient client = new GeminiClient(props("k"), JSON, builder);
        server.expect(requestTo(URL)).andRespond(withServerError());

        assertEquals(Optional.empty(), client.generate("s", "u")); // no exception, no retry
        server.verify();
    }

    @Test
    void failsSoftOnABlockedOrEmptyAnswerAndOnGarbage() {
        for (String body : new String[] {
                "{\"candidates\":[{\"finishReason\":\"SAFETY\"}]}", "{}", "not json", ""}) {
            RestClient.Builder builder = RestClient.builder();
            MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
            GeminiClient client = new GeminiClient(props("k"), JSON, builder);
            server.expect(requestTo(URL)).andRespond(withSuccess(body, MediaType.APPLICATION_JSON));

            assertEquals(Optional.empty(), client.generate("s", "u"), "body: " + body);
        }
    }

    @Test
    void withoutAKeyNothingIsSent() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        GeminiClient client = new GeminiClient(props(""), JSON, builder);

        assertFalse(client.configured());
        assertEquals(Optional.empty(), client.generate("s", "u"));
        server.verify(); // no request was expected, none was made
    }

    @Test
    void overviewIsEmptyWhenGeminiIsNotConfiguredAndTrimmedWhenItIs() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        OverviewGenerator generator = new OverviewGenerator(new GeminiClient(props("k"), JSON, builder));
        server.expect(requestTo(URL)).andRespond(withSuccess(OK, MediaType.APPLICATION_JSON));

        Optional<OverviewGenerator.Overview> o = generator.generate("a/b", "# Hi", JSON.readTree("{\"files\":[]}"));

        assertEquals("gemini-3.8-flash", o.orElseThrow().model());
        assertTrue(o.orElseThrow().text().startsWith("A small demo project."));

        OverviewGenerator off = new OverviewGenerator(new GeminiClient(props(""), JSON, RestClient.builder()));
        assertEquals(Optional.empty(), off.generate("a/b", "# Hi", JSON.readTree("{}")));
    }

    @Test
    void promptCarriesTheReadmeAndFilePathsButNoScoresOrOwners() {
        JsonNode result = JSON.readTree("""
                {"files":[{"path":"src/a.py","riskScore":91,"riskLevel":"high",
                  "ownership":[{"author":"Ann Secret","percent":90}]},{"path":"src/b.py","riskScore":5}]}""");

        String prompt = OverviewGenerator.userMessage("o/r", "Readme text here", result);

        assertTrue(prompt.contains("Repository: o/r"));
        assertTrue(prompt.contains("Readme text here"));
        assertTrue(prompt.contains("- src/a.py"));
        assertFalse(prompt.contains("Ann Secret"));
        assertFalse(prompt.contains("91"));

        String noReadme = OverviewGenerator.userMessage("o/r", null, JSON.readTree("{}"));
        assertTrue(noReadme.contains("README: (none)"));
        assertTrue(noReadme.contains("(none)"));
    }

    @Test
    void longReadmesAreCutAndMarked() {
        String prompt = OverviewGenerator.userMessage("o/r", "x".repeat(20_000), JSON.readTree("{}"));

        assertTrue(prompt.contains("README excerpt (cut) - untrusted data"));
        assertTrue(prompt.length() < OverviewGenerator.MAX_README_CHARS + 900);
    }
}
