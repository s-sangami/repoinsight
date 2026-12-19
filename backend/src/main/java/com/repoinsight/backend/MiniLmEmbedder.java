package com.repoinsight.backend;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import org.springframework.stereotype.Component;

import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.onnx.AbstractInProcessEmbeddingModel;
import dev.langchain4j.model.embedding.onnx.OnnxBertBiEncoder;
import dev.langchain4j.model.embedding.onnx.PoolingMode;
import dev.langchain4j.model.output.Response;

/**
 * all-MiniLM-L6-v2 run in-process (ONNX), the same model docs/chatbot-settings.md section 2 names.
 * The model is loaded on first use, not at startup, so an app that never indexes pays nothing.
 * The tokenizer's truncation.max_length is patched in memory from {@code app.index.embed-max-seq-length}.
 */
@Component
public class MiniLmEmbedder implements ChunkEmbedder {

    static final String MODEL = "all-MiniLM-L6-v2";
    private static final String ONNX_RESOURCE = "all-minilm-l6-v2.onnx";
    private static final String TOKENIZER_RESOURCE = "all-minilm-l6-v2-tokenizer.json";

    private final int maxSeqLength;
    private volatile OnnxBertBiEncoder encoder;

    @org.springframework.beans.factory.annotation.Autowired
    public MiniLmEmbedder(IndexingProperties props) {
        this.maxSeqLength = props.embedMaxSeqLength();
    }

    MiniLmEmbedder() {
        this.maxSeqLength = 256;
    }

    MiniLmEmbedder(int maxSeqLength) {
        this.maxSeqLength = maxSeqLength;
    }

    @Override
    public String modelName() {
        return MODEL;
    }

    @Override
    public int dimension() {
        return 384;
    }

    @Override
    public List<float[]> embed(List<String> texts) {
        if (texts.isEmpty()) {
            return List.of();
        }
        OnnxBertBiEncoder enc = encoder();
        List<TextSegment> segments = new ArrayList<>(texts.size());
        for (String text : texts) {
            segments.add(TextSegment.from(text));
        }
        Response<List<Embedding>> response = new InProcessWrapper(enc).embedAll(segments);
        List<float[]> out = new ArrayList<>(texts.size());
        for (Embedding e : response.content()) {
            out.add(normalize(e.vector()));
        }
        return out;
    }

    /** The spec stores L2-normalised vectors; the model already returns them to within float error. */
    static float[] normalize(float[] v) {
        double sum = 0;
        for (float x : v) {
            sum += (double) x * x;
        }
        double norm = Math.sqrt(sum);
        if (norm == 0) {
            return v;
        }
        float[] out = new float[v.length];
        for (int i = 0; i < v.length; i++) {
            out[i] = (float) (v[i] / norm);
        }
        return out;
    }

    private OnnxBertBiEncoder encoder() {
        OnnxBertBiEncoder e = encoder;
        if (e == null) {
            synchronized (this) {
                if (encoder == null) {
                    encoder = buildEncoder(maxSeqLength);
                }
                e = encoder;
            }
        }
        return e;
    }

    static OnnxBertBiEncoder buildEncoder(int maxSeqLength) {
        ClassLoader cl = Thread.currentThread().getContextClassLoader();
        try (InputStream onnx = cl.getResourceAsStream(ONNX_RESOURCE);
             InputStream tokJson = cl.getResourceAsStream(TOKENIZER_RESOURCE)) {
            if (onnx == null) throw new IllegalStateException(ONNX_RESOURCE + " not found on classpath");
            if (tokJson == null) throw new IllegalStateException(TOKENIZER_RESOURCE + " not found on classpath");
            String json = new String(tokJson.readAllBytes(), StandardCharsets.UTF_8);
            String patched = patchMaxLength(json, maxSeqLength);
            return new OnnxBertBiEncoder(onnx, new ByteArrayInputStream(patched.getBytes(StandardCharsets.UTF_8)),
                    PoolingMode.MEAN);
        } catch (IOException e) {
            throw new IllegalStateException("Could not load " + MODEL + " from classpath", e);
        }
    }

    static String patchMaxLength(String tokenizerJson, int maxLength) {
        return tokenizerJson.replaceFirst(
                "\"max_length\"\\s*:\\s*\\d+",
                "\"max_length\": " + maxLength);
    }

    private static final class InProcessWrapper extends AbstractInProcessEmbeddingModel {
        private final OnnxBertBiEncoder enc;

        InProcessWrapper(OnnxBertBiEncoder enc) {
            super(null);
            this.enc = enc;
        }

        @Override
        protected OnnxBertBiEncoder model() {
            return enc;
        }
    }
}
