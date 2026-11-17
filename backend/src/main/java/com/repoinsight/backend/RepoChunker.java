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
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.stereotype.Component;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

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

    /** One chunk with its file's metadata, before it is embedded. */
    public record ChunkRow(String file, int chunkId, int startLine, int endLine, String text,
                           Double riskScore, String riskLevel, String topOwner, List<String> coChanged) {}

    /** What chunking produced: the chunks and how many files they came from. */
    public record Chunked(List<ChunkRow> chunks, int fileCount, String readme) {}

    static final int MAX_CO_CHANGED = 10;

    private static final Pattern README = Pattern.compile("(?i)^readme(\\.(md|markdown|rst|txt))?$");
    private static final Pattern CODING = Pattern.compile("^[ \\t\\f]*#.*?coding[:=][ \\t]*([-\\w.]+)");

    private final IndexingProperties props;
    private final AnalysisProperties analysisProps;
    private final JsonMapper json;
    private volatile ScoringConfig scoringConfig;
    private final java.util.function.Supplier<TestPathRule> testRule;

    /** The test-path lists are read from analysis.weights-config on first use, so a bad file fails the index, not startup. */
    @org.springframework.beans.factory.annotation.Autowired
    public RepoChunker(IndexingProperties props, AnalysisProperties analysisProps, JsonMapper json) {
        this.props = props;
        this.analysisProps = analysisProps;
        this.json = json;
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
                                        Path.of(analysisProps.weightsConfig()).toAbsolutePath().normalize(), json);
                            } catch (IOException | RuntimeException e) {
                                throw new IllegalStateException(
                                        "Could not read the test-path lists from " + analysisProps.weightsConfig(), e);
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
        this.analysisProps = null;
        this.json = null;
        this.testRule = () -> rule;
    }

    private ScoringConfig scoringConfig() {
        ScoringConfig loaded = scoringConfig;
        if (loaded != null) return loaded;
        synchronized (this) {
            if (scoringConfig == null) {
                try {
                    scoringConfig = ScoringConfig.load(
                            Path.of(analysisProps.weightsConfig()).toAbsolutePath().normalize(), json);
                } catch (IOException | RuntimeException e) {
                    throw new AnalysisException(ErrorCode.INTERNAL_ERROR, "Scoring configuration is not available.");
                }
            }
            return scoringConfig;
        }
    }

    /**
     * search.py is_test_path: a file is test code when any folder in its path is a test dir
     * (from config/weights.json excluded.dirs, filtered to test-related ones), or its lower-cased
     * file name starts with an excluded prefix, ends with an excluded suffix, or equals an excluded
     * file name. Docs, vendor and build dirs are scoring exclusions, not test code.
     */
    static boolean isTestPath(String path, ScoringConfig cfg) {
        String[] parts = path.toLowerCase(Locale.ROOT).split("/", -1);
        String base = parts[parts.length - 1];
        for (int i = 0; i < parts.length - 1; i++) {
            String dir = parts[i];
            if ((dir.startsWith("test") || dir.equals("__tests__")) && cfg.excludedDirs().contains(dir)) {
                return true;
            }
        }
        for (String prefix : cfg.excludedFilePrefixes()) {
            if (base.startsWith(prefix)) return true;
        }
        for (String suffix : cfg.excludedFileSuffixes()) {
            if (base.endsWith(suffix)) return true;
        }
        return cfg.excludedFileNames().contains(base);
    }

    boolean isTestPath(String path) {
        return testRule.get().isTest(path);
    }

    static boolean isReadme(String path) {
        return !path.contains("/") && README.matcher(path).matches();
    }

    /** The files to index under root, repo-relative with forward slashes, sorted by code point. */
    List<String> listFiles(Path root) throws IOException {
        ScoringConfig cfg = scoringConfig();
        List<String> out = new ArrayList<>();
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                return dir.getFileName() != null && dir.getFileName().toString().equals(".git") && !dir.equals(root)
                        ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                if (!attrs.isRegularFile() || attrs.isSymbolicLink() || attrs.size() > props.maxFileBytes()) {
                    return FileVisitResult.CONTINUE;
                }
                String rel = root.relativize(file).toString().replace('\\', '/');
                if ((rel.endsWith(".py") && !isTestPath(rel, cfg)) || isReadme(rel)) {
                    out.add(rel);
                }
                return FileVisitResult.CONTINUE;
            }
        });
        out.sort(CodePointOrder.INSTANCE);
        return out;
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
        for (String rel : listFiles(root)) {
            Path file = root.resolve(rel);
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                continue;
            }
            String text = decode(Files.readAllBytes(file));
            boolean python = rel.endsWith(".py");
            if (!python && readme == null) {
                readme = text;
            }
            List<PythonChunker.Chunk> pieces = PythonChunker.chunk(text, props.maxChunkTokens(), python);
            JsonNode m = python ? meta.get(rel) : null;
            boolean any = false;
            for (int i = 0; i < pieces.size(); i++) {
                PythonChunker.Chunk c = pieces.get(i);
                if (c.text().isBlank()) {
                    continue;
                }
                any = true;
                rows.add(new ChunkRow(rel, i, c.startLine(), c.endLine(), c.text(),
                        riskScore(m), riskLevel(m), topOwner(m), coChanged(m)));
            }
            if (any) {
                files++;
            }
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
