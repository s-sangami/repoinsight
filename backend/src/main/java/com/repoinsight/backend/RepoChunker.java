package com.repoinsight.backend;

import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import tools.jackson.databind.JsonNode;

/**
 * Cuts a checked-out repo into the chunks that go into code_chunks: every non-test .py file
 * (chunk.py's job) plus the README at the repo root, each tagged with the file's risk metadata from
 * the stored scoring result.
 *
 * <p>Files that are not in the result (it lists the top maxFilesReturned files; tests, docs and
 * excluded folders are never in it) get null risk, an empty coChanged and no owner, as in chunk.py.
 * Symlinks and files over {@code maxFileBytes} are skipped. Chunks that hold only whitespace are
 * dropped (they cannot be embedded), so a file's chunks rebuild it except for such gaps.
 */
@Component
public class RepoChunker {

    private static final Logger log = LoggerFactory.getLogger(RepoChunker.class);

    /** One chunk with its file's metadata, before it is embedded. */
    public record ChunkRow(String file, int chunkId, int startLine, int endLine, String text,
                           Double riskScore, String riskLevel, String topOwner, List<String> coChanged) {}

    /** What chunking produced: the chunks and how many files they came from. */
    public record Chunked(List<ChunkRow> chunks, int fileCount, String readme) {}

    static final int MAX_CO_CHANGED = 10;

    private static final Pattern README = Pattern.compile("(?i)^readme(\\.(md|markdown|rst|txt))?$");
    private static final Pattern CODING = Pattern.compile("^[ \\t\\f]*#.*?coding[:=][ \\t]*([-\\w.]+)");

    private final IndexingProperties props;
    private final Set<String> nonPyExtensions;
    private final NonPythonFileFilter nonPyFilter;
    private final java.util.function.Supplier<TestPathRule> testRule;

    /** The test-path lists are read from analysis.weights-config on first use, so a bad file fails the index, not startup. */
    @org.springframework.beans.factory.annotation.Autowired
    public RepoChunker(IndexingProperties props, AnalysisProperties analysis, tools.jackson.databind.json.JsonMapper json) {
        this.props = props;
        this.nonPyExtensions = buildNonPyExtensions(props.extensions());
        this.nonPyFilter = new NonPythonFileFilter(props.excludeDirs(), props.maxNonPythonFileBytes());
        this.testRule = new java.util.function.Supplier<>() {
            private volatile TestPathRule rule;

            @Override
            public TestPathRule get() {
                TestPathRule r = rule;
                if (r == null) {
                    synchronized (this) {
                        if (rule == null) {
                            try {
                                rule = TestPathRule.load(
                                        Path.of(analysis.weightsConfig()).toAbsolutePath().normalize(), json);
                            } catch (IOException | RuntimeException e) {
                                throw new IllegalStateException(
                                        "Could not read the test-path lists from " + analysis.weightsConfig(), e);
                            }
                        }
                        r = rule;
                    }
                }
                return r;
            }
        };
    }

    RepoChunker(IndexingProperties props, TestPathRule rule) {
        this.props = props;
        this.nonPyExtensions = buildNonPyExtensions(props.extensions());
        this.nonPyFilter = new NonPythonFileFilter(props.excludeDirs(), props.maxNonPythonFileBytes());
        this.testRule = () -> rule;
    }

    private static Set<String> buildNonPyExtensions(List<String> extensions) {
        Set<String> set = new HashSet<>();
        for (String ext : extensions) {
            String e = ext.startsWith(".") ? ext.toLowerCase(Locale.ROOT) : ("." + ext.toLowerCase(Locale.ROOT));
            if (!e.equals(".py")) set.add(e);
        }
        return set;
    }

    private boolean hasNonPyExtension(String rel) {
        for (String ext : nonPyExtensions) {
            if (rel.toLowerCase(Locale.ROOT).endsWith(ext)) return true;
        }
        return false;
    }

    boolean isTestPath(String path) {
        return testRule.get().isTest(path);
    }

    static boolean isReadme(String path) {
        return !path.contains("/") && README.matcher(path).matches();
    }

    /** The files to index under root: README first, then remaining files sorted by code point. */
    List<String> listFiles(Path root) throws IOException {
        List<String> readmes = new ArrayList<>();
        List<String> rest = new ArrayList<>();
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                if (dir.equals(root)) return FileVisitResult.CONTINUE;
                String name = dir.getFileName() == null ? "" : dir.getFileName().toString();
                if (name.equals(".git")) return FileVisitResult.SKIP_SUBTREE;
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                if (!attrs.isRegularFile() || attrs.isSymbolicLink()) {
                    return FileVisitResult.CONTINUE;
                }
                String rel = root.relativize(file).toString().replace('\\', '/');
                if (isReadme(rel)) {
                    if (attrs.size() <= props.maxFileBytes()) {
                        readmes.add(rel);
                    }
                } else if (rel.endsWith(".py")) {
                    if (attrs.size() <= props.maxFileBytes() && !isTestPath(rel)) {
                        rest.add(rel);
                    }
                } else if (hasNonPyExtension(rel)) {
                    if (!isInExcludedDir(rel) && !nonPyFilter.isExcludedFile(rel, file)) {
                        rest.add(rel);
                    }
                }
                return FileVisitResult.CONTINUE;
            }
        });
        readmes.sort(CodePointOrder.INSTANCE);
        rest.sort(CodePointOrder.INSTANCE);
        List<String> out = new ArrayList<>(readmes.size() + rest.size());
        out.addAll(readmes);
        out.addAll(rest);
        return out;
    }

    private boolean isInExcludedDir(String rel) {
        String[] parts = rel.split("/");
        for (int i = 0; i < parts.length - 1; i++) {
            if (nonPyFilter.isExcludedDir(parts[i])) return true;
        }
        return false;
    }

    public Chunked chunk(Path root, JsonNode scoredResult) throws IOException {
        Map<String, JsonNode> meta = new HashMap<>();
        for (JsonNode f : scoredResult.path("files")) {
            String path = f.path("path").asString("");
            if (!path.isEmpty()) {
                meta.put(path, f);
            }
        }

        List<ChunkRow> rows = new ArrayList<>();
        int files = 0;
        String readme = null;
        int maxChunks = props.maxChunks();
        int nonPyChunks = 0;
        List<String> fileList = listFiles(root);
        for (int fi = 0; fi < fileList.size(); fi++) {
            String rel = fileList.get(fi);
            Path file = root.resolve(rel);
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                continue;
            }
            String text = decode(Files.readAllBytes(file));
            boolean python = rel.endsWith(".py");
            boolean isReadme = isReadme(rel);
            if (isReadme && readme == null) {
                readme = text;
            }
            boolean exempt = python || isReadme;
            if (!exempt && nonPyChunks >= maxChunks) {
                continue;
            }
            int budget = exempt ? props.maxChunkTokens() : props.nonPythonChunkTokens();
            List<PythonChunker.Chunk> pieces = PythonChunker.chunk(text, budget, python);
            JsonNode m = python ? meta.get(rel) : null;
            boolean any = false;
            for (int i = 0; i < pieces.size(); i++) {
                PythonChunker.Chunk c = pieces.get(i);
                if (c.text().isBlank()) {
                    continue;
                }
                if (!exempt && nonPyChunks >= maxChunks) {
                    break;
                }
                any = true;
                rows.add(new ChunkRow(rel, i, c.startLine(), c.endLine(), c.text(),
                        riskScore(m), riskLevel(m), topOwner(m), coChanged(m)));
                if (!exempt) {
                    nonPyChunks++;
                }
            }
            if (any) {
                files++;
            }
        }
        if (nonPyChunks >= maxChunks) {
            log.warn("Non-Python chunk cap reached: {} non-Python chunks (cap={})", nonPyChunks, maxChunks);
        }
        return new Chunked(rows, files, readme);
    }

    private static Double riskScore(JsonNode m) {
        return m != null && m.path("riskScore").isNumber() ? m.path("riskScore").asDouble() : null;
    }

    /** The result uses lowercase levels; code_chunks stores HIGH | MEDIUM | LOW. */
    private static String riskLevel(JsonNode m) {
        if (m == null) {
            return null;
        }
        String level = m.path("riskLevel").asString("");
        return level.isBlank() ? null : level.toUpperCase(Locale.ROOT);
    }

    /** The largest listed owner who is a person: not "Others", not the bots-only placeholder, not a bot. */
    static String topOwner(JsonNode m) {
        if (m == null) {
            return null;
        }
        String owner = PullRequestReviewService.topOwner(m.path("ownership"));
        return owner == null || owner.equals(FileScorer.BOTS_ONLY) ? null : owner;
    }

    private static List<String> coChanged(JsonNode m) {
        List<String> out = new ArrayList<>();
        if (m != null) {
            for (JsonNode p : m.path("coChanged")) {
                if (out.size() < MAX_CO_CHANGED && !p.asString("").isEmpty()) {
                    out.add(p.asString(""));
                }
            }
        }
        return out;
    }

    /** chunk.py read_source: the file's declared encoding (BOM or coding comment), UTF-8 otherwise, bad bytes replaced. */
    static String decode(byte[] bytes) {
        if (bytes.length >= 3 && (bytes[0] & 0xff) == 0xEF && (bytes[1] & 0xff) == 0xBB && (bytes[2] & 0xff) == 0xBF) {
            return new String(bytes, 3, bytes.length - 3, StandardCharsets.UTF_8);
        }
        Charset charset = StandardCharsets.UTF_8;
        String head = new String(bytes, 0, Math.min(bytes.length, 400), StandardCharsets.ISO_8859_1);
        String[] first = head.split("\r\n|\n|\r", 3);
        for (int i = 0; i < Math.min(2, first.length); i++) {
            Matcher m = CODING.matcher(first[i]);
            if (m.find()) {
                charset = charsetFor(m.group(1), charset);
                break;
            }
            if (!first[i].isBlank() && !first[i].stripLeading().startsWith("#")) {
                break; // a coding comment is only valid on the first two lines, before any code
            }
        }
        return new String(bytes, charset);
    }

    private static Charset charsetFor(String name, Charset fallback) {
        String n = name.toLowerCase(Locale.ROOT).replace('_', '-');
        if (n.equals("latin-1") || n.equals("iso-8859-1") || n.startsWith("iso-latin-1")) {
            return StandardCharsets.ISO_8859_1;
        }
        if (n.equals("utf-8") || n.startsWith("utf-8-")) {
            return StandardCharsets.UTF_8;
        }
        try {
            return Charset.forName(name);
        } catch (RuntimeException e) {
            return fallback;
        }
    }
}
