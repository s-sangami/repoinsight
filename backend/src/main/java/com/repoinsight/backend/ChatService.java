package com.repoinsight.backend;

import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/**
 * POST /api/repos/{owner}/{repo}/chat (docs/chat-api.md): embeds the question, scores the repo's
 * chunks in memory, builds the same prompt as ask.py and asks the language model once.
 * Only analysed repos are answered: no index rows at all is REPO_NOT_FOUND, rows but none ready is
 * REPO_NOT_INDEXED.
 */
@Service
@ConditionalOnProperty(prefix = "app.chat", name = "enabled", havingValue = "true")
public class ChatService {

    private static final Logger log = LoggerFactory.getLogger(ChatService.class);

    public static final int MAX_QUESTION_CHARS = 2000;

    /** One cited chunk, as returned to the caller. */
    public record Source(int n, String file, int startLine, int endLine, String riskLevel) {}

    /** {@code checks} is reserved for the post-answer checks (chatbot-settings.md section 6); always null for now. */
    public record ChatResponse(String answer, List<Source> sources, String model, Map<String, Object> meta,
                               Map<String, Object> checks) {}

    private final ChatProperties props;
    private final IndexStatusStore status;
    private final CodeChunkStore chunkStore;
    private final ChunkEmbedder embedder;
    private final ChunkSearcher searcher;
    private final LlmClient llm;
    private final ChatIndexCache cache;

    public ChatService(ChatProperties props, IndexStatusStore status, CodeChunkStore chunkStore,
                       ChunkEmbedder embedder, LlmClient llm) {
        this.props = props;
        this.status = status;
        this.chunkStore = chunkStore;
        this.embedder = embedder;
        this.searcher = new ChunkSearcher(props);
        this.llm = llm;
        this.cache = new ChatIndexCache(props.cacheRepos());
    }

    /** The trimmed question, or a BAD_PARAMETER error. */
    static String validateQuestion(Object raw) {
        if (!(raw instanceof String s)) {
            throw new AnalysisException(ErrorCode.BAD_PARAMETER, "question is required and must be a string.");
        }
        String q = s.trim();
        if (q.isEmpty()) {
            throw new AnalysisException(ErrorCode.BAD_PARAMETER, "question must not be empty");
        }
        if (q.codePointCount(0, q.length()) > MAX_QUESTION_CHARS) {
            throw new AnalysisException(ErrorCode.BAD_PARAMETER,
                    "question must be at most " + MAX_QUESTION_CHARS + " characters.");
        }
        return q;
    }

    public ChatResponse answer(String owner, String repo, String question) {
        String key = (owner + "/" + repo).toLowerCase(Locale.ROOT);
        if (!status.hasAny(key)) {
            throw new AnalysisException(ErrorCode.REPO_NOT_FOUND, "Repository has not been analysed: " + key);
        }
        IndexStatusStore.IndexStatus ready = status.latestReady(key).orElseThrow(() -> new AnalysisException(
                ErrorCode.REPO_NOT_INDEXED, "Repository " + key + " has no code index yet. Try again after indexing finishes."));

        ChunkSearcher.Index index = cache.get(key, ready.commitSha(), () -> load(key, ready.commitSha()));
        if (index.chunks().isEmpty()) {
            throw new AnalysisException(ErrorCode.REPO_NOT_INDEXED, "Repository " + key + " has no indexed code.");
        }

        float[] q = embedder.embed(List.of(question)).get(0);
        List<ChunkSearcher.Hit> hits = searcher.search(index, q, question);
        List<ChunkSearcher.Chunk> chunks = hits.stream().map(ChunkSearcher.Hit::chunk).toList();

        LlmClient.Completion done = llm.complete(PromptBuilder.SYSTEM, PromptBuilder.userMessage(question, chunks));

        List<Source> sources = new ArrayList<>();
        for (int i = 0; i < chunks.size(); i++) {
            ChunkSearcher.Chunk c = chunks.get(i);
            sources.add(new Source(i + 1, c.file(), c.startLine(), c.endLine(), emptyToNull(c.riskLevel())));
        }
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("repo", key);
        meta.put("commitSha", ready.commitSha());
        meta.put("indexedAt", ready.updatedAt() == null ? null : ready.updatedAt().truncatedTo(ChronoUnit.SECONDS).toString());
        meta.put("chunksSearched", index.chunks().size());
        return new ChatResponse(PromptBuilder.normalizeCitations(done.text()), sources, done.model(), meta, null);
    }

    private ChunkSearcher.Index load(String key, String sha) {
        int count = chunkStore.count(key, sha);
        if (count > props.maxChunks()) {
            log.warn("Chat refused for {} at {}: {} chunks exceed app.chat.max-chunks={}", key, sha, count, props.maxChunks());
            throw new AnalysisException(ErrorCode.REPO_TOO_LARGE,
                    "Repository " + key + " has too many indexed chunks for chat (" + count + ", limit " + props.maxChunks() + ").");
        }
        log.info("Loading {} chunks of {} at {} into the chat cache", count, key, sha);
        return new ChunkSearcher.Index(chunkStore.load(key, sha));
    }

    private static String emptyToNull(String s) {
        return s == null || s.isEmpty() ? null : s;
    }
}
