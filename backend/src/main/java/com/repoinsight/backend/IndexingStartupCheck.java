package com.repoinsight.backend;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import jakarta.annotation.PostConstruct;

@Component
@ConditionalOnProperty(prefix = "app.index", name = "enabled", havingValue = "true", matchIfMissing = true)
public class IndexingStartupCheck {

    private final IndexingProperties indexProps;
    private final ChatProperties chatProps;

    public IndexingStartupCheck(IndexingProperties indexProps, ChatProperties chatProps) {
        this.indexProps = indexProps;
        this.chatProps = chatProps;
    }

    @PostConstruct
    void check() {
        int seq = indexProps.embedMaxSeqLength();
        if (seq < 1 || seq > 510) {
            throw new IllegalStateException(
                    "app.index.embed-max-seq-length must be between 1 and 510 (got " + seq + "). "
                    + "The BERT tokenizer reserves 2 tokens for [CLS] and [SEP], so the ONNX model accepts at most 512.");
        }
        if (indexProps.timeout().toMillis() <= 0) {
            throw new IllegalStateException(
                    "app.index.timeout must be positive (got " + indexProps.timeout() + ").");
        }
        if (indexProps.maxChunks() <= 0) {
            throw new IllegalStateException(
                    "app.index.max-chunks must be positive (got " + indexProps.maxChunks() + ").");
        }
        if (indexProps.maxChunks() > chatProps.maxChunks()) {
            throw new IllegalStateException(
                    "app.index.max-chunks (" + indexProps.maxChunks()
                            + ") must not exceed app.chat.max-chunks (" + chatProps.maxChunks()
                            + "); the chat endpoint cannot serve more chunks than the indexer produces.");
        }
        if (indexProps.timeout().compareTo(indexProps.stalePendingAfter()) >= 0) {
            throw new IllegalStateException(
                    "app.index.timeout (" + indexProps.timeout().toSeconds() + "s) must be less than "
                            + "app.index.stale-pending-after (" + indexProps.stalePendingAfter().toSeconds()
                            + "s); otherwise a timed-out run would be reaped as stale before it can mark itself failed.");
        }
    }
}
