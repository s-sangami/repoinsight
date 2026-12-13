package com.repoinsight.backend;

import java.util.List;
import java.util.regex.Pattern;

/**
 * The chat prompt, word for word the one in ask.py (docs/chat-api.md section 4), so answers can be
 * compared with the Python reference. Change ask.py and this class together.
 */
public final class PromptBuilder {

    public static final String NOT_FOUND = "not in the retrieved context";

    public static final String SYSTEM = """
            You are RepoInsight's codebase assistant. You answer questions about a software repository using only the code excerpts provided in the user's message.

            Each excerpt is numbered [n] and labelled with its file, line range, risk level and top owner. Risk levels come from RepoInsight's history analysis (HIGH means the file changes often, has concentrated ownership or is tightly coupled to other files); mention them only when they matter to the answer.

            Rules:
            - Base every claim on the excerpts. Cite the excerpt that supports it as [n], e.g. [2] or [1][3].
            - Cite sources only as [n], and never add line numbers or ranges, because the line numbers come from the source list.
            - Do not use outside knowledge of the project to fill gaps.
            - If the excerpts do not contain the answer, or only part of it, say "not in the retrieved context" for the missing part instead of guessing.
            - Be concise; refer to code by file name rather than repeating large blocks.""";

    /** 【n】 or 【n†...】 (or [n†...]): the model's own citation style, with an invented line range after the dagger. */
    private static final Pattern CITATION_BRACKETS =
            Pattern.compile("【\\s*(\\d+)\\s*(?:†[^】]*)?】|\\[(\\d+)†[^\\]]*\\]");

    private PromptBuilder() {}

    static String formatChunk(int n, ChunkSearcher.Chunk c) {
        String head = "[" + n + "] " + c.file() + ":" + c.startLine() + "-" + c.endLine()
                + " (risk: " + (c.riskLevel() == null || c.riskLevel().isEmpty() ? "n/a" : c.riskLevel())
                + ", owner: " + (c.topOwner() == null || c.topOwner().isEmpty() ? "unknown" : c.topOwner()) + ")";
        return head + "\n```python\n" + stripTrailing(c.text()) + "\n```";
    }

    public static String userMessage(String question, List<ChunkSearcher.Chunk> chunks) {
        StringBuilder sb = new StringBuilder("Code excerpts:\n\n");
        int n = 1;
        for (ChunkSearcher.Chunk c : chunks) {
            sb.append(formatChunk(n++, c)).append("\n\n");
        }
        sb.append("Question: ").append(question).append("\n\n")
          .append("Answer using only the excerpts above and cite them as [n]. If they do not contain the answer, say \"")
          .append(NOT_FOUND).append("\".");
        return sb.toString();
    }

    /** Turns 【n】 and 【n†...】 citations into the [n] the prompt asks for, dropping the line range after the dagger. */
    public static String normalizeCitations(String text) {
        return CITATION_BRACKETS.matcher(text).replaceAll(m -> "[" + (m.group(1) != null ? m.group(1) : m.group(2)) + "]");
    }

    private static String stripTrailing(String s) {
        int end = s.length();
        while (end > 0 && Character.isWhitespace(s.charAt(end - 1))) {
            end--;
        }
        return s.substring(0, end);
    }
}
