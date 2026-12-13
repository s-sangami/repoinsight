package com.repoinsight.backend;

/** Asks a language model one question: one system message, one user message, no history. */
public interface LlmClient {

    /** The answer text and the model that actually served it (a router may differ from the one requested). */
    record Completion(String text, String model) {}

    /**
     * @throws LlmUnavailableException when no model could answer
     */
    Completion complete(String system, String user);
}
