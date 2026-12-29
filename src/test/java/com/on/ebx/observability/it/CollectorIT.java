package com.on.ebx.observability.it;

import com.on.ebx.observability.alert.Alert;
import com.on.ebx.observability.collect.CollectorService;
import com.on.ebx.observability.collect.DiskProbe;
import com.on.ebx.observability.collect.EbxKernelLog;
import com.on.ebx.observability.collect.ConnectionWatch;
import com.on.ebx.observability.collect.FileReads;
import com.on.ebx.observability.collect.HeapForecast;
import com.on.ebx.observability.collect.JmxProbe;
import com.on.ebx.observability.collect.LocalJvmLocator;
import com.on.ebx.observability.collect.LogTailer;
import com.on.ebx.observability.collect.Probes;
import com.on.ebx.observability.collect.Snapshot;
import com.on.ebx.observability.ebx.EbxClient;
import com.on.ebx.observability.full.ArchiveService;
import com.on.ebx.observability.full.DeepDatabaseProbe;
import com.on.ebx.observability.failover.FailoverService;
import com.on.ebx.observability.failover.RepositoryOwnership;
import com.on.ebx.observability.failover.StandbyClient;
import com.on.ebx.observability.full.FullEdition;
import com.on.ebx.observability.harness.FakeEbx;
import com.on.ebx.observability.harness.TestEnv;
import com.on.ebx.observability.metrics.ObsMetrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * End-to-end collection cycles against the fake EBX, without Spring:
 * Lite checks, Tomcat logs, then the Full features (deeper database
 * checks on H2, archive to H2) and failover.
 */
class CollectorIT {

    @TempDir
    Path dir;
    FakeEbx ebx;
    TestEnv env;
    CollectorService collector;
    SimpleMeterRegistry registry;

    @BeforeEach
    void setUp() throws Exception {
        ebx = new FakeEbx();
    }

    @AfterEach
    void tearDown() {
        if (env != null) {
            env.close();
        }
        ebx.close();
    }

    private void start(String extra) throws Exception {
        startAs("prod", extra);
    }

    /** the environment "prod" with another environment type (dr, uat...) */
    private void startAs(String type, String extra) throws Exception {
        env = new TestEnv(dir, TestEnv.instance("prod", type, ebx.baseUrl(), dir) + extra);
        EbxClient client = new EbxClient(env.secrets);
        Probes probes = new Probes(client, env.secrets, env.store);
        JmxProbe jmx = new JmxProbe(env.secrets, new LocalJvmLocator());
        FullEdition full = new FullEdition(new DeepDatabaseProbe(probes), new ArchiveService(env.store, env.secrets),
                env.store);
        registry = new SimpleMeterRegistry();
        collector = new CollectorService(env.config, probes, new LogTailer(), env.store, env.ignore, env.alerts,
                new ObsMetrics(registry), jmx, full, new FailoverService(env.store, env.notifier, new StandbyClient(client, env.secrets),
                        new RepositoryOwnership(probes)), new DiskProbe(env.store), new EbxKernelLog(), new HeapForecast(),
                new ConnectionWatch(probes, jmx, env.store), new FileReads());
    }

    private Snapshot prod() {
        return collector.latest("prod");
    }

    private List<String> openKeys() {
        return env.alerts.open().stream().map(Alert::getRuleKey).sorted().toList();
    }

    @Test
    void fullHealthyEnvironment() throws Exception {
        start("obs.edition=full\nobs.full.database.enabled=false\n");
        collector.runCycle();
        Snapshot s = prod();
        assertThat(s.getHealth().status()).isEqualTo("UP");
        assertThat(s.getDatabase().status()).isEqualTo("OFF");
        assertThat(s.getChecks()).singleElement().satisfies(c -> {
            assertThat(c.rows()).isEqualTo(1250L);
            assertThat(c.status()).isEqualTo("OK");
            assertThat(c.ageSeconds()).isLessThan(3600L);
        });
        assertThat(s.getOverall()).isEqualTo("OK");
        assertThat(s.getEdition()).isEqualTo("full");
        assertThat(registry.get("ebx.obs.up").tag("instance", "prod").gauge().value()).isEqualTo(1.0);
        assertThat(ebx.requests()).noneMatch(r -> r.contains("PUT") || r.contains("POST") || r.contains("DELETE"));
        // the workflow service is not monitored
        assertThat(ebx.requests()).noneMatch(r -> r.contains("/rest/workflow/"));
    }

    @Test
    void aRemovedEnvironmentIsForgottenEverywhereWithItsMetrics() throws Exception {
        start("");
        List<String> forgotten = new CopyOnWriteArrayList<>();
        collector.onForget(forgotten::add);
        collector.runCycle();
        assertThat(registry.find("ebx.obs.up").tag("instance", "prod").gauges()).hasSize(1);

        // renamed in the settings: the old id goes, with its metrics
        env.rewrite(TestEnv.instance("prod2", "prod", ebx.baseUrl(), dir));
        collector.runCycle();
        assertThat(forgotten).containsExactly("prod");
        assertThat(registry.getMeters()).noneMatch(m -> "prod".equals(m.getId().getTag("instance")));
        assertThat(registry.find("ebx.obs.up").tag("instance", "prod2").gauges()).hasSize(1);
        assertThat(collector.latest("prod")).isNull();
    }

    @Test
    void liteMonitorsPlatformOnlyNoDataChecks() throws Exception {
        start("");
        collector.runCycle();
        Snapshot s = prod();
        assertThat(s.getEdition()).isEqualTo("lite");
        assertThat(s.getChecks()).isEmpty();
        assertThat(s.getTimings()).containsKey("EBX health");
        assertThat(ebx.requests()).noneMatch(r -> r.contains("/data/v1/"));
        // Lite makes no call with the EBX user at all
        assertThat(ebx.requests()).noneMatch(r -> r.contains("/rest/workflow/"));
    }

    @Test
    void fullDetectsDownStaleAndAuthProblems() throws Exception {
        start("obs.edition=full\nobs.full.database.enabled=false\n");
        ebx.route("/ebx-dataservices/rest/data/v1/BCustomerMaster/Customer/root/Customer?", 200,
                "{\"rows\":[{\"ebx-metadata\":{\"system\":{\"update_time\":\"" + LocalDateTime.now().minusDays(3) + "\"}}}]}");
        collector.runCycle();
        assertThat(openKeys()).contains("table-stale:CustomerMaster/Customer/root/Customer");

        // EBX refuses the user: one sign-in alert (not one per table) and advice
        ebx.route("/ebx-dataservices/rest/data/v1/BCustomerMaster/Customer/root/Customer:count", 401, "{}");
        collector.runCycle();
        assertThat(openKeys()).contains("ebx-auth");
        assertThat(prod().getAdvice()).anySatisfy(a -> assertThat(a.component()).isEqualTo("signin"));

        ebx.route("/ebx-dataservices/rest/health/v1/check", 503, "");
        collector.runCycle();
        assertThat(prod().getHealth().status()).isEqualTo("DOWN");
        assertThat(openKeys()).contains("ebx-down");
        assertThat(prod().getOverall()).isEqualTo("CRITICAL");
    }

    @Test
    void ebx59And510AreCheckedThroughTheirRepositoryStateWithoutDataHealth() throws Exception {
        start("obs.edition=full\nobs.full.database.enabled=false\n");
        // EBX 5: the REST layer asks for a login before it looks at the path, and there is no health service
        ebx.route("/ebx-dataservices/rest/health/v1/check", 401, "{\"code\":401}");
        ebx.route("/ebx/?repositoryInformationRequest=state", 200, "O");
        collector.runCycle();
        Snapshot s = prod();
        assertThat(s.getHealth().status()).isEqualTo("UP");
        assertThat(s.isEbx5()).isTrue();
        // data health is not offered: no table is asked, and the dashboard says why
        assertThat(s.getChecks()).isEmpty();
        assertThat(s.getDataNote()).isEqualTo(Probes.DATA_HEALTH_EBX5);
        assertThat(s.getAdvice()).anySatisfy(a -> assertThat(a.reason()).isEqualTo(Probes.DATA_HEALTH_EBX5));
        assertThat(ebx.requests()).noneMatch(r -> r.contains("/data/v1/"));
        assertThat(ebx.requests()).noneMatch(r -> r.contains("/rest/workflow/"));
        assertThat(openKeys()).noneMatch(k -> k.startsWith("table-"));

        // the second cycle does not call the missing health service again
        int before = ebx.requests().size();
        collector.runCycle();
        assertThat(ebx.requests().subList(before, ebx.requests().size())).noneMatch(r -> r.contains("/health/"));

        // a standby that does not own the repository is down for the main environment's checks
        ebx.route("/ebx/?repositoryInformationRequest=state", 200, "S");
        collector.runCycle();
        assertThat(prod().getHealth().status()).isEqualTo("DOWN");
        assertThat(prod().getHealth().error()).contains("standby");
    }

    @Test
    void aDrEnvironmentInStandbyIsOkAndNeitherUpNorDown() throws Exception {
        startAs("dr", "obs.edition=full\nobs.full.database.enabled=false\n");
        // EBX 6 or 5 waiting in failover standby mode: the repository state says S
        ebx.route("/ebx/?repositoryInformationRequest=state", 200, "S");
        ebx.route("/ebx-dataservices/rest/health/v1/check", 503, "{}");
        collector.runCycle();
        collector.runCycle();
        Snapshot s = prod();
        assertThat(s.getHealth().status()).isEqualTo("STANDBY");
        assertThat(s.getHealth().error()).isEqualTo(Probes.DR_STANDBY);
        assertThat(s.getOverall()).isEqualTo("OK");
        assertThat(openKeys()).doesNotContain("ebx-down");
        assertThat(s.getChecks()).isEmpty();
        assertThat(s.getAdvice()).anySatisfy(a -> assertThat(a.reason()).isEqualTo(Probes.DR_STANDBY));
        // a standby serves nothing: its health, workflow and data services are not asked
        assertThat(ebx.requests()).noneMatch(r -> r.contains("/health/") || r.contains("/rest/workflow/") || r.contains("/data/v1/"));
        assertThat(registry.get("ebx.obs.up").tag("instance", "prod").gauge().value()).isEqualTo(0.0);
        assertThat(registry.get("ebx.obs.standby").tag("instance", "prod").gauge().value()).isEqualTo(1.0);

        // it takes over (state O): checked like any environment, and up
        ebx.route("/ebx/?repositoryInformationRequest=state", 200, "O");
        ebx.route("/ebx-dataservices/rest/health/v1/check", 200, "OK");
        collector.runCycle();
        assertThat(prod().getHealth().status()).isEqualTo("UP");
    }

    @Test
    void standbyOutsideADrEnvironmentIsDown() throws Exception {
        start("");
        ebx.route("/ebx/?repositoryInformationRequest=state", 200, "S");
        ebx.route("/ebx-dataservices/rest/health/v1/check", 401, "{}");
        collector.runCycle();
        assertThat(prod().getHealth().status()).isEqualTo("DOWN");
        assertThat(prod().getOverall()).isEqualTo("CRITICAL");
        assertThat(openKeys()).contains("ebx-down");
    }

    @Test
    void tomcatLogsAndHttp5xx() throws Exception {
        Path logs = Files.createDirectories(dir.resolve("tomcat-logs"));
        start("obs.instances[0].server.log-dir=" + logs.toString().replace('\\', '/') + "\n");
        collector.runCycle();
        StringBuilder access = new StringBuilder();
        for (int i = 0; i < 30; i++) {
            access.append("127.0.0.1 - - [07/Nov/2026:10:00:00 -0500] \"GET /ebx/ HTTP/1.1\" ").append(i < 10 ? 500 : 200).append(" 64\n");
        }
        Files.writeString(logs.resolve("localhost_access_log.2026-11-07.txt"), access);
        Files.writeString(logs.resolve("catalina.2026-11-07.log"),
                "07-Nov-2026 10:00:00.000 SEVERE [main] org.apache.catalina.core.StandardContext.startInternal Context failed\n");
        collector.runCycle();
        Snapshot.Tomcat t = prod().getTomcat();
        assertThat(t.enabled()).isTrue();
        assertThat(t.requests()).isEqualTo(30);
        assertThat(t.errors5xx()).isEqualTo(10);
        assertThat(t.errors()).isEqualTo(1);
        assertThat(openKeys()).contains("http-5xx");
        assertThat(env.store.searchEvents("Context failed", "prod", null, 100000, 10, true))
                .singleElement().satisfies(e -> assertThat(e.source()).isEqualTo("tomcat:catalina.log"));
    }

    @Test
    void jbossLogsAndHttp5xxFoundFromTheLogFolder() throws Exception {
        Path logs = Files.createDirectories(dir.resolve("jboss-log"));
        Files.writeString(logs.resolve("server.log"), "2026-11-12 09:00:00,000 INFO  [org.jboss.as] (main) WFLYSRV0049: starting\n");
        Files.writeString(logs.resolve("access_log.log"), "");
        start("obs.instances[0].server.log-dir=" + logs.toString().replace('\\', '/') + "\n");
        collector.runCycle();
        assertThat(prod().getAppServer()).isEqualTo("jboss");
        StringBuilder access = new StringBuilder();
        for (int i = 0; i < 20; i++) {
            access.append("127.0.0.1 - - [12/Nov/2026:10:00:00 -0500] \"GET /ebx/ HTTP/1.1\" ").append(i < 5 ? 500 : 200).append(" 64\n");
        }
        Files.writeString(logs.resolve("access_log.log"), access);
        // a rotated copy appearing later must not be read again
        Files.writeString(logs.resolve("access_log.2026-11-11.log"), access);
        Files.writeString(logs.resolve("server.log"), "2026-11-12 10:00:00,000 ERROR [io.undertow.request] (default task-1) UT005023: Exception handling request to /ebx/x\n",
                java.nio.file.StandardOpenOption.APPEND);
        collector.runCycle();
        Snapshot.Tomcat t = prod().getTomcat();
        assertThat(t.requests()).isEqualTo(20);
        assertThat(t.errors5xx()).isEqualTo(5);
        assertThat(t.errors()).isEqualTo(1);
        assertThat(openKeys()).contains("http-5xx");
        assertThat(env.store.searchEvents("UT005023", "prod", null, 100000, 10, true))
                .singleElement().satisfies(e -> assertThat(e.source()).isEqualTo("jboss:server.log"));
    }

    @Test
    void fullDeepDatabaseChecksAndArchiveOnH2() throws Exception {
        String db = "jdbc:h2:mem:obsrepo;DB_CLOSE_DELAY=-1";
        String archive = "jdbc:h2:file:" + dir.resolve("archive").toString().replace('\\', '/');
        start(String.join("\n",
                "obs.instances[0].database.enabled=true",
                "obs.instances[0].database.url=" + db,
                "obs.instances[0].database.user=sa",
                "obs.edition=full",
                "obs.full.archive.enabled=true",
                "obs.full.archive.url=" + archive,
                "obs.full.archive.user=sa", ""));
        collector.runCycle();
        Snapshot s = prod();
        assertThat(s.getDatabase().status()).isEqualTo("UP");
        assertThat(s.getDeepDatabase()).isNotNull();
        assertThat(s.getDeepDatabase().status()).isEqualTo("OK");
        assertThat(s.getDeepDatabase().connections()).isNotNull().isPositive();
        try (Connection c = DriverManager.getConnection(archive, "sa", "");
             ResultSet rs = c.createStatement().executeQuery("SELECT COUNT(*) FROM OBS_SAMPLES")) {
            rs.next();
            assertThat(rs.getLong(1)).isPositive();
        }
    }

    @Test
    void theRepositoryConnectionsAreLookedAtInLiteAndATransactionLeftOpenWarns() throws Exception {
        String db = "jdbc:h2:mem:obsconn;DB_CLOSE_DELAY=-1";
        try (Connection open = DriverManager.getConnection(db, "sa", "")) {
            open.setAutoCommit(false);
            open.createStatement().execute("CREATE TABLE IF NOT EXISTS T (I INT)");
            open.createStatement().execute("INSERT INTO T VALUES (1)");
            start(String.join("\n",
                    "obs.instances[0].database.enabled=true",
                    "obs.instances[0].database.url=" + db,
                    "obs.instances[0].database.user=sa",
                    "obs.edition=lite",
                    "obs.thresholds.idle-in-transaction-after=0s", ""));
            collector.runCycle();
            Snapshot.Connections c = prod().getConnections();
            assertThat(c).isNotNull();
            assertThat(c.mode()).isEqualTo("settings");
            assertThat(c.dataSources()).singleElement().satisfies(d -> {
                assertThat(d.repository()).isTrue();
                assertThat(d.sessions().status()).isEqualTo("OK");
                assertThat(d.sessions().idleInTransaction()).isEqualTo(1);
            });
            assertThat(openKeys()).contains("db-idle-in-transaction:Repository database");
            open.rollback();
        }
    }

    @Test
    void liteIgnoresFullSettings() throws Exception {
        start("obs.edition=lite\nobs.full.archive.enabled=true\nobs.full.archive.url=jdbc:h2:mem:never\n");
        collector.runCycle();
        assertThat(prod().getDeepDatabase()).isNull();
    }

    @Test
    void hotStandbyIsActivatedWithTheKeyAndCheckedUntilItOwnsTheRepository() throws Exception {
        try (FakeEbx standby = new FakeEbx()) {
            standby.requireLogin(false);
            standby.route("/ebx/?repositoryInformationRequest=state", 200, "S");
            standby.route("/ebx/?repositoryInformationRequest=heart_beat_count", 200, "0");
            standby.route("/ebx/?repositoryInformationRequest=info", 200, "standby on host-b, waiting for activation");
            standby.route("/ebx/?activationKeyFromStandbyMode=", 200, "");
            String db = repository("hot", null);   // nobody holds the repository: the main EBX is gone
            start(String.join("\n",
                    "obs.instances[0].standby.mode=activate",
                    "obs.instances[0].standby.url=" + standby.baseUrl() + "/ebx",
                    "obs.instances[0].standby.activation-key=" + activationKey(),
                    "obs.instances[0].standby.trigger=automatic",
                    "obs.instances[0].database.enabled=true",
                    "obs.instances[0].database.url=" + db,
                    "obs.instances[0].database.user=sa",
                    "obs.failover.after-failures=2", ""));
            ebx.route("/ebx-dataservices/rest/health/v1/check", 503, "");
            collector.runCycle();
            assertThat(standby.requests()).noneMatch(q -> q.contains("activationKeyFromStandbyMode"));
            collector.runCycle();
            assertThat(standby.requests()).contains("GET /ebx/?activationKeyFromStandbyMode=Standby2026Key");
            assertThat(env.store.searchEvents("Activation request sent", "prod", null, 1, 10, true)).hasSize(1);
            assertThat(env.store.searchEvents("waiting for activation", "prod", null, 1, 10, true)).hasSize(1);   // the standby's own info

            // the standby takes the repository (state O) and its EBX answers: the platform admins hear it is up, once
            standby.route("/ebx/?repositoryInformationRequest=state", 200, "O");
            standby.route("/ebx/?repositoryInformationRequest=heart_beat_count", 200, "3");
            collector.runCycle();
            collector.runCycle();
            assertThat(env.store.searchEvents("Failover done", "prod", null, 1, 10, true)).hasSize(1);
            assertThat(standby.requests()).contains("GET /ebx/?repositoryInformationRequest=state");
            assertThat(standby.requests().stream().filter(q -> q.contains("activationKeyFromStandbyMode")).count()).isEqualTo(1);
        }
    }

    /** An H2 repository with EBX's RRO table; holderBeats null = nobody holds the repository. */
    private static String repository(String name, Long holderBeats) throws Exception {
        String url = "jdbc:h2:mem:" + name + ";DB_CLOSE_DELAY=-1";
        try (Connection c = DriverManager.getConnection(url, "sa", "")) {
            c.createStatement().execute("CREATE TABLE IF NOT EXISTS EBX_RRO (id INT PRIMARY KEY, host_name VARCHAR(100), host_address VARCHAR(100), "
                    + "state CHAR(1), heart_beat_count BIGINT, heart_beat_interval BIGINT, heart_beat_time TIMESTAMP)");
            c.createStatement().execute("DELETE FROM EBX_RRO");
            c.createStatement().execute("INSERT INTO EBX_RRO VALUES (1, 'host-b', '10.0.0.2', 'S', 5, 1000, CURRENT_TIMESTAMP)");
            if (holderBeats != null) {
                c.createStatement().execute("INSERT INTO EBX_RRO VALUES (2, 'host-a', '10.0.0.1', 'O', " + holderBeats + ", 100, CURRENT_TIMESTAMP)");
            }
        }
        return url;
    }

    private static void beat(String url) throws Exception {
        try (Connection c = DriverManager.getConnection(url, "sa", "")) {
            c.createStatement().execute("UPDATE EBX_RRO SET heart_beat_count = heart_beat_count + 1 WHERE state = 'O'");
        }
    }

    private FakeEbx waitingStandby() throws Exception {
        FakeEbx standby = new FakeEbx();
        standby.requireLogin(false);
        standby.route("/ebx/?repositoryInformationRequest=state", 200, "S");
        standby.route("/ebx/?repositoryInformationRequest=heart_beat_count", 200, "0");
        standby.route("/ebx/?repositoryInformationRequest=info", 200, "standby on host-b");
        standby.route("/ebx/?activationKeyFromStandbyMode=", 200, "");
        return standby;
    }

    /** The standby's activation key, as a file: reference (passwords in the settings are never plain text). */
    private String activationKey() throws IOException {
        Path f = dir.resolve("activation-key.txt");
        Files.writeString(f, "Standby2026Key");
        return "file:" + f.toString().replace('\\', '/');
    }

    private String standbySettings(FakeEbx standby, String db, String trigger) throws IOException {
        return String.join("\n",
                "obs.instances[0].standby.mode=activate",
                "obs.instances[0].standby.url=" + standby.baseUrl(),
                "obs.instances[0].standby.activation-key=" + activationKey(),
                trigger == null ? "" : "obs.instances[0].standby.trigger=" + trigger,
                "obs.instances[0].database.enabled=true",
                "obs.instances[0].database.url=" + db,
                "obs.instances[0].database.user=sa",
                "obs.failover.after-failures=2", "");
    }

    @Test
    void failoverIsManualByDefault() throws Exception {
        try (FakeEbx standby = waitingStandby()) {
            start(standbySettings(standby, repository("manual", null), null));
            ebx.route("/ebx-dataservices/rest/health/v1/check", 503, "");
            for (int i = 0; i < 4; i++) {
                collector.runCycle();
            }
            assertThat(standby.requests()).noneMatch(q -> q.contains("activationKeyFromStandbyMode"));
        }
    }

    @Test
    void automaticFailoverWaitsWhileTheMainStillHoldsTheRepository() throws Exception {
        long before = FailoverService.heartbeatStoppedMs;
        FailoverService.heartbeatStoppedMs = 1500;
        try (FakeEbx standby = waitingStandby()) {
            String db = repository("held", 100L);
            start(standbySettings(standby, db, "automatic"));
            ebx.route("/ebx-dataservices/rest/health/v1/check", 503, "");   // unreachable from here, yet alive
            for (int i = 0; i < 4; i++) {
                collector.runCycle();
                beat(db);   // its heartbeat moves: it runs
                Thread.sleep(600);
            }
            assertThat(standby.requests()).noneMatch(q -> q.contains("activationKeyFromStandbyMode"));

            // its heartbeat stops: after the limit, the standby is activated
            collector.runCycle();
            Thread.sleep(1700);
            collector.runCycle();
            assertThat(standby.requests()).contains("GET /ebx/?activationKeyFromStandbyMode=Standby2026Key");
            assertThat(env.store.searchEvents("no heartbeat", "prod", null, 1, 10, true)).hasSize(1);
        } finally {
            FailoverService.heartbeatStoppedMs = before;
        }
    }

    @Test
    void automaticFailoverNeedsTheRepositoryDatabase() throws Exception {
        try (FakeEbx standby = waitingStandby()) {
            start(standbySettings(standby, "jdbc:h2:tcp://127.0.0.1:1/nothing-here", "automatic"));
            ebx.route("/ebx-dataservices/rest/health/v1/check", 503, "");
            for (int i = 0; i < 4; i++) {
                collector.runCycle();
            }
            assertThat(prod().getDatabase().status()).isEqualTo("DOWN");
            assertThat(standby.requests()).noneMatch(q -> q.contains("activationKeyFromStandbyMode"));
        }
    }
}
