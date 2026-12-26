package com.on.ebx.observability.control;

import com.on.ebx.observability.config.ControlOptions;

import java.util.List;

/**
 * type=command: a program on this machine with its arguments (the Tomcat startup or shutdown script, systemctl,
 * docker, a company script). Exit code 0 is success.
 */
final class CommandRunner implements Runner {

    @Override
    public void run(ControlOptions.Action a, Step step) throws Exception {
        List<String> argv = CommandLine.split(a.getCommand());
        step.log("$ " + String.join(" ", argv));
        check(ProcessExec.run(argv, a.getWorkingDir(), step.deadline(), step::log), argv.get(0));
    }

    /** Turns the end of a program into success, a time-out or a failure with its exit code. */
    static void check(ProcessExec.Result r, String program) throws Failed, TimedOut {
        if (r.timedOut()) {
            throw new TimedOut(program + " did not end within the time limit and was stopped.");
        }
        if (r.exitCode() != 0) {
            throw new Failed(program + " ended with exit code " + r.exitCode() + ": see its output.");
        }
    }
}
