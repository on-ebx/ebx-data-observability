package com.on.ebx.observability.control;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Runs a program with its arguments (no shell), passing each line it writes (output and errors together) to the run's
 * log as it comes, within a time limit: at the limit the program and the programs it started are stopped.
 */
final class ProcessExec {

    /** How it ended: the exit code, or timedOut. */
    record Result(int exitCode, boolean timedOut) {
        boolean ok() {
            return !timedOut && exitCode == 0;
        }
    }

    private ProcessExec() {
    }

    static Result run(List<String> argv, String workingDir, Instant deadline, Consumer<String> log) throws IOException, InterruptedException {
        if (argv.isEmpty()) {
            throw new IllegalArgumentException("No program to run.");
        }
        ProcessBuilder pb = new ProcessBuilder(argv).redirectErrorStream(true);
        if (workingDir != null && !workingDir.isBlank()) {
            File dir = new File(workingDir.trim());
            if (!dir.isDirectory()) {
                throw new IllegalArgumentException("The working folder " + dir + " does not exist on this machine.");
            }
            pb.directory(dir);
        }
        Process p = pb.start();
        // nothing is typed into it: a program that asks a question gets end of input instead of waiting for ever
        p.getOutputStream().close();
        Thread reader = new Thread(() -> copy(p, log), "obs-control-output");
        reader.setDaemon(true);
        reader.start();
        long wait = Math.max(0, Duration.between(Instant.now(), deadline).toMillis());
        boolean ended;
        try {
            ended = p.waitFor(wait, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            // this service stops: the program and the programs it started do not keep running without anyone waiting
            stop(p);
            throw e;
        }
        if (!ended) {
            stop(p);
            reader.join(2000);
            return new Result(-1, true);
        }
        reader.join(5000);
        return new Result(p.exitValue(), false);
    }

    private static void stop(Process p) {
        p.descendants().forEach(ProcessHandle::destroyForcibly);
        p.destroyForcibly();
    }

    private static void copy(Process p, Consumer<String> log) {
        try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), Charset.defaultCharset()))) {
            String line;
            while ((line = r.readLine()) != null) {
                log.accept(line);
            }
        } catch (IOException e) {
            log.accept("(output not readable: " + e.getMessage() + ")");
        }
    }
}
