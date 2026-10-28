package com.repoinsight.backend;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.springframework.stereotype.Component;

/**
 * Runs an external command from an argument list (never a shell string).
 * Output goes to files, so a chatty process can't block on a full pipe.
 */
@Component
public class ProcessRunner {

    private static final int MAX_STDOUT_BYTES = 64 * 1024;
    private static final int STDERR_TAIL_BYTES = 2000;

    public record Result(int exitCode, String stdout, String stderrTail) {}

    public Result run(List<String> command, Path workingDir, Path logBase, Duration timeout)
            throws IOException, InterruptedException, TimeoutException {
        Path out = outputFile(logBase);
        Path err = logBase.resolveSibling(logBase.getFileName() + ".err");

        ProcessBuilder pb = new ProcessBuilder(command)
                .directory(workingDir.toFile())
                .redirectOutput(out.toFile())
                .redirectError(err.toFile());
        Map<String, String> env = pb.environment();
        env.remove("GITHUB_TOKEN"); // never hand the API token to git or python
        env.remove("GH_TOKEN");
        env.put("GIT_TERMINAL_PROMPT", "0"); // fail instead of waiting for a password
        env.put("PYTHONUTF8", "1");
        env.put("PYTHONIOENCODING", "utf-8");

        Process process = pb.start();
        try {
            if (!process.waitFor(Math.max(1, timeout.toMillis()), TimeUnit.MILLISECONDS)) {
                kill(process);
                throw new TimeoutException();
            }
        } catch (InterruptedException e) {
            kill(process);
            throw e;
        }
        return new Result(process.exitValue(), head(out, MAX_STDOUT_BYTES), tail(err, STDERR_TAIL_BYTES));
    }

    /** The file that receives the complete stdout of a run with this logBase ({@link Result#stdout()} is cut short). */
    public static Path outputFile(Path logBase) {
        return logBase.resolveSibling(logBase.getFileName() + ".out");
    }

    private static void kill(Process process) throws InterruptedException {
        process.descendants().forEach(ProcessHandle::destroyForcibly);
        process.destroyForcibly();
        process.waitFor(5, TimeUnit.SECONDS);
    }

    private static String head(Path file, int maxBytes) throws IOException {
        try (InputStream in = Files.newInputStream(file)) {
            return new String(in.readNBytes(maxBytes), StandardCharsets.UTF_8);
        }
    }

    private static String tail(Path file, int maxBytes) throws IOException {
        byte[] all = Files.readAllBytes(file);
        int from = Math.max(0, all.length - maxBytes);
        return new String(all, from, all.length - from, StandardCharsets.UTF_8).strip();
    }
}
