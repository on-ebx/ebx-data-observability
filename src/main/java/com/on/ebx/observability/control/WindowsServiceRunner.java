package com.on.ebx.observability.control;

import com.on.ebx.observability.config.ControlOptions;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * type=windows-service: the Windows service of the EBX application server (Tomcat), on this machine or another one
 * (host), with sc.exe. A restart stops the service, waits until it is stopped, then starts it.
 */
final class WindowsServiceRunner implements Runner {

    /** sc.exe codes that mean the service already is where it should be. */
    private static final int ALREADY_RUNNING = 1056;
    private static final int NOT_STARTED = 1062;
    /** How often the state of a stopping service is asked; tests shorten it. */
    static volatile long pollMs = 2000;

    @Override
    public void run(ControlOptions.Action a, Step step) throws Exception {
        if (!System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows")) {
            throw new Failed("A windows-service action runs only when EBX Observability runs on Windows: use ssh or command here.");
        }
        String kind = a.effectiveKind();
        if (!"start".equals(kind)) {
            sc(a, step, "stop", NOT_STARTED);
            waitStopped(a, step);
        }
        if (!"stop".equals(kind)) {
            sc(a, step, "start", ALREADY_RUNNING);
        }
    }

    private static void sc(ControlOptions.Action a, Step step, String verb, int fine) throws Exception {
        List<String> argv = argv(a, verb);
        step.log("$ " + String.join(" ", argv));
        ProcessExec.Result r = ProcessExec.run(argv, null, step.deadline(), step::log);
        if (!r.timedOut() && r.exitCode() == fine) {
            step.log("(the service already was " + ("stop".equals(verb) ? "stopped" : "running") + ")");
            return;
        }
        CommandRunner.check(r, "sc " + verb);
    }

    /** Asks sc query until the service says STOPPED, within the deadline. */
    private static void waitStopped(ControlOptions.Action a, Step step) throws Exception {
        while (Instant.now().isBefore(step.deadline())) {
            StringBuilder out = new StringBuilder();
            ProcessExec.run(argv(a, "query"), null, step.deadline(), l -> out.append(l).append('\n'));
            if (out.toString().contains("STOPPED")) {
                step.log("Service " + a.getService() + " is stopped.");
                return;
            }
            Thread.sleep(pollMs);
        }
        throw new TimedOut("Service " + a.getService() + " was not stopped within the time limit.");
    }

    static List<String> argv(ControlOptions.Action a, String verb) {
        List<String> argv = new ArrayList<>(List.of("sc.exe"));
        if (a.getHost() != null && !a.getHost().isBlank()) {
            argv.add("\\\\" + a.getHost().trim());
        }
        argv.add(verb);
        argv.add(a.getService().trim());
        return argv;
    }
}
