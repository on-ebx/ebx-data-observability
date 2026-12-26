package com.on.ebx.observability.control;

import com.on.ebx.observability.config.ControlOptions;

import java.util.ArrayList;
import java.util.List;

/**
 * type=ssh: a command on another machine, through the system's own ssh client (Windows 10 and later, Linux, macOS):
 * key sign-in only (BatchMode, never a password prompt), the host's key must be known already (StrictHostKeyChecking),
 * and a connection time-out. The command is one argument of ssh, run by the remote account's shell.
 */
final class SshRunner implements Runner {

    @Override
    public void run(ControlOptions.Action a, Step step) throws Exception {
        List<String> argv = argv(a);
        step.log("$ ssh " + a.getUser() + "@" + a.getHost() + " " + a.getCommand());
        CommandRunner.check(ProcessExec.run(argv, null, step.deadline(), step::log), "ssh");
    }

    static List<String> argv(ControlOptions.Action a) {
        List<String> argv = new ArrayList<>(List.of("ssh", "-o", "BatchMode=yes", "-o", "StrictHostKeyChecking=yes", "-o", "ConnectTimeout=20",
                "-p", String.valueOf(a.getPort())));
        if (a.getKeyFile() != null && !a.getKeyFile().isBlank()) {
            argv.addAll(List.of("-i", a.getKeyFile().trim()));
        }
        if (a.getKnownHostsFile() != null && !a.getKnownHostsFile().isBlank()) {
            argv.addAll(List.of("-o", "UserKnownHostsFile=" + a.getKnownHostsFile().trim()));
        }
        // after --, nothing is read as an option of ssh: a host or user starting with - cannot add one
        argv.add("--");
        argv.add(a.getUser().trim() + "@" + a.getHost().trim());
        argv.add(a.getCommand().trim());
        return argv;
    }
}
