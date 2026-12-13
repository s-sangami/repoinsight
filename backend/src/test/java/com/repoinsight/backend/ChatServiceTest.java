package com.repoinsight.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class ChatServiceTest {

    private static final String SHA = "a".repeat(40);

    private IndexStatusStore status;
    private CodeChunkStore chunkStore;
    private ChunkEmbedder embedder;
    private LlmClient llm;
    private ChatService service;

    private static ChatProperties props(int maxChunks) {
        return new ChatProperties(true, "placeholder", "http://localhost/", List.of("m"), Duration.ofSeconds(5),
                4096, 2, 1, 0.5, maxChunks, 3, 10);
    }

    private static ChunkSearcher.Chunk chunk(String file, int start, String text, String level, float x, float y) {
        return new ChunkSearcher.Chunk(file, 0, start, start + 2, text, level, "Ann", new float[] {x, y});
    }

    @BeforeEach
    void setUp() {
        status = mock(IndexStatusStore.class);
        chunkStore = mock(CodeChunkStore.class);
        embedder = mock(ChunkEmbedder.class);
        llm = mock(LlmClient.class);
        service = new ChatService(props(100), status, chunkStore, embedder, llm);
        when(embedder.embed(any())).thenReturn(List.of(new float[] {1f, 0f}));
    }

    private void ready() {
        when(status.hasAny("pytest-dev/pytest")).thenReturn(true);
        when(status.latestReady("pytest-dev/pytest")).thenReturn(Optional.of(new IndexStatusStore.IndexStatus(
                "pytest-dev/pytest", SHA, IndexStatusStore.State.READY, 2, 3, "all-MiniLM-L6-v2", null, null, null,
                Instant.parse("2026-11-01T10:00:00Z"), Instant.parse("2026-11-01T10:05:00.789Z"))));
        when(chunkStore.count("pytest-dev/pytest", SHA)).thenReturn(3);
        when(chunkStore.load("pytest-dev/pytest", SHA)).thenReturn(List.of(
                chunk("a.py", 1, "def fixture_a(): ...", "HIGH", 1f, 0f),
                chunk("b.py", 10, "def other(): ...", null, 0f, 1f),
                chunk("c.py", 20, "def fixture_c(): ...", "LOW", 0.9f, 0.1f)));
    }

    @Test
    void unknownRepoIsRepoNotFound() {
        AnalysisException e = assertThrows(AnalysisException.class, () -> service.answer("pytest-dev", "pytest", "q"));
        assertEquals(ErrorCode.REPO_NOT_FOUND, e.code());
        verify(llm, never()).complete(anyString(), anyString());
    }

    @Test
    void analysedButNotIndexedIsRepoNotIndexed() {
        when(status.hasAny("pytest-dev/pytest")).thenReturn(true);
        when(status.latestReady("pytest-dev/pytest")).thenReturn(Optional.empty());
        AnalysisException e = assertThrows(AnalysisException.class, () -> service.answer("pytest-dev", "pytest", "q"));
        assertEquals(ErrorCode.REPO_NOT_INDEXED, e.code());
    }

    @Test
    void aRepoOverTheChunkLimitIsRefusedWithoutLoadingIt() {
        ready();
        ChatService small = new ChatService(props(2), status, chunkStore, embedder, llm);
        AnalysisException e = assertThrows(AnalysisException.class, () -> small.answer("pytest-dev", "pytest", "q"));
        assertEquals(ErrorCode.REPO_TOO_LARGE, e.code());
        assertTrue(e.getMessage().contains("too many"));
        verify(chunkStore, never()).load(anyString(), anyString());
        verify(llm, never()).complete(anyString(), anyString());
    }

    @Test
    void answersWithNumberedSourcesTheCapAppliedAndNoChecks() {
        ready();
        when(llm.complete(anyString(), anyString())).thenReturn(new LlmClient.Completion("See 【1†L5-L9】 and [2].", "served-model"));

        ChatService.ChatResponse r = service.answer("Pytest-Dev", "PyTest", "how are fixtures resolved");

        assertEquals("See [1] and [2].", r.answer());
        assertEquals("served-model", r.model());
        assertNull(r.checks());
        assertEquals(2, r.sources().size()); // topK 2
        assertEquals(new ChatService.Source(1, "a.py", 1, 3, "HIGH"), r.sources().get(0));
        assertEquals(1, r.sources().get(0).n());
        assertEquals(2, r.sources().get(1).n());
        assertEquals("pytest-dev/pytest", r.meta().get("repo"));
        assertEquals(SHA, r.meta().get("commitSha"));
        assertEquals("2026-11-01T10:05:00Z", r.meta().get("indexedAt"));
        assertEquals(3, r.meta().get("chunksSearched"));

        ArgumentCaptor<String> user = ArgumentCaptor.forClass(String.class);
        verify(llm).complete(org.mockito.ArgumentMatchers.eq(PromptBuilder.SYSTEM), user.capture());
        assertTrue(user.getValue().contains("[1] a.py:1-3 (risk: HIGH, owner: Ann)"));
        assertTrue(user.getValue().contains("Question: how are fixtures resolved"));
    }

    @Test
    void aChunkWithNoRiskLevelHasNullInSourcesAndNaInThePrompt() {
        ready();
        when(embedder.embed(any())).thenReturn(List.of(new float[] {0f, 1f})); // closest to b.py
        when(llm.complete(anyString(), anyString())).thenReturn(new LlmClient.Completion("ok", "m"));

        ChatService.ChatResponse r = service.answer("pytest-dev", "pytest", "other");

        assertEquals("b.py", r.sources().get(0).file());
        assertNull(r.sources().get(0).riskLevel());
        ArgumentCaptor<String> user = ArgumentCaptor.forClass(String.class);
        verify(llm).complete(anyString(), user.capture());
        assertTrue(user.getValue().contains("(risk: n/a, owner: Ann)"));
    }

    @Test
    void theChunkIndexIsLoadedOncePerCommit() {
        ready();
        when(llm.complete(anyString(), anyString())).thenReturn(new LlmClient.Completion("ok", "m"));
        service.answer("pytest-dev", "pytest", "one");
        service.answer("pytest-dev", "pytest", "two");
        verify(chunkStore, times(1)).load("pytest-dev/pytest", SHA);
    }

    @Test
    void anLlmFailureIsPassedOn() {
        ready();
        when(llm.complete(anyString(), anyString())).thenThrow(new LlmUnavailableException("busy", 5L));
        LlmUnavailableException e = assertThrows(LlmUnavailableException.class, () -> service.answer("pytest-dev", "pytest", "q"));
        assertEquals(5L, e.retryAfterSeconds());
    }

    @Test
    void questionValidation() {
        assertEquals("hello", ChatService.validateQuestion("  hello \n"));
        assertEquals(ErrorCode.BAD_PARAMETER, assertThrows(AnalysisException.class, () -> ChatService.validateQuestion(null)).code());
        assertEquals(ErrorCode.BAD_PARAMETER, assertThrows(AnalysisException.class, () -> ChatService.validateQuestion(42)).code());
        AnalysisException blank = assertThrows(AnalysisException.class, () -> ChatService.validateQuestion("   "));
        assertEquals("question must not be empty", blank.getMessage());
        assertEquals("x".repeat(2000), ChatService.validateQuestion("x".repeat(2000)));
        assertThrows(AnalysisException.class, () -> ChatService.validateQuestion("x".repeat(2001)));
    }
}
