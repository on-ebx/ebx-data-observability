package com.on.ebx.observability.alert;

import com.on.ebx.observability.collect.Snapshot;
import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.harness.TestEnv;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.function.Function;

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

    /** The EBX license from kernel.log: a warning near its end, critical in its last days, expired or missing. */
    @Test
    void theEbxLicenseRaisesAWarningThenACriticalAlert() {
        Function<String, Snapshot.License> lic = st -> new Snapshot.License(st, "Trial - Evaluation only",
                "2026-12-20", "WARNING".equals(st) ? 16L : 3L, Instant.parse("2026-12-04T10:09:24Z"));
        assertThat(AlertEngine.licenseCandidates("prod", lic.apply("OK"))).isEmpty();
        assertThat(AlertEngine.licenseCandidates("prod", null)).isEmpty();
        assertThat(AlertEngine.licenseCandidates("prod", lic.apply("WARNING"))).singleElement().satisfies(c -> {
            assertThat(c.ruleKey()).isEqualTo("ebx-license");
            assertThat(c.severity()).isEqualTo(Alert.Severity.WARNING);
            assertThat(c.title()).isEqualTo("The EBX license of prod expires in 16 days");
            assertThat(c.detail()).contains("End date 2026-12-20").contains("2026-12-04");
        });
        assertThat(AlertEngine.licenseCandidates("prod", lic.apply("CRITICAL"))).singleElement()
                .satisfies(c -> assertThat(c.severity()).isEqualTo(Alert.Severity.CRITICAL));
        assertThat(AlertEngine.licenseCandidates("prod", lic.apply("EXPIRED"))).singleElement()
                .satisfies(c -> assertThat(c.title()).isEqualTo("The EBX license of prod has expired"));
        assertThat(AlertEngine.licenseCandidates("prod", lic.apply("MISSING"))).singleElement()
                .satisfies(c -> assertThat(c.severity()).isEqualTo(Alert.Severity.CRITICAL));
    }

    /**
     * A dismissed warning stays quiet while its problem lasts (not open, not counted, kept over a restart), opens again
     * when it turns critical, and is resolved when the problem clears. Critical alerts cannot be dismissed.
     */
    @Test
    void aDismissedWarningStaysQuietUntilItClearsOrTurnsCritical() {
        AlertEngine.Candidate warn = new AlertEngine.Candidate("disk-slow:repository", Alert.Severity.WARNING, "Slow disk", "Read 4 ms");
        Snapshot first = snapshot("UP");
        env.alerts.evaluate(cfg(), prod(), first, List.of(warn));
        assertThat(first.getOverall()).isEqualTo("WARNING");
        String id = env.alerts.open().get(0).getId();

        Alert d = env.alerts.dismiss(id, "alice");
        assertThat(d.getStatus()).isEqualTo(Alert.Status.DISMISSED);
        assertThat(d.getDismissedBy()).isEqualTo("alice");
        Snapshot still = snapshot("UP");
        env.alerts.evaluate(cfg(), prod(), still, List.of(warn));
        assertThat(openKeys()).isEmpty();
        assertThat(still.getOverall()).isEqualTo("OK");
        assertThat(still.getOpenWarning()).isZero();
        assertThat(env.store.alerts("DISMISSED", "prod", 10)).singleElement().satisfies(a -> {
            assertThat(a.getDismissedBy()).isEqualTo("alice");
            assertThat(a.getDismissedAt()).isNotNull();
            assertThat(a.getOccurrences()).isEqualTo(2);
        });

        // after a restart of the service it is still dismissed, and still the same alert
        AlertEngine restarted = new AlertEngine(env.store, env.ignore, env.notifier);
        Snapshot again = snapshot("UP");
        restarted.evaluate(cfg(), prod(), again, List.of(warn));
        assertThat(restarted.open()).isEmpty();
        assertThat(again.getOverall()).isEqualTo("OK");

        // opened again by hand, then dismissed again
        assertThat(restarted.reopen(id, "alice").getStatus()).isEqualTo(Alert.Status.OPEN);
        assertThat(restarted.open()).hasSize(1);
        restarted.dismiss(id, "bob");

        // the problem turns critical: open again
        AlertEngine.Candidate crit = new AlertEngine.Candidate("disk-slow:repository", Alert.Severity.CRITICAL, "Disk not answering", "-");
        Snapshot worse = snapshot("UP");
        restarted.evaluate(cfg(), prod(), worse, List.of(crit));
        assertThat(restarted.open()).singleElement().satisfies(a -> {
            assertThat(a.getId()).isEqualTo(id);
            assertThat(a.getStatus()).isEqualTo(Alert.Status.OPEN);
        });
        assertThat(worse.getOverall()).isEqualTo("CRITICAL");
        boolean refused = false;
        try {
            restarted.dismiss(id, "bob");
        } catch (IllegalStateException e) {
            refused = e.getMessage().contains("Only warnings");
        }
        assertThat(refused).isTrue();

        // dismissed and then cleared: resolved as usual, and the history keeps who dismissed it
        restarted.evaluate(cfg(), prod(), snapshot("UP"), List.of(warn));
        restarted.dismiss(id, "carol");
        restarted.evaluate(cfg(), prod(), snapshot("UP"), List.of());
        assertThat(env.store.alerts("RESOLVED", "prod", 10)).singleElement().satisfies(a -> assertThat(a.getDismissedBy()).isEqualTo("carol"));
        assertThat(env.store.alerts("DISMISSED", "prod", 10)).isEmpty();
        boolean gone = false;
        try {
            restarted.dismiss(id, "carol");
        } catch (IllegalStateException e) {
            gone = e.getMessage().contains("no longer open");
        }
        assertThat(gone).isTrue();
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
    void disksAlmostFullOrSlowRaiseAlerts() {
        ObsConfig.Thresholds th = cfg().getThresholds();
        Snapshot.Disk ok = new Snapshot.Disk("repository", "OK", 100_000L, 50_000L, 50d, 0.4d, 3d, null, true, null, 0);
        assertThat(AlertEngine.diskCandidates("prod", ok, th)).isEmpty();
        Snapshot.Disk filling = new Snapshot.Disk("repository", "OK", 100_000L, 12_000L, 88d, 0.4d, null, 500d, false, null, 0);
        assertThat(AlertEngine.diskCandidates("prod", filling, th)).singleElement().satisfies(c -> {
            assertThat(c.ruleKey()).isEqualTo("disk-full:repository");
            assertThat(c.severity()).isEqualTo(Alert.Severity.WARNING);
            assertThat(c.detail()).contains("full in about 24 h");
        });
        Snapshot.Disk full = new Snapshot.Disk("logs", "OK", 100_000L, 3_000L, 97d, 0.4d, null, null, false, null, 0);
        assertThat(AlertEngine.diskCandidates("prod", full, th)).singleElement().satisfies(c -> {
            assertThat(c.ruleKey()).isEqualTo("disk-full:logs");
            assertThat(c.severity()).isEqualTo(Alert.Severity.CRITICAL);
            assertThat(c.title()).contains("EBX log folder");
        });
        // slow two checks in a row: nothing yet; the third: a warning
        Snapshot.Disk slow2 = new Snapshot.Disk("repository", "OK", 100_000L, 50_000L, 50d, 4.2d, 25d, null, true, null, 2);
        assertThat(AlertEngine.diskCandidates("prod", slow2, th)).isEmpty();
        Snapshot.Disk slow3 = new Snapshot.Disk("repository", "OK", 100_000L, 50_000L, 50d, 4.2d, 25d, null, true, null, 3);
        assertThat(AlertEngine.diskCandidates("prod", slow3, th)).extracting(AlertEngine.Candidate::ruleKey).containsExactly("disk-slow:repository");
        assertThat(AlertEngine.diskCandidates("prod", slow3, th).get(0).detail()).contains("Read 4.2 ms, write 25 ms");
        assertThat(AlertEngine.ms(0.42)).isEqualTo("0.42 ms");
        Snapshot.Disk unreadable = new Snapshot.Disk("logs", "ERROR", null, null, null, null, null, null, false, "The folder cannot be reached from this service", 0);
        assertThat(AlertEngine.diskCandidates("prod", unreadable, th)).extracting(AlertEngine.Candidate::ruleKey).containsExactly("disk-unreadable:logs");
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
