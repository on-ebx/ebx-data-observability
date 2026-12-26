package com.on.ebx.observability.control;

import com.on.ebx.observability.config.ControlOptions;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Commands run as written, without a shell, within their time limit; ssh and sc.exe get safe arguments. */
class CommandRunnerTest {

    /** The java of the tests: a program that exists on every machine the tests run on. */
    private static final String JAVA = ProcessHandle.current().info().command().orElse("java");

    private static Runner.Step step(List<String> out, long seconds) {
        Instant deadline = Instant.now().plusSeconds(seconds);
        return new Runner.Step() {
            @Override public void log(String line) { out.add(line); }
            @Override public void link(String url) { }
            @Override public Instant deadline() { return deadline; }
            @Override public String secret(String reference) { return reference; }
        };
    }

    private static ControlOptions.Action command(String cmd) {
        ControlOptions.Action a = new ControlOptions.Action();
        a.setCommand(cmd);
        return a;
    }

    @Test
    void quotesKeepSpacesAndNothingIsShellSyntax() {
        assertThat(CommandLine.split("\"C:/Program Files/Tomcat/bin/shutdown.bat\" -force 'a b'"))
                .containsExactly("C:/Program Files/Tomcat/bin/shutdown.bat", "-force", "a b");
        assertThat(CommandLine.split("restart.sh; rm -rf /")).containsExactly("restart.sh;", "rm", "-rf", "/");
        assertThatThrownBy(() -> CommandLine.split("run \"open")).hasMessageContaining("not closed");
    }

    @Test
    void theOutputIsKeptAndTheExitCodeDecides() throws Exception {
        List<String> out = new ArrayList<>();
        new CommandRunner().run(command("\"" + JAVA + "\" -version"), step(out, 60));
        assertThat(String.join("\n", out)).containsIgnoringCase("version");
        assertThatThrownBy(() -> new CommandRunner().run(command("\"" + JAVA + "\" -no-such-option"), step(new ArrayList<>(), 60)))
                .isInstanceOf(Runner.Failed.class).hasMessageContaining("exit code");
    }

    @Test
    void aCommandPastItsTimeLimitIsStopped() {
        String cp = System.getProperty("java.class.path");
        ControlOptions.Action a = command("\"" + JAVA + "\" -cp \"" + cp + "\" " + Sleeper.class.getName());
        assertThatThrownBy(() -> new CommandRunner().run(a, step(new ArrayList<>(), 2))).isInstanceOf(Runner.TimedOut.class);
    }

    @Test
    void sshAndScGetFixedArguments() {
        ControlOptions.Action a = command("sudo systemctl restart tomcat");
        a.setHost("-oProxyCommand=evil");
        a.setUser("ebx");
        a.setKeyFile("C:/keys/id");
        List<String> argv = SshRunner.argv(a);
        assertThat(argv).contains("BatchMode=yes", "StrictHostKeyChecking=yes", "-i", "C:/keys/id");
        assertThat(argv.indexOf("--")).as("the host is after --, never an option").isLessThan(argv.indexOf("ebx@-oProxyCommand=evil"));
        a.setService("Tomcat9");
        a.setHost("ebx-01");
        assertThat(WindowsServiceRunner.argv(a, "stop")).containsExactly("sc.exe", "\\\\ebx-01", "stop", "Tomcat9");
    }

    /** Waits for a minute: stands for a command that hangs. */
    public static final class Sleeper {
        public static void main(String[] args) throws InterruptedException {
            Thread.sleep(60_000);
        }
    }
}
