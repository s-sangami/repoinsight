package com.repoinsight.backend;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;

import org.hamcrest.Matchers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class ChatControllerTest {

    private static final String URL = "/api/repos/pytest-dev/pytest/chat";

    private ChatService service;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        service = mock(ChatService.class);
        mvc = MockMvcBuilders
                .standaloneSetup(new ChatController(service, new FixedWindowLimiter(3)))
                .setControllerAdvice(new ApiExceptionHandler(), new AnalyzeApiExceptionHandler())
                .build();
    }

    private static RequestPostProcessor ip(String addr) {
        return request -> {
            request.setRemoteAddr(addr);
            return request;
        };
    }

    private org.springframework.test.web.servlet.ResultActions ask(String body, String addr) throws Exception {
        return mvc.perform(post(URL).contentType(MediaType.APPLICATION_JSON).content(body).with(ip(addr)));
    }

    @Test
    void answersWithTheDocumentedShapeAndNoStore() throws Exception {
        when(service.answer(eq("pytest-dev"), eq("pytest"), eq("how are fixtures resolved"))).thenReturn(
                new ChatService.ChatResponse("Answer [1]", List.of(new ChatService.Source(1, "a.py", 1, 3, "HIGH")),
                        "gemini-3.8-flash", Map.of("repo", "pytest-dev/pytest"), null));

        ask("{\"question\":\"  how are fixtures resolved \"}", "10.0.0.1")
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")))
                .andExpect(jsonPath("$.answer").value("Answer [1]"))
                .andExpect(jsonPath("$.sources[0].n").value(1))
                .andExpect(jsonPath("$.sources[0].riskLevel").value("HIGH"))
                .andExpect(jsonPath("$.model").value("gemini-3.8-flash"))
                .andExpect(jsonPath("$.meta.repo").value("pytest-dev/pytest"))
                .andExpect(jsonPath("$.checks").value(Matchers.nullValue()))
                .andExpect(jsonPath("$.checks").hasJsonPath());
    }

    @Test
    void badQuestionsAreBadParameter() throws Exception {
        for (String body : new String[] {"{}", "{\"question\":\"\"}", "{\"question\":\"   \"}", "{\"question\":42}",
                "{\"question\":\"" + "x".repeat(2001) + "\"}"}) {
            ask(body, "10.0.0." + Math.abs(body.hashCode() % 200)).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("BAD_PARAMETER"))
                    .andExpect(jsonPath("$.message").exists());
        }
    }

    @Test
    void emptyQuestionMessage() throws Exception {
        ask("{\"question\":\"   \"}", "10.0.1.1").andExpect(jsonPath("$.message").value("question must not be empty"));
    }

    @Test
    void notFoundAndNotIndexedAreFlat404s() throws Exception {
        when(service.answer(anyString(), anyString(), eq("a"))).thenThrow(new AnalysisException(ErrorCode.REPO_NOT_FOUND, "nope"));
        when(service.answer(anyString(), anyString(), eq("b"))).thenThrow(new AnalysisException(ErrorCode.REPO_NOT_INDEXED, "not yet"));
        when(service.answer(anyString(), anyString(), eq("c"))).thenThrow(new AnalysisException(ErrorCode.REPO_TOO_LARGE, "big"));
        ask("{\"question\":\"a\"}", "10.0.2.1").andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("REPO_NOT_FOUND"));
        ask("{\"question\":\"b\"}", "10.0.2.1").andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("REPO_NOT_INDEXED"));
        ask("{\"question\":\"c\"}", "10.0.2.1").andExpect(status().isPayloadTooLarge()).andExpect(jsonPath("$.code").value("REPO_TOO_LARGE"));
    }

    @Test
    void llmUnavailableIs503WithRetryAfter() throws Exception {
        when(service.answer(anyString(), anyString(), eq("q"))).thenThrow(new LlmUnavailableException("busy, try in 24 seconds", 24L));
        ask("{\"question\":\"q\"}", "10.0.3.1").andExpect(status().isServiceUnavailable())
                .andExpect(header().string("Retry-After", "24"))
                .andExpect(jsonPath("$.code").value("LLM_UNAVAILABLE"))
                .andExpect(jsonPath("$.retryAfterSeconds").value(24));
    }

    @Test
    void llmUnavailableWithoutRetryAfterOmitsIt() throws Exception {
        when(service.answer(anyString(), anyString(), eq("q"))).thenThrow(new LlmUnavailableException("down", null));
        ask("{\"question\":\"q\"}", "10.0.3.2").andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.retryAfterSeconds").doesNotExist());
    }

    @Test
    void theFourthRequestFromOneIpInAMinuteIs429WithRetryAfter() throws Exception {
        when(service.answer(anyString(), anyString(), anyString())).thenReturn(
                new ChatService.ChatResponse("ok", List.of(), "m", Map.of(), null));
        for (int i = 0; i < 3; i++) {
            ask("{\"question\":\"q\"}", "10.0.4.1").andExpect(status().isOk());
        }
        ask("{\"question\":\"q\"}", "10.0.4.1").andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"))
                .andExpect(jsonPath("$.code").value("RATE_LIMITED"))
                .andExpect(jsonPath("$.retryAfterSeconds").isNumber());
        ask("{\"question\":\"q\"}", "10.0.4.2").andExpect(status().isOk()); // another client is unaffected
    }
}
