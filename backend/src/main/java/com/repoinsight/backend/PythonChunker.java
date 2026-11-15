package com.repoinsight.backend;

import java.util.ArrayList;
import java.util.List;

/**
 * Java port of chunk.py's splitting (docs/chatbot-settings.md section 1): about {@code budget}-token
 * chunks that are exact slices of the source, so a file's chunks joined in order give the file back.
 *
 * <ol>
 *   <li>Top-level functions and classes (decorators included) are the first boundaries; the code
 *       between them forms its own segments.</li>
 *   <li>A class that is too big is split again on its method boundaries.</li>
 *   <li>Anything still too big is split by lines, up to the budget.</li>
 *   <li>Small neighbouring segments are merged back while they fit the budget.</li>
 * </ol>
 *
 * <p>chunk.py finds the boundaries with Python's {@code ast}. Java has none, so {@link #parse} finds
 * the same boundaries with a small scanner: it follows strings, comments, brackets and line
 * continuations to find logical lines, then uses indentation to find where each def/class ends. It
 * only needs line numbers, never a syntax tree. Differences from {@code ast}, all on unusual input:
 * <ul>
 *   <li>It does not detect every syntax error. A file Python rejects (for example Python 2 code) is
 *       split by lines only by chunk.py; here that happens only when the scanner itself gives up
 *       (an unterminated string, unbalanced brackets, or an indented first statement).</li>
 *   <li>A string that reuses its own quote inside an f-string field (legal since Python 3.12) can
 *       end the string early. Unbalanced results fall back to line splitting.</li>
 *   <li>Token counting follows the regex {@code \w+|[^\w\s]} with Python's notion of word and space
 *       characters, but combining marks are treated as the Unicode tables of the running JDK say.</li>
 * </ul>
 */
final class PythonChunker {

    /** One chunk: 1-based inclusive line numbers and the exact source text. */
    record Chunk(int startLine, int endLine, String text) {}

    /** A def or class: 1-based inclusive lines (decorators included) and its direct methods/classes. */
    private record Block(int start, int end, boolean isClass, List<Block> children) {}

    /** A logical line: where it starts and ends (1-based), its indentation, and what it begins with. */
    private record Logical(int start, int end, int indent, int kind) {}

    private record Span(int start, int end, Block block) {}

    private static final int OTHER = 0;
    private static final int DECORATOR = 1;
    private static final int DEF = 2;
    private static final int CLASS = 3;

    private final List<String> lines;
    private final int[] prefix; // prefix[i] = tokens in lines[0..i)
    private final int budget;

    private PythonChunker(List<String> lines, int budget) {
        this.lines = lines;
        this.budget = budget;
        this.prefix = new int[lines.size() + 1];
        for (int i = 0; i < lines.size(); i++) {
            prefix[i + 1] = prefix[i] + countTokens(lines.get(i));
        }
    }

    /**
     * Chunks Python source. With {@code python} false (a README or other text) the file is split by
     * lines only, which is what chunk.py does for anything it cannot parse.
     */
    static List<Chunk> chunk(String text, int budget, boolean python) {
        if (budget < 1) {
            throw new IllegalArgumentException("budget must be at least 1");
        }
        List<String> lines = splitLines(text);
        if (lines.isEmpty()) {
            return List.of();
        }
        PythonChunker c = new PythonChunker(lines, budget);
        List<Block> body = python ? parse(text) : List.of();
        List<int[]> ranges = c.merge(c.segment(body, 0, lines.size()));
        List<Chunk> out = new ArrayList<>(ranges.size());
        for (int[] r : ranges) {
            out.add(new Chunk(r[0] + 1, r[1], String.join("", lines.subList(r[0], r[1]))));
        }
        return out;
    }

    // ---- chunk.py: spans / split_lines / segment / merge -------------------------------------------

    private static List<Span> spans(List<Block> body, int lo, int hi) {
        List<Span> out = new ArrayList<>();
        int pos = lo;
        for (Block b : body) {
            int s = b.start() - 1;
            int e = b.end();
            if (s > pos) {
                out.add(new Span(pos, s, null));
            }
            out.add(new Span(s, e, b));
            pos = e;
        }
        if (pos < hi) {
            out.add(new Span(pos, hi, null));
        }
        return out;
    }

    private int tokens(int from, int to) {
        return prefix[to] - prefix[from];
    }

    private List<int[]> splitByLines(int lo, int hi) {
        List<int[]> out = new ArrayList<>();
        int start = lo;
        int size = 0;
        for (int i = lo; i < hi; i++) {
            int t = tokens(i, i + 1);
            if (size > 0 && size + t > budget) {
                out.add(new int[] {start, i});
                start = i;
                size = 0;
            }
            size += t;
        }
        if (start < hi) {
            out.add(new int[] {start, hi});
        }
        return out;
    }

    private List<int[]> segment(List<Block> body, int lo, int hi) {
        List<int[]> out = new ArrayList<>();
        for (Span span : spans(body, lo, hi)) {
            int s = span.start();
            int e = Math.min(span.end(), lines.size());
            if (s >= e) {
                continue;
            }
            if (tokens(s, e) <= budget) {
                out.add(new int[] {s, e});
            } else if (span.block() != null && span.block().isClass() && !span.block().children().isEmpty()) {
                out.addAll(segment(span.block().children(), s, e));
            } else {
                out.addAll(splitByLines(s, e));
            }
        }
        return out;
    }

    private List<int[]> merge(List<int[]> ranges) {
        List<int[]> out = new ArrayList<>();
        for (int[] r : ranges) {
            if (!out.isEmpty() && tokens(out.get(out.size() - 1)[0], r[1]) <= budget) {
                out.get(out.size() - 1)[1] = r[1];
            } else {
                out.add(new int[] {r[0], r[1]});
            }
        }
        return out;
    }

    // ---- tokens and lines, as Python counts them --------------------------------------------------

    /** chunk.py count_tokens: each run of word characters is one token, each other non-space character is one. */
    static int countTokens(CharSequence s) {
        int count = 0;
        boolean inWord = false;
        for (int i = 0; i < s.length(); ) {
            int cp = Character.codePointAt(s, i);
            i += Character.charCount(cp);
            if (isWord(cp)) {
                if (!inWord) {
                    count++;
                    inWord = true;
                }
            } else {
                inWord = false;
                if (!isSpace(cp)) {
                    count++;
                }
            }
        }
        return count;
    }

    /** Python re's \w for str: str.isalnum() or underscore. */
    private static boolean isWord(int cp) {
        if (cp < 128) {
            return cp == '_' || (cp >= '0' && cp <= '9') || (cp >= 'a' && cp <= 'z') || (cp >= 'A' && cp <= 'Z');
        }
        if (Character.isLetter(cp)) {
            return true;
        }
        int type = Character.getType(cp);
        return type == Character.DECIMAL_DIGIT_NUMBER || type == Character.LETTER_NUMBER
                || type == Character.OTHER_NUMBER;
    }

    /** Python str.isspace(). */
    private static boolean isSpace(int cp) {
        return switch (cp) {
            case 0x09, 0x0a, 0x0b, 0x0c, 0x0d, 0x1c, 0x1d, 0x1e, 0x1f, 0x20, 0x85, 0xa0, 0x1680,
                 0x2028, 0x2029, 0x202f, 0x205f, 0x3000 -> true;
            default -> cp >= 0x2000 && cp <= 0x200a;
        };
    }

    /** Python str.splitlines(keepends=True). */
    static List<String> splitLines(String t) {
        List<String> out = new ArrayList<>();
        int n = t.length();
        int start = 0;
        int i = 0;
        while (i < n) {
            char c = t.charAt(i);
            boolean terminator = c == '\n' || c == '\r' || c == 0x0b || c == 0x0c || c == 0x1c || c == 0x1d
                    || c == 0x1e || c == 0x85 || c == 0x2028 || c == 0x2029;
            if (terminator) {
                int end = i + 1;
                if (c == '\r' && end < n && t.charAt(end) == '\n') {
                    end++;
                }
                out.add(t.substring(start, end));
                start = end;
                i = end;
            } else {
                i++;
            }
        }
        if (start < n) {
            out.add(t.substring(start));
        }
        return out;
    }

    // ---- finding the def/class boundaries ---------------------------------------------------------

    /** The top-level blocks of a module, or none if the scanner gives up (then the file is split by lines). */
    static List<Block> parse(String text) {
        List<Logical> logical = scan(text);
        if (logical == null || logical.isEmpty() || logical.get(0).indent() != 0) {
            return List.of();
        }
        return blocks(logical, 0, logical.size(), 0);
    }

    private static List<Block> blocks(List<Logical> all, int from, int to, int indent) {
        List<Block> out = new ArrayList<>();
        int decoratorStart = -1;
        int k = from;
        while (k < to) {
            Logical s = all.get(k);
            int m = k + 1;
            while (m < to && all.get(m).indent() > indent) {
                m++;
            }
            if (s.kind() == DECORATOR) {
                if (decoratorStart < 0) {
                    decoratorStart = s.start();
                }
            } else if (s.kind() == DEF || s.kind() == CLASS) {
                int start = decoratorStart >= 0 ? decoratorStart : s.start();
                decoratorStart = -1;
                List<Block> children = List.of();
                if (s.kind() == CLASS && m > k + 1) {
                    children = blocks(all, k + 1, m, all.get(k + 1).indent());
                }
                out.add(new Block(start, all.get(m - 1).end(), s.kind() == CLASS, children));
            } else {
                decoratorStart = -1;
            }
            k = m;
        }
        return out;
    }

    /**
     * Splits the source into logical lines (blank and comment-only lines are skipped). Line numbers
     * count \n, \r\n and \r like Python's tokenizer. Null means the scanner gave up.
     */
    private static List<Logical> scan(String t) {
        int n = t.length();
        int pos = 0;
        int line = 1;
        List<Logical> out = new ArrayList<>();
        while (pos < n) {
            int indent = 0;
            while (pos < n) {
                char c = t.charAt(pos);
                if (c == ' ') {
                    indent++;
                } else if (c == '\t') {
                    indent = (indent / 8 + 1) * 8;
                } else if (c == '\f') {
                    indent = 0;
                } else {
                    break;
                }
                pos++;
            }
            if (pos >= n) {
                break;
            }
            char first = t.charAt(pos);
            if (first == '\n' || first == '\r') {
                pos = afterNewline(t, pos);
                line++;
                continue;
            }
            if (first == '#') {
                pos = endOfLine(t, pos);
                continue;
            }

            int startLine = line;
            int kind = kindAt(t, pos);
            int depth = 0;
            boolean ended = false;
            while (pos < n && !ended) {
                char c = t.charAt(pos);
                switch (c) {
                    case '#' -> pos = endOfLine(t, pos);
                    case '\'', '"' -> {
                        boolean triple = t.startsWith(String.valueOf(c).repeat(3), pos);
                        pos += triple ? 3 : 1;
                        boolean closed = false;
                        while (pos < n && !closed) {
                            char d = t.charAt(pos);
                            if (d == '\\') {
                                pos++;
                                if (pos < n) {
                                    char e = t.charAt(pos);
                                    if (e == '\n' || e == '\r') {
                                        pos = afterNewline(t, pos);
                                        line++;
                                    } else {
                                        pos++;
                                    }
                                }
                            } else if (d == c && (!triple || t.startsWith(String.valueOf(c).repeat(3), pos))) {
                                pos += triple ? 3 : 1;
                                closed = true;
                            } else if (d == '\n' || d == '\r') {
                                if (!triple) {
                                    return null; // unterminated single-quoted string
                                }
                                pos = afterNewline(t, pos);
                                line++;
                            } else {
                                pos++;
                            }
                        }
                        if (!closed) {
                            return null;
                        }
                    }
                    case '(', '[', '{' -> {
                        depth++;
                        pos++;
                    }
                    case ')', ']', '}' -> {
                        depth--;
                        if (depth < 0) {
                            return null;
                        }
                        pos++;
                    }
                    case '\\' -> {
                        if (pos + 1 < n && (t.charAt(pos + 1) == '\n' || t.charAt(pos + 1) == '\r')) {
                            pos = afterNewline(t, pos + 1);
                            line++;
                        } else {
                            pos++;
                        }
                    }
                    case '\n', '\r' -> {
                        if (depth == 0) {
                            out.add(new Logical(startLine, line, indent, kind));
                            ended = true;
                        }
                        pos = afterNewline(t, pos);
                        line++;
                    }
                    default -> pos++;
                }
            }
            if (!ended) {
                if (depth != 0) {
                    return null;
                }
                out.add(new Logical(startLine, line, indent, kind)); // last line without a newline
            }
        }
        return out;
    }

    private static int endOfLine(String t, int pos) {
        int n = t.length();
        while (pos < n && t.charAt(pos) != '\n' && t.charAt(pos) != '\r') {
            pos++;
        }
        return pos;
    }

    private static int afterNewline(String t, int pos) {
        if (t.charAt(pos) == '\r' && pos + 1 < t.length() && t.charAt(pos + 1) == '\n') {
            return pos + 2;
        }
        return pos + 1;
    }

    private static int kindAt(String t, int pos) {
        if (t.charAt(pos) == '@') {
            return DECORATOR;
        }
        if (keyword(t, pos, "class")) {
            return CLASS;
        }
        if (keyword(t, pos, "def")) {
            return DEF;
        }
        if (keyword(t, pos, "async")) {
            int p = pos + 5;
            while (p < t.length() && (t.charAt(p) == ' ' || t.charAt(p) == '\t')) {
                p++;
            }
            return keyword(t, p, "def") ? DEF : OTHER;
        }
        return OTHER;
    }

    /** The keyword at pos, followed by a space or tab (def and class always are). */
    private static boolean keyword(String t, int pos, String word) {
        int end = pos + word.length();
        return t.startsWith(word, pos) && end < t.length()
                && (t.charAt(end) == ' ' || t.charAt(end) == '\t');
    }
}
