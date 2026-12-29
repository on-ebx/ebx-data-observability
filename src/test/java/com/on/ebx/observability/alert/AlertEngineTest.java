package com.on.ebx.observability.alert;

import com.on.ebx.observability.collect.Snapshot;
import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.harness.TestEnv;
import com.on.ebx.observability.notify.NotificationService;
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
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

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
    void anOpenAlertSuppressedByANewRuleIsClosedInTheNotificationsToo() throws Exception {
        NotificationService notifier = mock(NotificationService.class);
        AlertEngine alerts = new AlertEngine(env.store, env.ignore, notifier);
        Snapshot s = snapshot("UP");
        s.setDatabase(new Snapshot.Database("UP", "postgresql", 2000, null));
        alerts.evaluate(cfg(), prod(), s, List.of());
        assertThat(alerts.open()).extracting(Alert::getRuleKey).contains("db-slow");

        env.rewrite(TestEnv.instance("prod", "prod", "http://127.0.0.1:1", dir) + String.join("\n",
                "obs.ignore[0].match.text=Repository database of prod is slow",
                "obs.ignore[0].source=alert:db-slow",
                "obs.ignore[0].owner=ops",
                "obs.ignore[0].reason=known storage maintenance",
                "obs.ignore[0].expires=" + LocalDate.now().plusDays(10), ""));
        alerts.evaluate(cfg(), prod(), s, List.of());

        assertThat(alerts.open()).extracting(Alert::getRuleKey).doesNotContain("db-slow");
        verify(notifier).closed(argThat(a -> "db-slow".equals(a.getRuleKey())));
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

    @Test
    void stuckRequestThreadsWarnAndBecomeCriticalWhenMany() {
        ObsConfig.Thresholds th = new ObsConfig.Thresholds();
        Snapshot.Stuck db = new Snapshot.Stuck("http-nio-8080-exec-3", "request", 900, "database", null, "com.acme.Load.run(Load.java:12)", "/ebx-ui", List.of());
        Snapshot.Stuck lock = new Snapshot.Stuck("http-nio-8080-exec-4", "request", 400, "lock", "ebx-holder-1", null, null, List.of());

        assertThat(AlertEngine.threadCandidates("prod", null, 200, th)).isEmpty();
        assertThat(AlertEngine.threadCandidates("prod", Snapshot.Threads.notChecked("readonly", null), 200, th)).isEmpty();

        List<AlertEngine.Candidate> one = AlertEngine.threadCandidates("prod",
                new Snapshot.Threads(true, null, 1, null, null, 0, List.of(db, lock), List.of(), List.of(), 0, null), 200, th);
        assertThat(one).singleElement().satisfies(c -> {
            assertThat(c.ruleKey()).isEqualTo("jvm-stuck-threads");
            assertThat(c.severity()).isEqualTo(Alert.Severity.WARNING);
            assertThat(c.title()).isEqualTo("2 request threads of EBX prod are stuck");
            assertThat(c.detail()).contains("http-nio-8080-exec-3", "15 min", "repository database", "com.acme.Load.run");
        });
        assertThat(AlertEngine.causeText(lock)).isEqualTo("waiting for a lock held by ebx-holder-1");

        // half the request threads of the server stuck: critical
        assertThat(AlertEngine.threadCandidates("prod", new Snapshot.Threads(true, null, 0, null, null, 0, List.of(db, lock), List.of(), List.of(), 0, null), 4, th)
                .get(0).severity()).isEqualTo(Alert.Severity.CRITICAL);
    }


    @Test
    void onlyStuckRequestsAlertNeverLongWorkALockPileUpOrTheMemoryForecast() {
        Snapshot s = snapshot("UP");
        s.setJvm(new Snapshot.Jvm("OK", 900d, 1000d, 60d, 60d, 50d, 1d, 10L, 200, 0, 10d, 100L, 10, 200, false, null));
        Snapshot.Stuck mame = new Snapshot.Stuck("http-nio-8080-exec-1", "expected", 3600, "database", "ebx-addon-mame", null, null, List.of());
        Snapshot.Stuck export = new Snapshot.Stuck("http-nio-8080-exec-2", "busy", 900, "sending", null, null, null, List.of());
        Snapshot.Stuck task = new Snapshot.Stuck("ebx-import-1", "ebx", 1800, "running", null, null, null, List.of());
        s.setThreads(new Snapshot.Threads(true, null, 9, "java.lang.Object@1", "ebx-import-1", 9, List.of(), List.of(mame, export), List.of(task), 0, null));
        s.setHeapForecast(new Snapshot.HeapForecast("RISING", 10.0, 1.5, 85.0, 300));
        env.alerts.evaluate(cfg(), prod(), s, List.of());
        assertThat(openKeys()).isEmpty();
        assertThat(s.getOverall()).isEqualTo("OK");
    }

    @Test
    void aConnectionIdleInATransactionForLongWarnsPerDataSource() {
        ObsConfig.Thresholds th = new ObsConfig.Thresholds();
        Snapshot.Sessions old = new Snapshot.Sessions("OK", 2, 8, 1, 1, 4000L, 1500L, "ebx-01", 50, 200, java.util.Map.of(), null);
        Snapshot.Sessions young = new Snapshot.Sessions("OK", 2, 8, 1, 1, 4000L, 300L, "ebx-01", 50, 200, java.util.Map.of(), null);
        Snapshot.Connections cs = new Snapshot.Connections("pool", List.of(
                new Snapshot.DataSourceUse("jdbc/EBX_REPOSITORY", true, null, old, null, "postgresql", List.of(), 0, 0),
                new Snapshot.DataSourceUse("jdbc/SAME", false, null, old, "jdbc/EBX_REPOSITORY", "postgresql", List.of(), 0, 0),
                new Snapshot.DataSourceUse("jdbc/STAGING", false, null, young, null, "postgresql", List.of(), 0, 0)), 0, null, null);
        assertThat(AlertEngine.idleTransactionCandidates("prod", cs, th)).singleElement().satisfies(c -> {
            assertThat(c.ruleKey()).isEqualTo("db-idle-in-transaction:jdbc/EBX_REPOSITORY");
            assertThat(c.severity()).isEqualTo(Alert.Severity.WARNING);
            assertThat(c.title()).isEqualTo("A database connection of EBX prod (jdbc/EBX_REPOSITORY) has been idle in a transaction for 25 min");
            assertThat(c.detail()).contains("from ebx-01", "holds its locks");
        });
        assertThat(AlertEngine.idleTransactionCandidates("prod", null, th)).isEmpty();
    }

    @Test
    void aPlannedStopPausesAlertsUntilEbxIsBackOrAlertsAreTurnedOn() {
        Instant later = Instant.now().plusSeconds(3600);
        env.alerts.pause("prod", "neel", "Planned stop (control plane): patch", later, true);
        Snapshot stillUp = snapshot("UP");
        env.alerts.evaluate(cfg(), prod(), stillUp, List.of());
        assertThat(env.alerts.paused("prod")).as("still answering while it stops: the pause stays").isTrue();
        Snapshot down = snapshot("UNREACHABLE");
        env.alerts.evaluate(cfg(), prod(), down, List.of());
        assertThat(down.getAlertsOff()).as("stopped on purpose: no alert").isNotNull();
        assertThat(env.alerts.open()).isEmpty();
        env.alerts.evaluate(cfg(), prod(), snapshot("UP"), List.of());
        assertThat(env.alerts.paused("prod")).as("back up: alerts apply again").isFalse();
        Snapshot downAgain = snapshot("UNREACHABLE");
        env.alerts.evaluate(cfg(), prod(), downAgain, List.of());
        assertThat(downAgain.getAlertsOff()).isNull();

        env.alerts.pause("prod", "neel", "Planned stop (control plane): patch", later, true);
        env.alerts.resume("prod");
        Snapshot afterOn = snapshot("UNREACHABLE");
        env.alerts.evaluate(cfg(), prod(), afterOn, List.of());
        assertThat(afterOn.getAlertsOff()).as("turned on by hand: the pause is over").isNull();
    }
}
