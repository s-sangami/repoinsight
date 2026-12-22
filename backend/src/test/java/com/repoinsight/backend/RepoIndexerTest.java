package com.repoinsight.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class RepoIndexerTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final JsonNode RESULT = JSON.readTree("{\"files\":[]}");
    private static final RepoUrl REPO = new RepoUrl("Octo", "Demo");
    private static final String KEY = "octo/demo";
    private static final String SHA = "a".repeat(40);

    private IndexingProperties props;
    private IndexSchemaInitializer schema;
    private IndexStatusStore status;
    private AnalysisRunner runner;
    private RepoChunker chunker;
    private ChunkEmbedder embedder;
    private CodeChunkStore chunks;
    private OverviewGenerator overview;
    private RepoIndexer indexer;

    @BeforeEach
    void setUp() throws Exception {
        props = new IndexingProperties(true, 200, 2, Duration.ofMinutes(30), 1_000_000, 2, 256,
                List.of(".py"), List.of("node_modules"), 200_000, 100, 5000, Duration.ofMinutes(15));
        schema = mock(IndexSchemaInitializer.class);
        when(schema.chunkTableReady()).thenReturn(true);
        status = mock(IndexStatusStore.class);
        runner = mock(AnalysisRunner.class);
        chunker = mock(RepoChunker.class);
        embedder = mock(ChunkEmbedder.class);
        when(embedder.modelName()).thenReturn("all-MiniLM-L6-v2");
        chunks = mock(CodeChunkStore.class);
        overview = mock(OverviewGenerator.class);
        when(overview.generate(anyString(), any(), any())).thenReturn(Optional.empty());
        indexer = new RepoIndexer(props, schema, status, runner, chunker, embedder, chunks, overview);

        // the pinned checkout just runs the action on a dummy directory
        when(runner.withPinnedCheckout(eq(REPO), eq(SHA), any())).thenAnswer(inv -> {
            AnalysisRunner.CheckoutAction<?> action = inv.getArgument(2);
            return action.apply(Path.of("."));
        });
    }

    private static RepoChunker.ChunkRow row(String file, int id) {
        return new RepoChunker.ChunkRow(file, id, 1, 2, "text " + id, null, null, null, List.of());
    }

    private void chunked(int n) throws Exception {
        List<RepoChunker.ChunkRow> rows = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            rows.add(row("a.py", i));
        }
        when(chunker.chunk(any(), any())).thenReturn(new RepoChunker.Chunked(rows, 1, "# readme"));
        when(embedder.embed(anyList())).thenAnswer(inv -> {
            List<?> texts = inv.getArgument(0);
            List<float[]> out = new ArrayList<>();
            texts.forEach(t -> out.add(new float[] {1f}));
            return out;
        });
    }

    @Test
    void indexesEmbedsInBatchesStoresThenMarksReadyTogetherWithTheOverview() throws Exception {
        chunked(5);
        when(overview.generate(eq(KEY), eq("# readme"), any()))
                .thenReturn(Optional.of(new OverviewGenerator.Overview("An overview.", "gemini-2.0-flash")));
        when(status.dropOlder(KEY, 2)).thenReturn(List.of("old"));

        indexer.index(REPO, KEY, SHA, RESULT);

        verify(embedder, org.mockito.Mockito.times(3)).embed(anyList()); // 5 chunks in batches of 2
        verify(chunks).replaceForCommit(eq(KEY), eq(SHA), anyList(), anyList());
        InOrder order = org.mockito.Mockito.inOrder(overview, status);
        order.verify(overview).generate(eq(KEY), eq("# readme"), any()); // attempted before ready ...
        order.verify(status).markReady(KEY, SHA, 1, 5, "An overview.", "gemini-2.0-flash"); // ... stored with it
        verify(chunks).deleteCommits(KEY, List.of("old"));
        verify(status, never()).setOverview(anyString(), anyString(), anyString(), anyString());
        verify(status, never()).markFailed(anyString(), anyString(), anyString());
    }

    @Test
    void anOverviewFailureNeverChangesTheStatus() throws Exception {
        chunked(1);
        when(overview.generate(anyString(), any(), any())).thenThrow(new IllegalStateException("boom"));

        indexer.index(REPO, KEY, SHA, RESULT);

        verify(status).markReady(KEY, SHA, 1, 1, null, null); // still ready, overview null
        verify(status, never()).markFailed(anyString(), anyString(), anyString());
    }

    @Test
    void aRepoWithNothingToIndexIsMarkedFailedWithAClearMessage() throws Exception {
        when(chunker.chunk(any(), any())).thenReturn(new RepoChunker.Chunked(List.of(), 0, null));

        indexer.index(REPO, KEY, SHA, RESULT);

        verify(status).markFailed(KEY, SHA, "No .py files or README were found to index.");
        verify(chunks, never()).replaceForCommit(anyString(), anyString(), anyList(), anyList());
    }

    @Test
    void noFilesMessageIncludesConfiguredExtensions() {
        IndexingProperties multi = new IndexingProperties(true, 200, 2, Duration.ofMinutes(30), 1_000_000, 2, 256,
                List.of(".py", ".java"), List.of("node_modules"), 200_000, 100, 5000, Duration.ofMinutes(15));
        RepoIndexer idx = new RepoIndexer(multi, schema, status, runner, chunker, embedder, chunks, overview);
        assertEquals("No .py, .java files or README were found to index.", idx.noFilesMessage());
    }

    @Test
    void checkoutAndEmbeddingFailuresMarkFailedWithoutProviderDetail() throws Exception {
        when(runner.withPinnedCheckout(eq(REPO), eq(SHA), any()))
                .thenThrow(new AnalysisException(ErrorCode.INTERNAL_ERROR, "Could not check out the repository."));
        indexer.index(REPO, KEY, SHA, RESULT);
        verify(status).markFailed(KEY, SHA, "Could not check out the repository.");

        chunked(1);
        when(runner.withPinnedCheckout(eq(REPO), eq(SHA), any())).thenAnswer(inv -> {
            AnalysisRunner.CheckoutAction<?> action = inv.getArgument(2);
            return action.apply(Path.of("."));
        });
        when(embedder.embed(anyList())).thenThrow(new UnsatisfiedLinkError("no onnxruntime in /secret/path"));
        indexer.index(REPO, KEY, SHA, RESULT);
        verify(status).markFailed(KEY, SHA, "Indexing failed unexpectedly."); // a native-library error is caught too
    }

    @Test
    void retentionFailureDoesNotUndoReady() throws Exception {
        chunked(1);
        when(status.dropOlder(anyString(), anyInt())).thenThrow(new IllegalStateException("db"));

        indexer.index(REPO, KEY, SHA, RESULT);

        verify(status).markReady(KEY, SHA, 1, 1, null, null);
        verify(status, never()).markFailed(anyString(), anyString(), anyString());
    }

    @Test
    void requestIndexStartsOneRunInTheBackgroundAndIgnoresDuplicates() throws Exception {
        chunked(1);
        when(status.begin(KEY, SHA, "all-MiniLM-L6-v2")).thenReturn(true, false);

        assertTrue(indexer.requestIndex(REPO, SHA, RESULT));
        assertFalse(indexer.requestIndex(REPO, SHA, RESULT)); // already pending or ready

        verify(status, timeout(5000)).markReady(KEY, SHA, 1, 1, null, null);
        verify(status, org.mockito.Mockito.times(1)).markReady(anyString(), anyString(), anyInt(), anyInt(), any(), any());
    }

    @Test
    void requestIndexDoesNothingWhenDisabledOrWhenPgvectorIsMissing() {
        when(schema.chunkTableReady()).thenReturn(false);
        assertFalse(indexer.requestIndex(REPO, SHA, RESULT));

        when(schema.chunkTableReady()).thenReturn(true);
        RepoIndexer off = new RepoIndexer(new IndexingProperties(false, 200, 2, Duration.ofMinutes(30), 1, 32, 256,
                List.of(".py"), List.of("node_modules"), 200_000, 100, 5000, Duration.ofMinutes(15)),
                schema, status, runner, chunker, embedder, chunks, overview);
        assertFalse(off.requestIndex(REPO, SHA, RESULT));

        verify(status, never()).begin(anyString(), anyString(), anyString());
    }

    @Test
    void requestIndexNeverThrowsIntoTheAnalysis() {
        doThrow(new IllegalStateException("db down")).when(status).begin(anyString(), anyString(), anyString());

        assertFalse(indexer.requestIndex(REPO, SHA, RESULT));
    }

    @Test
    void aGeminiTimeoutOrFailureStillMarksReadyWithANullOverview() throws Exception {
        chunked(2);
        GeminiClient gemini = mock(GeminiClient.class);
        when(gemini.configured()).thenReturn(true);
        when(gemini.generate(anyString(), anyString())).thenReturn(Optional.empty()); // what the client returns on timeout / HTTP error
        RepoIndexer real = new RepoIndexer(props, schema, status, runner, chunker, embedder, chunks,
                new OverviewGenerator(gemini));

        real.index(REPO, KEY, SHA, RESULT);

        verify(status).markReady(KEY, SHA, 1, 2, null, null);
        verify(status, never()).markFailed(anyString(), anyString(), anyString());
    }

    @Test
    void withoutAGeminiKeyTheIndexIsReadyWithNullOverviewAnInfoLineAndNoGeminiCall() throws Exception {
        chunked(2);
        GeminiClient gemini = mock(GeminiClient.class);
        when(gemini.configured()).thenReturn(false);
        RepoIndexer real = new RepoIndexer(props, schema, status, runner, chunker, embedder, chunks,
                new OverviewGenerator(gemini));
        ch.qos.logback.classic.Logger logger =
                (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(OverviewGenerator.class);
        ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent> logs =
                new ch.qos.logback.core.read.ListAppender<>();
        logs.start();
        logger.addAppender(logs);
        try {
            real.index(REPO, KEY, SHA, RESULT);
        } finally {
            logger.detachAppender(logs);
        }

        verify(status).markReady(KEY, SHA, 1, 2, null, null);
        verify(gemini, never()).generate(anyString(), anyString());
        assertTrue(logs.list.stream().anyMatch(e -> e.getLevel() == ch.qos.logback.classic.Level.INFO
                && e.getFormattedMessage().contains("GEMINI_API_KEY is not set")));
        assertFalse(logs.list.stream().anyMatch(e -> e.getFormattedMessage().contains("sk-")));
    }

    @Test
    void aTruncatedModelAnswerIsStoredEndingAtAFullSentence() throws Exception {
        chunked(1);
        GeminiClient gemini = mock(GeminiClient.class);
        when(gemini.configured()).thenReturn(true);
        when(gemini.model()).thenReturn("gemini-test");
        when(gemini.generate(anyString(), anyString())).thenReturn(Optional.of(
                "Pytest is a testing framework. It supports auto-discovery of test modules and functions"));
        RepoIndexer real = new RepoIndexer(props, schema, status, runner, chunker, embedder, chunks,
                new OverviewGenerator(gemini));

        real.index(REPO, KEY, SHA, RESULT);

        verify(status).markReady(KEY, SHA, 1, 1, "Pytest is a testing framework.", "gemini-test");
    }

    @Test
    void timeoutBeforeDbWriteWritesNothingPartial() throws Exception {
        IndexingProperties tinyTimeout = new IndexingProperties(true, 200, 2, Duration.ofMinutes(30), 1_000_000, 2, 256,
                List.of(".py"), List.of("node_modules"), 200_000, 100, 5000, Duration.ofNanos(1));
        RepoIndexer timed = new RepoIndexer(tinyTimeout, schema, status, runner, chunker, embedder, chunks, overview);
        chunked(1);
        // embedder is fast, but the 1ns deadline will have passed by the time we reach the DB-write check
        timed.index(REPO, KEY, SHA, RESULT);
        verify(chunks, never()).replaceForCommit(anyString(), anyString(), anyList(), anyList());
        verify(status).markFailed(eq(KEY), eq(SHA), org.mockito.ArgumentMatchers.contains("timed out"));
    }

    @Test
    void timeoutBeforeOverviewWritesNothingPartial() throws Exception {
        IndexingProperties tinyTimeout = new IndexingProperties(true, 200, 2, Duration.ofMinutes(30), 1_000_000, 2, 256,
                List.of(".py"), List.of("node_modules"), 200_000, 100, 5000, Duration.ofNanos(1));
        RepoIndexer timed = new RepoIndexer(tinyTimeout, schema, status, runner, chunker, embedder, chunks, overview);
        chunked(1);
        timed.index(REPO, KEY, SHA, RESULT);
        verify(overview, never()).generate(anyString(), any(), any());
        verify(status, never()).markReady(anyString(), anyString(), anyInt(), anyInt(), any(), any());
    }
}
