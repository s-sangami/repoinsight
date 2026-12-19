package com.repoinsight.backend;

import java.time.Duration;
import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** Settings for the RAG index (code chunks + embeddings) that runs after a result is stored. */
@ConfigurationProperties(prefix = "app.index")
public record IndexingProperties(
        @DefaultValue("true") boolean enabled,
        /** Chunk size in regex tokens (docs/chatbot-settings.md section 1). */
        @DefaultValue("200") int maxChunkTokens,
        /** Commits per repo whose chunks are kept; retrieval only reads the newest. */
        @DefaultValue("2") int keepCommits,
        /** A pending row older than this is treated as a crashed run and marked failed at startup. */
        @DefaultValue("30m") Duration stalePendingAfter,
        /** Files bigger than this are skipped (generated or vendored code). */
        @DefaultValue("1048576") long maxFileBytes,
        @DefaultValue("32") int embedBatchSize,
        /** Max word-piece tokens the embedding model sees per chunk (the HuggingFace tokenizer's truncation.max_length). */
        @DefaultValue("256") int embedMaxSeqLength,
        @DefaultValue(".py") List<String> extensions,
        @DefaultValue("node_modules,dist,build,target,vendor,.venv,venv,.next,out,coverage,.gradle,.idea,__pycache__") List<String> excludeDirs,
        @DefaultValue("200000") long maxNonPythonFileBytes,
        @DefaultValue("100") int nonPythonChunkTokens,
        @DefaultValue("5000") int maxChunks,
        @DefaultValue("15m") Duration timeout
) {
}
