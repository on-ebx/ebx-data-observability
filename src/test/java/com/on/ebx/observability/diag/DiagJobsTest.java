package com.on.ebx.observability.diag;

import com.on.ebx.observability.collect.CollectorService;
import com.on.ebx.observability.config.ConfigService;
import com.on.ebx.observability.config.ObsConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Diagnostics in the background: the screen gets an answer at once, then polls for the result or its file. */
class DiagJobsTest {

    @TempDir
    Path home;
    DiagnosticsService diag;
    LogArchiveService logs;
    CollectorService collector;
    DiagJobs jobs;

    @BeforeEach
    void setUp() {
        ObsConfig cfg = new ObsConfig();
        cfg.setHome(home.toString());
        ConfigService config = mock(ConfigService.class);
        when(config.get()).thenReturn(cfg);
        diag = mock(DiagnosticsService.class);
        when(diag.checkReady("prod")).thenReturn("prod");
        logs = mock(LogArchiveService.class);
        collector = mock(CollectorService.class);
        jobs = new DiagJobs(diag, config, collector, logs);
    }

    @AfterEach
    void tearDown() {
        jobs.stop();
    }

    private Map<String, Object> waitDone(String kind) throws InterruptedException {
        for (int i = 0; i < 200; i++) {
            Map<String, Object> j = jobs.list("prod").stream().filter(x -> kind.equals(x.get("kind"))).findFirst().orElseThrow();
            if (!"running".equals(j.get("state"))) {
                return j;
            }
            Thread.sleep(25);
        }
        throw new AssertionError("still running");
    }

    private static List<String> entries(Path zip) throws Exception {
        List<String> out = new ArrayList<>();
        try (ZipInputStream in = new ZipInputStream(Files.newInputStream(zip))) {
            for (ZipEntry e = in.getNextEntry(); e != null; e = in.getNextEntry()) {
                out.add(e.getName());
            }
        }
        return out;
    }

    @Test
    void threeThreadDumpsAnswerAtOnceShowTheirStepThenOneZipIsReady() throws Exception {
        CountDownLatch go = new CountDownLatch(1);
        when(diag.threadDumps(eq("prod"), eq("admin"), eq(3), eq(DiagJobs.DUMP_GAP), any())).thenAnswer(a -> {
            IntConsumer done = a.getArgument(4);
            done.accept(1);
            go.await(5, TimeUnit.SECONDS);
            done.accept(2);
            done.accept(3);
            return List.of("\"main\" 1", "\"main\" 2", "\"main\" 3");
        });
        Map<String, Object> started = jobs.start("prod", "thread-dumps", "admin");
        assertThat(started).containsEntry("state", "running").containsEntry("kind", "thread-dumps");
        // one action at a time per environment
        assertThatThrownBy(() -> jobs.start("prod", "gc", "admin")).isInstanceOf(IllegalStateException.class).hasMessageContaining("thread-dumps");
        for (int i = 0; i < 100 && !Integer.valueOf(1).equals(jobs.list("prod").get(0).get("step")); i++) {
            Thread.sleep(20);
        }
        assertThat(jobs.list("prod").get(0)).containsEntry("step", 1).containsEntry("steps", 3);
        go.countDown();
        Map<String, Object> done = waitDone("thread-dumps");
        assertThat(done).containsEntry("state", "ready");
        assertThat((String) done.get("file")).startsWith("prod-threads-").endsWith(".zip");
        DiagJobs.Download d = jobs.download("prod", (String) done.get("id"));
        assertThat(entries(d.file())).containsExactly("thread-dump-1.txt", "thread-dump-2.txt", "thread-dump-3.txt");
        assertThat(d.file()).startsWith(home);
    }

    @Test
    void aClassHistogramGivesItsTopClassesAndWhatGrewSinceThePreviousOne() throws Exception {
        when(diag.classHistogram("prod", "admin")).thenReturn(
                " num     #instances         #bytes  class name (module)\n   1:   100   5000000  [B (java.base@21)\n   2:    10   1000000  com.acme.Cache\n",
                " num     #instances         #bytes  class name (module)\n   1:   100   5200000  [B (java.base@21)\n   2:    90   9000000  com.acme.Cache\n");
        jobs.start("prod", "class-histogram", "admin");
        Histogram.Summary first = (Histogram.Summary) waitDone("class-histogram").get("result");
        assertThat(first.top()).extracting(Histogram.Row::cls).containsExactly("[B", "com.acme.Cache");
        assertThat(first.previousAt()).isNull();
        jobs.start("prod", "class-histogram", "admin");
        Map<String, Object> second = waitDone("class-histogram");
        Histogram.Summary s = (Histogram.Summary) second.get("result");
        assertThat(s.top().get(0).cls()).isEqualTo("com.acme.Cache");
        // [B grew 200 KB only: noise, not shown
        assertThat(s.growth()).extracting(Histogram.Growth::cls).containsExactly("com.acme.Cache");
        assertThat(s.growth().get(0).delta()).isEqualTo(8_000_000);
        assertThat(Files.readString(jobs.download("prod", (String) second.get("id")).file(), StandardCharsets.UTF_8)).contains("com.acme.Cache");
    }

    @Test
    void aRemovedEnvironmentLosesItsLastClassHistogram() throws Exception {
        ArgumentCaptor<Consumer<String>> forget = ArgumentCaptor.captor();
        verify(collector).onForget(forget.capture());
        when(diag.classHistogram("prod", "admin")).thenReturn(" num     #instances         #bytes  class name (module)\n   1:   100   5000000  [B (java.base@21)\n");
        jobs.start("prod", "class-histogram", "admin");
        waitDone("class-histogram");

        forget.getValue().accept("prod");

        jobs.start("prod", "class-histogram", "admin");
        Histogram.Summary s = (Histogram.Summary) waitDone("class-histogram").get("result");
        assertThat(s.previousAt()).as("nothing kept from before the removal").isNull();
    }

    @Test
    void theSupportBundleHoldsTheDumpsTheFiguresAndTheLogs() throws Exception {
        when(diag.threadDumps(anyString(), anyString(), eq(3), any(), any())).thenReturn(List.of("a", "b", "c"));
        when(logs.addCriticalLogs(eq("prod"), any(), eq("logs/"), any(), any())).thenReturn("No log folder is set for this environment: no logs added.\n");
        jobs.start("prod", "support-bundle", "admin");
        Map<String, Object> done = waitDone("support-bundle");
        assertThat(done).containsEntry("state", "ready");
        assertThat(entries(jobs.download("prod", (String) done.get("id")).file()))
                .contains("threads/thread-dump-1.txt", "threads/thread-dump-3.txt", "environment.json", "README.txt");
    }

    @Test
    void aRunningSupportBundleCanBeCancelledAndKeepsNothing() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        when(diag.threadDumps(anyString(), anyString(), eq(3), any(), any())).thenAnswer(a -> {
            started.countDown();
            Thread.sleep(10_000);   // interrupted by the cancel
            return List.of("a", "b", "c");
        });
        String id = (String) jobs.start("prod", "support-bundle", "admin").get("id");
        assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
        jobs.cancel("prod", id);
        assertThat(waitDone("support-bundle")).containsEntry("state", "cancelled").doesNotContainKeys("file", "error");
        assertThatThrownBy(() -> jobs.download("prod", id)).isInstanceOf(IllegalStateException.class);
        try (var files = Files.list(home.resolve("tmp").resolve("diagnostics"))) {
            assertThat(files).isEmpty();
        } catch (java.nio.file.NoSuchFileException none) {
            // nothing was ever written
        }
    }

    @Test
    void aSmallResultIsGivenInTheStateAndHasNoFile() throws Exception {
        when(diag.gc("prod", "admin")).thenReturn(Map.of("freedMb", 12L));
        jobs.start("prod", "gc", "admin");
        Map<String, Object> done = waitDone("gc");
        assertThat(done).containsEntry("state", "ready").containsEntry("result", Map.of("freedMb", 12L)).doesNotContainKey("file");
        assertThatThrownBy(() -> jobs.download("prod", (String) done.get("id"))).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void aFailureIsKeptWithItsSentence() throws Exception {
        when(diag.classHistogram(anyString(), anyString())).thenThrow(new IllegalStateException("class histogram failed: connection refused"));
        jobs.start("prod", "class-histogram", "admin");
        assertThat(waitDone("class-histogram")).containsEntry("state", "failed").containsEntry("error", "class histogram failed: connection refused");
    }

    @Test
    void wrongRequestsAreRefusedAtOnce() {
        assertThatThrownBy(() -> jobs.start("prod", "kill-thread", "admin")).isInstanceOf(IllegalArgumentException.class);
        when(diag.checkReady("test")).thenThrow(new IllegalStateException("Memory and threads monitoring (JMX) is off for Test"));
        assertThatThrownBy(() -> jobs.start("test", "thread-analysis", "admin")).isInstanceOf(IllegalStateException.class);
        assertThat(jobs.list("test")).isEmpty();
        assertThatThrownBy(() -> jobs.download("prod", "nope")).isInstanceOf(IllegalArgumentException.class);
    }
}
