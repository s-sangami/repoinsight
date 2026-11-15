package com.repoinsight.backend;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Stream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * One analysis: clone or refresh the cached clone, check the commit count,
 * run extract_commits.py, then risk.py --frontend-json, and return that JSON.
 */
@Component
public class AnalysisRunner {

    private static final Logger log = LoggerFactory.getLogger(AnalysisRunner.class);

    private final AnalysisProperties props;
    private final ProcessRunner processes;
    private final JsonMapper json;
    private final JavaScorer javaScorer;
    private final Map<String, ReentrantLock> repoLocks = new ConcurrentHashMap<>();

    public AnalysisRunner(AnalysisProperties props, ProcessRunner processes, JsonMapper json, JavaScorer javaScorer) {
        this.props = props;
        this.processes = processes;
        this.json = json;
        this.javaScorer = javaScorer;
    }

    /** What {@link #run} returns: the scored result and the commit it was scored at. */
    public record Outcome(JsonNode result, String headSha) {}

    public Outcome run(AnalysisJob job) throws InterruptedException {
        RepoUrl repo = job.repo();
        Instant deadline = Instant.now().plus(props.jobTimeout());

        Path jobDir = Path.of(props.workDir()).toAbsolutePath().normalize().resolve(job.id());
        Path cloneDir = cloneDir(repo);
        boolean java = props.scorer() == AnalysisProperties.Scorer.JAVA;
        Path riskScript = java ? null : script(props.riskScript(), "analysis.risk-script");
        Path extractScript = java ? null : script(props.extractScript(), "analysis.extract-script");

        ReentrantLock lock = repoLocks.computeIfAbsent(repo.lockKey(), k -> new ReentrantLock());
        try {
            Files.createDirectories(jobDir);
            if (!lock.tryLock(remaining(deadline).toMillis(), TimeUnit.MILLISECONDS)) {
                throw timeout();
            }
            try {
                prepareClone(repo, cloneDir, jobDir, deadline, false);
                checkCommitCount(repo, cloneDir, jobDir, deadline);
                // Read under the lock, so it is the HEAD that is scored below and not a later fetch's.
                String headSha = headSha(repo, cloneDir, jobDir, deadline);
                JsonNode result = java
                        ? analyzeInJava(repo, cloneDir, jobDir, deadline)
                        : analyze(repo, cloneDir, jobDir, extractScript, riskScript, deadline);
                return new Outcome(result, headSha);
            } finally {
                lock.unlock();
            }
        } catch (IOException e) {
            log.error("Analysis I/O error for {}: {}", repo.key(), e.toString());
            throw new AnalysisException(ErrorCode.INTERNAL_ERROR, "Analysis failed unexpectedly.");
        } finally {
            deleteQuietly(jobDir);
        }
    }

    /** What {@link #withFreshClone} hands to its action: the real HEAD of the just-fetched clone and its history. */
    public record FreshClone(String headSha, GitHistorySource history) {}

    @FunctionalInterface
    public interface CloneAction<T> {
        T apply(FreshClone clone) throws IOException, InterruptedException;
    }

    /**
     * Brings the cached clone up to date, checks the commit limit and runs the action on it under the
     * repo lock and the job timeout. Unlike {@link #run}, a failed fetch or reset fails the call: a
     * stale clone would be stored under a SHA that is no longer the head.
     */
    public <T> T withFreshClone(RepoUrl repo, CloneAction<T> action) throws InterruptedException {
        Instant deadline = Instant.now().plus(props.jobTimeout());
        Path jobDir = Path.of(props.workDir()).toAbsolutePath().normalize().resolve(UUID.randomUUID().toString());
        Path cloneDir = cloneDir(repo);

        ReentrantLock lock = repoLocks.computeIfAbsent(repo.lockKey(), k -> new ReentrantLock());
        try {
            Files.createDirectories(jobDir);
            if (!lock.tryLock(remaining(deadline).toMillis(), TimeUnit.MILLISECONDS)) {
                throw timeout();
            }
            try {
                prepareClone(repo, cloneDir, jobDir, deadline, true);
                checkCommitCount(repo, cloneDir, jobDir, deadline);
                T result = action.apply(new FreshClone(headSha(repo, cloneDir, jobDir, deadline),
                        historySource(repo, cloneDir, jobDir, deadline)));
                remaining(deadline); // throws the timeout error if the action ran past the deadline
                return result;
            } finally {
                lock.unlock();
            }
        } catch (AnalysisException e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            log.error("Analysis I/O error for {}: {}", repo.key(), e.toString());
            throw new AnalysisException(ErrorCode.INTERNAL_ERROR, "Analysis failed unexpectedly.");
        } finally {
            deleteQuietly(jobDir);
        }
    }

    @FunctionalInterface
    public interface CheckoutAction<T> {
        T apply(Path root) throws IOException, InterruptedException;
    }

    /**
     * Runs the action on a private checkout of exactly {@code sha}, a git worktree of the cached clone.
     * The repo lock is held only to create it, so the next analysis can fetch and reset the cache while
     * the action reads files; the worktree is a separate directory and does not move. It is removed
     * when the action returns or fails.
     */
    public <T> T withPinnedCheckout(RepoUrl repo, String sha, CheckoutAction<T> action) throws InterruptedException {
        if (sha == null || !sha.matches("[0-9a-f]{40}([0-9a-f]{24})?")) {
            throw new AnalysisException(ErrorCode.BAD_PARAMETER, "commit SHA must be a full hex object id.");
        }
        Instant deadline = Instant.now().plus(props.jobTimeout());
        Path jobDir = Path.of(props.workDir()).toAbsolutePath().normalize().resolve(UUID.randomUUID().toString());
        Path cloneDir = cloneDir(repo);
        Path checkout = jobDir.resolve("checkout");
        ReentrantLock lock = repoLocks.computeIfAbsent(repo.lockKey(), k -> new ReentrantLock());
        boolean added = false;
        try {
            Files.createDirectories(jobDir);
            if (!lock.tryLock(remaining(deadline).toMillis(), TimeUnit.MILLISECONDS)) {
                throw timeout();
            }
            try {
                ProcessRunner.Result add = exec(
                        List.of(props.gitPath(), "worktree", "add", "--detach", "--quiet", checkout.toString(), sha),
                        cloneDir, jobDir, "worktree-add", deadline);
                if (add.exitCode() != 0) {
                    log.warn("git worktree add failed for {} at {} (exit {}): {}",
                            repo.key(), sha, add.exitCode(), add.stderrTail());
                    throw new AnalysisException(ErrorCode.INTERNAL_ERROR, "Could not check out the repository.");
                }
                added = true;
            } finally {
                lock.unlock();
            }
            T result = action.apply(checkout);
            remaining(deadline); // throws the timeout error if the action ran past the deadline
            return result;
        } catch (AnalysisException e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            log.error("Checkout I/O error for {}: {}", repo.key(), e.toString());
            throw new AnalysisException(ErrorCode.INTERNAL_ERROR, "Reading the repository failed unexpectedly.");
        } finally {
            if (added) {
                removeWorktree(repo, cloneDir, checkout, jobDir, lock);
            }
            deleteQuietly(jobDir);
        }
    }

    /** Best effort: a leftover worktree only costs disk and is pruned on the next call. */
    private void removeWorktree(RepoUrl repo, Path cloneDir, Path checkout, Path jobDir, ReentrantLock lock) {
        boolean locked = false;
        try {
            locked = lock.tryLock(60, TimeUnit.SECONDS);
            if (locked) {
                Instant cleanup = Instant.now().plusSeconds(60); // its own deadline: the job's may be spent
                exec(List.of(props.gitPath(), "worktree", "remove", "--force", checkout.toString()),
                        cloneDir, jobDir, "worktree-remove", cleanup);
                exec(List.of(props.gitPath(), "worktree", "prune"), cloneDir, jobDir, "worktree-prune", cleanup);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException e) {
            log.warn("Could not remove the checkout of {}: {}", repo.key(), e.toString());
        } finally {
            if (locked) {
                lock.unlock();
            }
        }
    }

    private Path cloneDir(RepoUrl repo) {
        Path reposDir = Path.of(props.reposDir()).toAbsolutePath().normalize();
        Path cloneDir = reposDir.resolve(repo.owner()).resolve(repo.name()).normalize();
        if (!cloneDir.startsWith(reposDir)) {
            throw new AnalysisException(ErrorCode.BAD_PARAMETER, "Invalid repository.");
        }
        return cloneDir;
    }

    private String headSha(RepoUrl repo, Path cloneDir, Path jobDir, Instant deadline) throws InterruptedException {
        ProcessRunner.Result head = exec(List.of(props.gitPath(), "rev-parse", "HEAD"),
                cloneDir, jobDir, "headsha", deadline);
        String sha = head.stdout().trim();
        if (head.exitCode() != 0 || !sha.matches("[0-9a-f]{40}([0-9a-f]{24})?")) {
            log.warn("Could not read HEAD for {} (exit {}): {}", repo.key(), head.exitCode(), head.stderrTail());
            throw new AnalysisException(ErrorCode.INTERNAL_ERROR, "Could not read the repository history.");
        }
        return sha;
    }

    private void prepareClone(RepoUrl repo, Path cloneDir, Path jobDir, Instant deadline, boolean strict)
            throws IOException, InterruptedException {
        if (Files.isDirectory(cloneDir.resolve(".git"))) {
            ProcessRunner.Result fetch = exec(List.of(props.gitPath(), "fetch", "--prune", "origin"),
                    cloneDir, jobDir, "fetch", deadline);
            if (fetch.exitCode() != 0) {
                if (strict) {
                    log.warn("git fetch failed for {} (exit {}): {}", repo.key(), fetch.exitCode(), fetch.stderrTail());
                    throw new AnalysisException(ErrorCode.INTERNAL_ERROR, "Fetching the repository failed.");
                }
                log.warn("git fetch failed for {} (exit {}); using the cached clone as is: {}",
                        repo.key(), fetch.exitCode(), fetch.stderrTail());
                return;
            }
            // The cache is ours and never edited, so move the checked-out branch to what was fetched.
            ProcessRunner.Result reset = exec(List.of(props.gitPath(), "reset", "--hard", "@{upstream}"),
                    cloneDir, jobDir, "reset", deadline);
            if (reset.exitCode() != 0) {
                if (strict) {
                    log.warn("git reset failed for {} (exit {}): {}", repo.key(), reset.exitCode(), reset.stderrTail());
                    throw new AnalysisException(ErrorCode.INTERNAL_ERROR, "Updating the cached repository failed.");
                }
                log.warn("git reset failed for {} (exit {}); using the cached clone as is: {}",
                        repo.key(), reset.exitCode(), reset.stderrTail());
            }
            return;
        }

        Files.createDirectories(cloneDir.getParent());
        deleteQuietly(cloneDir); // leftovers from an earlier failed clone
        ProcessRunner.Result clone;
        try {
            clone = exec(List.of(props.gitPath(), "clone", "--quiet", "--", repo.cloneUrl(), cloneDir.toString()),
                    cloneDir.getParent(), jobDir, "clone", deadline);
        } catch (AnalysisException | InterruptedException e) {
            deleteQuietly(cloneDir); // never leave a half clone that looks cached
            throw e;
        }
        if (clone.exitCode() != 0) {
            deleteQuietly(cloneDir);
            String err = clone.stderrTail().toLowerCase();
            log.warn("git clone failed for {} (exit {}): {}", repo.key(), clone.exitCode(), clone.stderrTail());
            // With prompts disabled, a private or missing repo shows up as an auth failure
            if (err.contains("not found") || err.contains("terminal prompts disabled")
                    || err.contains("authentication failed")) {
                throw new AnalysisException(ErrorCode.REPO_NOT_FOUND,
                        "Repository '" + repo.fullName() + "' was not found or is not public.");
            }
            throw new AnalysisException(ErrorCode.INTERNAL_ERROR, "Cloning the repository failed.");
        }
    }

    private void checkCommitCount(RepoUrl repo, Path cloneDir, Path jobDir, Instant deadline)
            throws InterruptedException {
        ProcessRunner.Result count = exec(List.of(props.gitPath(), "rev-list", "--count", "HEAD"),
                cloneDir, jobDir, "count", deadline);
        long commits;
        try {
            commits = Long.parseLong(count.stdout().trim());
        } catch (NumberFormatException e) {
            log.warn("Could not count commits for {} (exit {}): {}", repo.key(), count.exitCode(), count.stderrTail());
            throw new AnalysisException(ErrorCode.INTERNAL_ERROR, "Could not read the repository history.");
        }
        log.info("{} has {} commits", repo.key(), commits);
        if (commits > props.maxCommits()) {
            throw new AnalysisException(ErrorCode.REPO_TOO_LARGE,
                    "Repository has " + commits + " commits; the limit is " + props.maxCommits() + ".");
        }
    }

    private JsonNode analyze(RepoUrl repo, Path cloneDir, Path jobDir, Path extractScript, Path riskScript,
                             Instant deadline) throws IOException, InterruptedException {
        Path csv = jobDir.resolve("commits.csv");
        Path out = jobDir.resolve("frontend.json");

        ProcessRunner.Result extract = exec(
                List.of(props.pythonPath(), extractScript.toString(), cloneDir.toString(), csv.toString()),
                jobDir, jobDir, "extract", deadline);
        if (extract.exitCode() != 0) {
            log.warn("extract_commits.py failed for {} (exit {}): {}", repo.key(), extract.exitCode(), extract.stderrTail());
            throw new AnalysisException(ErrorCode.INTERNAL_ERROR, "Extracting the commit history failed.");
        }

        ProcessRunner.Result risk = exec(
                List.of(props.pythonPath(), riskScript.toString(), csv.toString(),
                        "--repo", cloneDir.toString(),
                        "--frontend-json", out.toString(),
                        "--months", String.valueOf(props.months())),
                jobDir, jobDir, "risk", deadline);
        if (risk.exitCode() != 0 || !Files.isRegularFile(out)) {
            log.warn("risk.py failed for {} (exit {}): {}", repo.key(), risk.exitCode(), risk.stderrTail());
            throw new AnalysisException(ErrorCode.INTERNAL_ERROR, "Scoring the repository failed.");
        }

        if (Files.size(out) > props.maxResultBytes()) {
            log.warn("Result for {} is {} bytes, over the limit of {}", repo.key(), Files.size(out), props.maxResultBytes());
            throw new AnalysisException(ErrorCode.INTERNAL_ERROR, "The analysis result is too large.");
        }
        try {
            return json.readTree(Files.readAllBytes(out));
        } catch (RuntimeException e) {
            log.warn("risk.py wrote invalid JSON for {}: {}", repo.key(), e.getMessage());
            throw new AnalysisException(ErrorCode.INTERNAL_ERROR, "The analysis produced invalid output.");
        }
    }

    /** analysis.scorer=java: read the history with git and score it in-process instead of running risk.py. */
    private JsonNode analyzeInJava(RepoUrl repo, Path cloneDir, Path jobDir, Instant deadline)
            throws InterruptedException {
        GitHistorySource source = historySource(repo, cloneDir, jobDir, deadline);
        JsonNode result;
        try {
            result = javaScorer.score(repo, source);
        } catch (AnalysisException e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            log.error("Java scoring failed for {}", repo.key(), e);
            throw new AnalysisException(ErrorCode.INTERNAL_ERROR, "Scoring the repository failed.");
        }
        remaining(deadline); // throws the timeout error if scoring ran past the deadline
        int bytes = json.writeValueAsBytes(result).length;
        if (bytes > props.maxResultBytes()) {
            log.warn("Result for {} is {} bytes, over the limit of {}", repo.key(), bytes, props.maxResultBytes());
            throw new AnalysisException(ErrorCode.INTERNAL_ERROR, "The analysis result is too large.");
        }
        return result;
    }

    private GitHistorySource historySource(RepoUrl repo, Path cloneDir, Path jobDir, Instant deadline) {
        return new GitCliHistorySource((args, label) -> {
            List<String> command = new ArrayList<>();
            command.add(props.gitPath());
            command.addAll(args);
            ProcessRunner.Result result = exec(command, cloneDir, jobDir, label, deadline);
            if (result.exitCode() != 0) {
                log.warn("git {} failed for {} (exit {}): {}", label, repo.key(), result.exitCode(), result.stderrTail());
                throw new AnalysisException(ErrorCode.INTERNAL_ERROR, "Reading the commit history failed.");
            }
            return ProcessRunner.outputFile(jobDir.resolve(label));
        });
    }

    private ProcessRunner.Result exec(List<String> command, Path cwd, Path jobDir, String label, Instant deadline)
            throws InterruptedException {
        Duration left = remaining(deadline);
        try {
            return processes.run(command, cwd, jobDir.resolve(label), left);
        } catch (TimeoutException e) {
            throw timeout();
        } catch (IOException e) {
            log.error("Could not run step '{}' with '{}': {}", label, command.get(0), e.getMessage());
            throw new AnalysisException(ErrorCode.INTERNAL_ERROR, "Analysis tooling is not available on the server.");
        }
    }

    private static Duration remaining(Instant deadline) {
        Duration left = Duration.between(Instant.now(), deadline);
        if (left.isNegative() || left.isZero()) {
            throw timeout();
        }
        return left;
    }

    private static AnalysisException timeout() {
        return new AnalysisException(ErrorCode.ANALYSIS_TIMEOUT, "Analysis did not finish within the time limit.");
    }

    private static Path script(String configured, String property) {
        Path path = Path.of(configured).toAbsolutePath().normalize();
        if (!Files.isRegularFile(path)) {
            log.error("{} points to a missing file: {}", property, path);
            throw new AnalysisException(ErrorCode.INTERNAL_ERROR, "Analysis tooling is not configured on the server.");
        }
        return path;
    }

    private static void deleteQuietly(Path dir) {
        if (!Files.exists(dir)) return;
        try (Stream<Path> walk = Files.walk(dir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    p.toFile().setWritable(true); // git marks pack files read-only on Windows
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                    // best effort
                }
            });
        } catch (IOException ignored) {
            // best effort
        }
    }
}
