package com.repoinsight.backend;

import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import com.pgvector.PGvector;

@Service
public class ChatService {

    private static final Logger log = LoggerFactory.getLogger(ChatService.class);
    private static final int TOP_K = 5;

    private static final String SYSTEM_PROMPT = """
            You are a code assistant for a software repository. Answer the user's question
            using only the code snippets provided. Be concise and specific. If the snippets
            do not contain enough information, say so rather than guessing.
            """;

    private final IndexStatusStore indexStatusStore;
    private final MiniLmEmbedder embedder;
    private final GeminiClient gemini;
    private final JdbcTemplate jdbc;

    public ChatService(IndexStatusStore indexStatusStore,
                       MiniLmEmbedder embedder,
                       GeminiClient gemini,
                       JdbcTemplate jdbc) {
        this.indexStatusStore = indexStatusStore;
        this.embedder = embedder;
        this.gemini = gemini;
        this.jdbc = jdbc;
    }

    public ChatResponse chat(String owner, String repo, String question) {
        String repoKey = owner + "/" + repo;

        Optional<IndexStatusStore.IndexStatus> status = indexStatusStore.latestReady(repoKey);
        if (status.isEmpty()) {
            throw new ChatException(ErrorCode.REPO_NOT_INDEXED,
                    "This repository has not been indexed yet. Trigger indexing first.");
        }
        String sha = status.get().commitSha();

        float[] queryVec = embedder.embed(List.of(question)).get(0);

        List<ChunkResult> chunks = jdbc.query(
                """
                SELECT file, start_line, end_line, text
                  FROM code_chunks
                 WHERE repo = ? AND commit_sha = ?
                 ORDER BY embedding <=> ?::vector
                 LIMIT ?
                """,
                (rs, rowNum) -> new ChunkResult(
                        rs.getString("file"),
                        rs.getInt("start_line"),
                        rs.getInt("end_line"),
                        rs.getString("text")),
                repoKey, sha, new PGvector(queryVec), TOP_K);

        if (chunks.isEmpty()) {
            return new ChatResponse("No indexed code was found for this repository.", List.of());
        }

        String context = chunks.stream()
                .map(c -> "// " + c.file() + " (lines " + c.startLine() + "–" + c.endLine() + ")\n" + c.text())
                .collect(Collectors.joining("\n\n---\n\n"));

        String userPrompt = "Code snippets:\n\n" + context + "\n\nQuestion: " + question;

        if (!gemini.configured()) {
            throw new ChatException(ErrorCode.LLM_UNAVAILABLE,
                    "The language model is not configured on this server.");
        }

        Optional<String> answer = gemini.generate(SYSTEM_PROMPT, userPrompt);
        if (answer.isEmpty()) {
            throw new ChatException(ErrorCode.LLM_UNAVAILABLE,
                    "The language model did not return an answer. Try again.");
        }

        List<String> sources = chunks.stream()
                .map(ChunkResult::file)
                .distinct()
                .collect(Collectors.toList());

        return new ChatResponse(answer.get(), sources);
    }

    private record ChunkResult(String file, int startLine, int endLine, String text) {}
}
