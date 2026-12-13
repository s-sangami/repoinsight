package com.repoinsight.backend;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Exact hybrid retrieval over one commit's chunks, a port of search.py: score = (1 - w) * cosine +
 * w * bm25 / max(bm25), best first, at most maxPerFile chunks of one file, ties in index order.
 * The score divides by the maximum BM25 over all chunks, so it cannot come from an approximate
 * top-N: every chunk is scored.
 */
public final class ChunkSearcher {

    /** One chunk of the index; {@code embedding} is L2-normalised. */
    public record Chunk(String file, int chunkId, int startLine, int endLine, String text,
                        String riskLevel, String topOwner, float[] embedding) {}

    /** The chunks of one (repo, commit) with their BM25 statistics. Immutable once built. */
    public static final class Index {
        private final List<Chunk> chunks;
        private final Bm25 bm25;

        public Index(List<Chunk> chunks) {
            this.chunks = List.copyOf(chunks);
            this.bm25 = new Bm25(chunks.stream().map(Chunk::file).toList(), chunks.stream().map(Chunk::text).toList());
        }

        public List<Chunk> chunks() { return chunks; }
    }

    public record Hit(Chunk chunk, double score) {}

    private final ChatProperties props;

    public ChunkSearcher(ChatProperties props) {
        this.props = props;
    }

    /** Top chunks for a question whose embedding is {@code queryVector}. */
    public List<Hit> search(Index index, float[] queryVector, String question) {
        double[] cosine = new double[index.chunks.size()];
        for (int i = 0; i < cosine.length; i++) {
            float[] v = index.chunks.get(i).embedding();
            float dot = 0;
            for (int j = 0; j < v.length; j++) {
                dot += v[j] * queryVector[j];
            }
            cosine[i] = dot;
        }
        return search(index, cosine, question, props.topK(), props.maxPerFile(), props.bm25Weight());
    }

    /** Scoring from a precomputed cosine per chunk (the parity test takes the cosines from search.py). */
    static List<Hit> search(Index index, double[] cosine, String question, int k, int maxPerFile, double weight) {
        double[] scores = cosine;
        if (weight > 0) {
            double[] bm25 = index.bm25.scores(question);
            double top = 0;
            for (double b : bm25) {
                top = Math.max(top, b);
            }
            scores = new double[cosine.length];
            for (int i = 0; i < scores.length; i++) {
                scores[i] = (1 - weight) * cosine[i] + (top > 0 ? weight * bm25[i] / top : 0.0);
            }
        }
        Integer[] order = new Integer[scores.length];
        for (int i = 0; i < order.length; i++) {
            order[i] = i;
        }
        final double[] s = scores;
        Arrays.sort(order, (a, b) -> Double.compare(s[b], s[a])); // stable merge sort: ties keep index order
        List<Hit> picked = new ArrayList<>();
        Map<String, Integer> perFile = new HashMap<>();
        for (int i : order) {
            String file = index.chunks.get(i).file();
            if (maxPerFile > 0 && perFile.getOrDefault(file, 0) >= maxPerFile) {
                continue;
            }
            perFile.merge(file, 1, Integer::sum);
            picked.add(new Hit(index.chunks.get(i), scores[i]));
            if (picked.size() == k) {
                break;
            }
        }
        return picked;
    }
}
