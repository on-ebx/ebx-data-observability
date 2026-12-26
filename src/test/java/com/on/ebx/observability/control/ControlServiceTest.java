package com.on.ebx.observability.control;

import com.on.ebx.observability.access.AuditNote;
import com.on.ebx.observability.harness.TestEnv;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Running actions: reasons, confirmations, one at a time per environment, alerts paused, health followed, all recorded. */
class ControlServiceTest {

    @TempDir
    Path dir;
    TestEnv env;
    final List<AuditNote> notes = new CopyOnWriteArrayList<>();
    final AtomicReference<ControlService.Seen> health = new AtomicReference<>();
    final AtomicReference<Runner> runner = new AtomicReference<>((a, s) -> s.log("ran"));
    ControlService control;

    static String settings(boolean enabled, String devCommand) {
        return "obs.instances[0].id=prod\nobs.instances[0].environment=prod\nobs.instances[0].base-url=http://127.0.0.1:1\n"
                + "obs.instances[1].id=dev\nobs.instances[1].environment=dev\nobs.instances[1].base-url=http://127.0.0.1:1\n"
                + "obs.control.enabled=" + enabled + "\n"
                + "obs.control.health-wait=2s\n"
                + "obs.control.actions[0].id=restart-prod\nobs.control.actions[0].environment=prod\nobs.control.actions[0].kind=restart\n"
                + "obs.control.actions[0].type=command\nobs.control.actions[0].command=restart.sh\n"
                + "obs.control.actions[1].id=deploy-dev\nobs.control.actions[1].environment=dev\nobs.control.actions[1].kind=pipeline\n"
                + "obs.control.actions[1].type=command\n" + (devCommand == null ? "" : "obs.control.actions[1].command=" + devCommand + "\n");
    }

    @BeforeEach
    void start() throws Exception {
        env = new TestEnv(dir, settings(true, "deploy.sh"));
        ControlService.healthPollMs = 20;
        Runner delegate = (a, s) -> runner.get().run(a, s);
        control = new ControlService(env.config, env.secrets, env.alerts, env.store, e -> notes.add((AuditNote) e), id -> health.get(),
                Map.of("command", delegate));
    }

    @AfterEach
    void stop() {
        control.stop();
        env.close();
    }

    private ControlRun.View waitEnd(String id) throws InterruptedException {
        for (int i = 0; i < 300; i++) {
            ControlRun.View v = control.run(id);
            if (!v.state().equals("RUNNING") && !v.state().equals("WAITING")) {
                return v;
            }
            Thread.sleep(20);
        }
        throw new AssertionError("the run did not end");
    }

    @Test
    void aRestartWaitsForEbxToAnswerAgainThenSaysSo() throws Exception {
        new Thread(() -> {
            try {
                Thread.sleep(200);
            } catch (InterruptedException e) {
                return;
            }
            health.set(new ControlService.Seen("UP", Instant.now()));
        }).start();
        ControlRun.View v = control.start("restart-prod", "olivia", "memory leak after deployment", "Prod");
        assertThat(v.state()).isIn("RUNNING", "WAITING");
        ControlRun.View end = waitEnd(v.id());
        assertThat(end.state()).isEqualTo("DONE");
        assertThat(end.message()).contains("answers again after");
        assertThat(end.output()).contains("ran");
        assertThat(notes).extracting(AuditNote::message).anyMatch(m -> m.contains("olivia started") && m.contains("memory leak after deployment"))
                .anyMatch(m -> m.contains(": done after"));
    }

    @Test
    void ebxThatDoesNotComeBackIsAFailureAndAlertsApplyAgain() throws Exception {
        health.set(new ControlService.Seen("DOWN", Instant.now().plusSeconds(60)));
        ControlRun.View end = waitEnd(control.start("restart-prod", "olivia", "planned restart", "prod").id());
        assertThat(end.state()).isEqualTo("FAILED");
        assertThat(end.message()).contains("did not answer");
    }

    @Test
    void aFailingActionSaysWhy() throws Exception {
        runner.set((a, s) -> {
            throw new Runner.Failed("restart.sh ended with exit code 3: see its output.");
        });
        ControlRun.View end = waitEnd(control.start("deploy-dev", "olivia", "release 2.0", null).id());
        assertThat(end.state()).isEqualTo("FAILED");
        assertThat(end.message()).isEqualTo("restart.sh ended with exit code 3: see its output.");
    }

    @Test
    void reasonsConfirmationsAndOneRunPerEnvironment() throws Exception {
        assertThatThrownBy(() -> control.start("restart-prod", "olivia", " ", "prod")).hasMessageContaining("Say why");
        assertThatThrownBy(() -> control.start("restart-prod", "olivia", "planned", "dev")).as("production asks for its name")
                .hasMessageContaining("Type the name of the environment");
        assertThatThrownBy(() -> control.start("nothing", "olivia", "planned", null)).isInstanceOf(NoSuchElementException.class);
        runner.set((a, s) -> Thread.sleep(500));
        control.start("deploy-dev", "olivia", "release 2.0", null);
        assertThatThrownBy(() -> control.start("deploy-dev", "omar", "again", null)).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("started by olivia, is still running");
        assertThat(control.actions()).filteredOn(a -> a.id().equals("deploy-dev")).first().extracting(ControlService.ActionView::busy).isEqualTo(true);
        assertThat(control.actions()).filteredOn(a -> a.id().equals("restart-prod")).first().extracting(ControlService.ActionView::confirm).isEqualTo("type-name");
    }

    @Test
    void switchedOffItAnswersNothing() throws Exception {
        env.rewrite(settings(false, "deploy.sh"));
        assertThatThrownBy(() -> control.actions()).isInstanceOf(NoSuchElementException.class).hasMessageContaining("switched off");
        assertThatThrownBy(() -> control.start("deploy-dev", "olivia", "release", null)).isInstanceOf(NoSuchElementException.class);
    }

    @Test
    void anActionThatCannotRunIsRefusedBeforeItStarts() throws Exception {
        env.rewrite(settings(true, null));
        assertThatThrownBy(() -> control.start("deploy-dev", "olivia", "release", null)).hasMessageContaining("Set command");
    }

    @Test
    void theTerminalGetsOnlyTheLinesItDoesNotHaveYet() {
        ControlRun r = new ControlRun("a", "A", "dev", "pipeline", "olivia", "why");
        r.log("$ deploy.sh");
        r.log("step 1");
        ControlRun.Output first = r.output(0);
        assertThat(first.lines()).containsExactly("$ deploy.sh", "step 1");
        r.log("step 2");
        ControlRun.Output next = r.output(first.total());
        assertThat(next.lines()).containsExactly("step 2");
        assertThat(next.gap()).isFalse();
        for (int i = 0; i < ControlRun.MAX_LINES + 10; i++) {
            r.log("line " + i);
        }
        ControlRun.Output late = r.output(next.total());
        assertThat(late.gap()).as("some lines were dropped in between").isTrue();
        assertThat(late.lines()).hasSize(ControlRun.MAX_LINES).last().isEqualTo("line " + (ControlRun.MAX_LINES + 9));
        assertThat(r.output(late.total()).lines()).isEmpty();
    }
}
