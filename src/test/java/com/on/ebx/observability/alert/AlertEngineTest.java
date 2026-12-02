package com.on.ebx.observability.alert;

import com.on.ebx.observability.collect.Snapshot;
import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.harness.TestEnv;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Alert life cycle, known-issue rules and the JVM / database candidates (Lite and Full). */
class AlertEngineTest {

    @TempDir
    Path dir;
    TestEnv env;

    @BeforeEach
    void setUp() throws Exception {
        env = new TestEnv(dir, TestEnv.instance("prod", "prod", "http://127.0.0.1:1", dir));
    }

    @AfterEach
    void tearDown() {
        env.close();
    }

    private ObsConfig cfg() {
        return env.config.get();
    }

    private ObsConfig.Instance prod() {
        return cfg().findInstance("prod");
    }

    private static Snapshot snapshot(String health) {
        Snapshot s = new Snapshot();
        s.setId("prod");
        s.setEnvironment("prod");
        s.setHealth(new Snapshot.Health(health, "UP".equals(health) ? 200 : 0, 20, "UP".equals(health) ? null : "Connection refused"));
        return s;
    }

    private List<String> openKeys() {
        return env.alerts.open().stream().map(Alert::getRuleKey).sorted().toList();
    }

    @Test
    void opensDeduplicatesAndResolves() {
        Snapshot down = snapshot("UNREACHABLE");
        env.alerts.evaluate(cfg(), prod(), down, List.of());
        env.alerts.evaluate(cfg(), prod(), snapshot("UNREACHABLE"), List.of());
        assertThat(openKeys()).containsExactly("ebx-down");
        assertThat(env.alerts.open().get(0).getOccurrences()).isEqualTo(2);
        assertThat(down.getOverall()).isEqualTo("CRITICAL");

        Snapshot up = snapshot("UP");
        env.alerts.evaluate(cfg(), prod(), up, List.of());
        assertThat(openKeys()).isEmpty();
        assertThat(up.getOverall()).isEqualTo("OK");
        assertThat(env.store.alerts("RESOLVED", "prod", 10)).hasSize(1);
    }

    /** A starting EBX raises no "down" alert; one raised before the restart stays open until EBX answers. */
    @Test
    void startingIsNeitherUpNorDown() {
        Snapshot starting = snapshot("STARTING");
        env.alerts.evaluate(cfg(), prod(), starting, List.of());
        assertThat(openKeys()).isEmpty();
        assertThat(starting.getOverall()).isEqualTo("STARTING");

        env.alerts.evaluate(cfg(), prod(), snapshot("UNREACHABLE"), List.of());
        Snapshot again = snapshot("STARTING");
        env.alerts.evaluate(cfg(), prod(), again, List.of());
        assertThat(openKeys()).containsExactly("ebx-down");
        assertThat(again.getOverall()).isEqualTo("STARTING");
        assertThat(env.store.alerts("RESOLVED", "prod", 10)).isEmpty();

        env.alerts.evaluate(cfg(), prod(), snapshot("UP"), List.of());
        assertThat(openKeys()).isEmpty();
        assertThat(env.store.alerts("RESOLVED", "prod", 10)).hasSize(1);
    }

    @Test
    void anotherCriticalProblemStillShowsWhileStarting() {
        Snapshot s = snapshot("STARTING");
        s.setDatabase(new Snapshot.Database("DOWN", "postgresql", 0, "Connection refused"));
        env.alerts.evaluate(cfg(), prod(), s, List.of());
        assertThat(openKeys()).containsExactly("db-down");
        assertThat(s.getOverall()).isEqualTo("CRITICAL");
    }

    @Test
    void knownIssueRuleSuppressesAnAlert() throws Exception {
        env.rewrite(TestEnv.instance("prod", "prod", "http://127.0.0.1:1", dir) + String.join("\n",
                "obs.ignore[0].match.text=Repository database of prod is slow",
                "obs.ignore[0].source=alert:db-slow",
                "obs.ignore[0].owner=ops",
                "obs.ignore[0].reason=known storage maintenance",
                "obs.ignore[0].expires=" + LocalDate.now().plusDays(10), ""));
        Snapshot s = snapshot("UP");
        s.setDatabase(new Snapshot.Database("UP", "postgresql", 2000, null));
        env.alerts.evaluate(cfg(), prod(), s, List.of());
        assertThat(openKeys()).doesNotContain("db-slow");
    }

    @Test
    void jvmHeapGcDeadlockAndTomcatThreads() {
        Snapshot s = snapshot("UP");
        s.setJvm(new Snapshot.Jvm("OK", 3900d, 4096d, 95d, 96d, 200d, 25d, 10L, 300, 2, 50d, 1000L, 195, 200, false, null));
        env.alerts.evaluate(cfg(), prod(), s, List.of());
        assertThat(openKeys()).contains("jvm-heap", "jvm-gc", "jvm-deadlock", "tomcat-threads");
        Alert heap = env.alerts.open().stream().filter(a -> a.getRuleKey().equals("jvm-heap")).findFirst().orElseThrow();
        assertThat(heap.getSeverity()).isEqualTo(Alert.Severity.CRITICAL);
    }

    @Test
    void heapWithoutOldGenDataOnlyWarns() {
        Snapshot s = snapshot("UP");
        s.setJvm(new Snapshot.Jvm("OK", 3900d, 4096d, 97d, null, 200d, 1d, 1L, 100, 0, 5d, 1000L, null, null, false, null));
        env.alerts.evaluate(cfg(), prod(), s, List.of());
        Alert heap = env.alerts.open().stream().filter(a -> a.getRuleKey().equals("jvm-heap")).findFirst().orElseThrow();
        assertThat(heap.getSeverity()).isEqualTo(Alert.Severity.WARNING);
    }

    @Test
    void jmxErrorWarnsOnlyWhileEbxIsUp() {
        Snapshot s = snapshot("UP");
        s.setJvm(Snapshot.Jvm.error("JMX: connection refused"));
        env.alerts.evaluate(cfg(), prod(), s, List.of());
        assertThat(openKeys()).contains("jmx-unreachable");

        Snapshot down = snapshot("DOWN");
        down.setJvm(Snapshot.Jvm.error("JMX: connection refused"));
        env.alerts.evaluate(cfg(), prod(), down, List.of());
        assertThat(openKeys()).containsExactly("ebx-down");
    }

    @Test
    void fullDeepDatabaseCandidates() {
        Snapshot s = snapshot("UP");
        s.setDeepDatabase(new Snapshot.DeepDatabase("OK", "postgresql", 190, 200, 2, 1, 512d, null));
        env.alerts.evaluate(cfg(), prod(), s, List.of());
        assertThat(openKeys()).contains("db-connections", "db-long-queries", "db-blocking");
    }

    @Test
    void retiresAlertsOfRemovedEnvironments() {
        env.alerts.evaluate(cfg(), prod(), snapshot("DOWN"), List.of());
        env.alerts.retire(java.util.Set.of("dev"));
        assertThat(env.alerts.open()).isEmpty();
    }

    @Test
    void alertsSwitchedOffRaiseNothingButTheStatusStillShows() {
        env.alerts.evaluate(cfg(), prod(), snapshot("UNREACHABLE"), List.of());
        assertThat(openKeys()).containsExactly("ebx-down");

        ObsConfig.Instance in = prod();
        in.getAlerting().setEnabled(false);
        in.getAlerting().setOffBy("admin");
        Snapshot s = snapshot("UNREACHABLE");
        env.alerts.evaluate(cfg(), in, s, List.of());
        assertThat(openKeys()).isEmpty();                       // the open one is closed, nothing new opens
        assertThat(s.getOverall()).isEqualTo("CRITICAL");       // what the checks found still shows
        assertThat(s.getOpenCritical()).isEqualTo(0);
        assertThat(s.getAlertsOff().wouldCritical()).isEqualTo(1);
        assertThat(s.getAlertsOff().by()).isEqualTo("admin");

        // switched off until a time that has passed: on again by themselves
        in.getAlerting().setOffUntil(java.time.Instant.now().minusSeconds(60).toString());
        Snapshot back = snapshot("UNREACHABLE");
        env.alerts.evaluate(cfg(), in, back, List.of());
        assertThat(openKeys()).containsExactly("ebx-down");
        assertThat(back.getAlertsOff()).isNull();
        in.getAlerting().setEnabled(true);
        in.getAlerting().setOffUntil(null);
    }
}
