package io.featureintel.git;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Brings colleagues' new commits into a clone on the same computer, so their changes are noticed without anyone running
 * "git fetch". Uses the installed git, which already knows the person's credentials and proxy, and never asks for any.
 * <p>
 * The branches go to refs of our own instead of refs/remotes/origin: the person's branches, working tree and
 * origin/* stay exactly as they left them, and "git push --force-with-lease" keeps protecting them.
 */
@Component
class LocalFetcher {

    static final String FETCHED_REFS = "refs/feature-intelligence/origin/";
    private static final Logger log = LoggerFactory.getLogger(LocalFetcher.class);
    private static final long TIMEOUT_SECONDS = 60;

    /** Returns whether origin was fetched. Being offline or having no origin is normal and never fails a scan. */
    boolean fetch(Path repository) {
        try {
            if (run(repository, List.of("config", "--get", "remote.origin.url")).code() != 0) {
                return false;
            }
            // --refmap= keeps git from also moving refs/remotes/origin/*.
            Result r = run(repository, List.of("fetch", "--quiet", "--prune", "--no-tags", "--no-write-fetch-head",
                    "--no-recurse-submodules", "--refmap=", "origin", "+refs/heads/*:" + FETCHED_REFS + "*"));
            if (r.code() != 0) {
                log.warn("Could not fetch origin of {}; scanning what is already there. git said: {}", repository, r.output());
            }
            return r.code() == 0;
        } catch (IOException e) {
            log.warn("Could not run git to fetch {}: {}", repository, e.getMessage());
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private record Result(int code, String output) {
    }

    private static Result run(Path repository, List<String> arguments) throws IOException, InterruptedException {
        List<String> command = new ArrayList<>(List.of("git", "-C", repository.toString()));
        command.addAll(arguments);
        // Output goes to a file: reading a pipe could block past the timeout.
        Path output = Files.createTempFile("fi-git", ".log");
        try {
            ProcessBuilder builder = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(output.toFile());
            Map<String, String> env = builder.environment();
            // Runs in the background: a missing login must fail quietly, not open a window or wait for a password.
            env.put("GIT_TERMINAL_PROMPT", "0");
            env.put("GCM_INTERACTIVE", "never");
            env.put("GIT_ASKPASS", "true");
            env.put("SSH_ASKPASS_REQUIRE", "never");
            env.putIfAbsent("GIT_SSH_COMMAND", "ssh -o BatchMode=yes");
            Process process = builder.start();
            process.getOutputStream().close();
            if (!process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                process.descendants().forEach(ProcessHandle::destroyForcibly);
                process.destroyForcibly().waitFor();
                return new Result(-1, "timed out after " + TIMEOUT_SECONDS + " seconds");
            }
            String text = new String(Files.readAllBytes(output), StandardCharsets.UTF_8).strip();
            return new Result(process.exitValue(), text.length() > 500 ? text.substring(0, 500) : text);
        } finally {
            try {
                Files.deleteIfExists(output);
            } catch (IOException ignored) {
                // Windows may still hold the file for a moment; it is in the temp folder
            }
        }
    }
}
