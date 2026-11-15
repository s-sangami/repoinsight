package com.repoinsight.backend;

import java.util.List;

/** Turns text into the vectors stored in code_chunks.embedding. */
public interface ChunkEmbedder {

    /** The model name recorded with the index, e.g. all-MiniLM-L6-v2. */
    String modelName();

    /** The vector length; must equal the vector(N) column. */
    int dimension();

    /** One L2-normalised vector per text, in order. Blank texts are not allowed. */
    List<float[]> embed(List<String> texts);
}
