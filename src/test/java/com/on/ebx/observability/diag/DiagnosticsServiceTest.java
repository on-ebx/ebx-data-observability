package com.on.ebx.observability.diag;

import com.on.ebx.observability.collect.JmxProbe;
import com.on.ebx.observability.config.ConfigService;
import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.store.ObsStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.management.ManagementFactory;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.matches;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The admin diagnostics, run against this test JVM's own JMX server (as they run against EBX's). */
class DiagnosticsServiceTest {

    ObsStore store;
    DiagnosticsService diag;

    @BeforeEach
    void setUp() throws Exception {
        ObsConfig.Instance in = new ObsConfig.Instance();
        in.setId("prod");
        in.setLabel("Production");
        in.setBaseUrl("http://ebx-prod:8080");
        ObsConfig cfg = new ObsConfig();
        cfg.setInstances(List.of(in));
        ConfigService config = mock(ConfigService.class);
        when(config.get()).thenReturn(cfg);
        JmxProbe jmx = mock(JmxProbe.class);
        when(jmx.mbeanServer(any())).thenReturn(ManagementFactory.getPlatformMBeanServer());
        store = mock(ObsStore.class);
        diag = new DiagnosticsService(config, jmx, store);
    }

    @Test
    void threadDumpListsTheThreadsLikeJstack() {
        String dump = diag.threadDump("prod", "admin");
        assertThat(dump).startsWith("Thread dump of Production").contains("\"main\"").contains("java.lang.Thread.State");
        verify(store).event(eq("prod"), eq("diagnostics"), eq("diagnostics"), eq("INFO"), matches("thread dump taken \\(\\d+ lines\\) by admin"), any(), any());
    }

    @Test
    void theFallbackThreadDumpReadsTheThreadBean() throws Exception {
        assertThat(DiagnosticsService.threadDumpFallback(ManagementFactory.getPlatformMBeanServer())).contains("\"main\"").contains("\tat ");
    }

    @Test
    void classHistogramAndGarbageCollection() {
        assertThat(diag.classHistogram("prod", "admin")).contains("num").contains("#instances");
        Map<String, Object> gc = diag.gc("prod", "admin");
        assertThat(gc).containsKeys("beforeMb", "afterMb", "freedMb", "tookMs");
    }

    @Test
    void aRecordingStartsReportsItsStateAndCanBeDiscarded() {
        Map<String, Object> started = diag.startRecording("prod", 5, "admin");   // raised to the 30 s minimum
        assertThat(started.get("state")).isEqualTo("running");
        assertThat(started.get("seconds")).isEqualTo(30);
        assertThat(diag.recordingStatus("prod").get("state")).isEqualTo("running");
        assertThatThrownBy(() -> diag.startRecording("prod", 60, "other")).hasMessageContaining("already running");
        diag.cancelRecording("prod", "admin");
        assertThat(diag.recordingStatus("prod").get("state")).isEqualTo("none");
        verify(store, atLeastOnce()).event(eq("prod"), eq("diagnostics"), eq("diagnostics"), eq("INFO"), contains("discarded"), any(), any());
    }

    @Test
    void theThreadAnalysisLooksTwiceAndIsRecordedAsAnEvent() {
        var r = diag.analyseThreads("prod", "admin", 2, java.time.Duration.ofMillis(50));
        assertThat(r.looks()).isEqualTo(2);
        assertThat(r.total()).isPositive();
        verify(store).event(eq("prod"), eq("diagnostics"), eq("diagnostics"), eq("INFO"), matches("thread analysis: \\d+ threads did not move .* by admin"), any(), any());
    }

    @Test
    void threadDumpsAreTakenApartAndCounted() {
        List<Integer> steps = new java.util.ArrayList<>();
        List<String> dumps = diag.threadDumps("prod", "admin", 2, java.time.Duration.ofMillis(20), steps::add);
        assertThat(dumps).hasSize(2);
        assertThat(dumps.get(1)).startsWith("Thread dump 2 of 2 of Production").contains("\"main\"");
        assertThat(steps).containsExactly(1, 2);
    }

    @Test
    void unknownEnvironmentsAreRefused() {
        assertThatThrownBy(() -> diag.threadDump("nowhere", "admin")).isInstanceOf(IllegalArgumentException.class);
    }
}
