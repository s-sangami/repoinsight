package com.repoinsight.backend;

import java.util.ArrayList;
import java.util.List;

import org.springframework.stereotype.Component;

import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.onnx.allminilml6v2.AllMiniLmL6V2EmbeddingModel;
import dev.langchain4j.model.output.Response;

/**
 * all-MiniLM-L6-v2 run in-process (ONNX), the same model docs/chatbot-settings.md section 2 names.
 * The model is loaded on first use, not at startup, so an app that never indexes pays nothing.
 */
@Component
public class MiniLmEmbedder implements ChunkEmbedder {

    static final String MODEL = "all-MiniLM-L6-v2";

    private volatile AllMiniLmL6V2EmbeddingModel model;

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
        List<TextSegment> segments = new ArrayList<>(texts.size());
        for (String text : texts) {
            segments.add(TextSegment.from(text));
        }
        Response<List<Embedding>> response = model().embedAll(segments);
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

    private AllMiniLmL6V2EmbeddingModel model() {
        AllMiniLmL6V2EmbeddingModel m = model;
        if (m == null) {
            synchronized (this) {
                if (model == null) {
                    model = new AllMiniLmL6V2EmbeddingModel();
                }
                m = model;
            }
        }
        return m;
    }
}
