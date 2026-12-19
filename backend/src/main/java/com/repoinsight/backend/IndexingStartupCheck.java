package com.repoinsight.backend;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import jakarta.annotation.PostConstruct;

@Component
@ConditionalOnProperty(prefix = "app.index", name = "enabled", havingValue = "true", matchIfMissing = true)
public class IndexingStartupCheck {

    private final IndexingProperties props;

    public IndexingStartupCheck(IndexingProperties props) {
        this.props = props;
    }

    @PostConstruct
    void check() {
        int seq = props.embedMaxSeqLength();
        if (seq < 1 || seq > 510) {
            throw new IllegalStateException(
                    "app.index.embed-max-seq-length must be between 1 and 510 (got " + seq + "). "
                    + "The BERT tokenizer reserves 2 tokens for [CLS] and [SEP], so the ONNX model accepts at most 512.");
        }
    }
}
