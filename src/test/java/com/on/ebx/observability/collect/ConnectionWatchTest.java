package com.on.ebx.observability.collect;

import com.on.ebx.observability.ebx.EbxClient;
import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.harness.TestEnv;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** The database connections per data source: the repository as EBX reaches it, the other pools, and what to improve. */
class ConnectionWatchTest {

    @TempDir
    Path dir;
    private TestEnv env;
    private Path tomcat;

    @BeforeEach
    void setUp() throws Exception {
        env = new TestEnv(dir, TestEnv.instance("prod", "production", "http://127.0.0.1:9", dir));
        tomcat = dir.resolve("tomcat");
        Files.createDirectories(tomcat.resolve("conf/Catalina/localhost"));
        Files.createDirectories(tomcat.resolve("logs"));
        Files.writeString(tomcat.resolve("conf/Catalina/localhost/ebx.xml"), """
                <Context>
                  <Resource name="jdbc/EBX_REPOSITORY" type="javax.sql.DataSource" url="jdbc:h2:mem:cwrepo;DB_CLOSE_DELAY=-1" username="sa"/>
                  <Resource name="jdbc/STAGING" type="javax.sql.DataSource" url="jdbc:h2:mem:cwstaging;DB_CLOSE_DELAY=-1" username="sa"/>
                  <Resource name="jdbc/SAME" type="javax.sql.DataSource" url="jdbc:h2:mem:cwrepo;DB_CLOSE_DELAY=-1" username="sa"/>
                </Context>
                """);
    }

    @AfterEach
    void tearDown() throws Exception {
        env.close();
    }

    private ObsConfig.Instance instance(String ebxProperties) throws Exception {
        Path props = dir.resolve("ebx.properties");
        Files.writeString(props, ebxProperties);
        ObsConfig.Instance in = new ObsConfig.Instance();
        in.setId("prod");
        in.setTimeout(Duration.ofSeconds(5));
        in.setEbxProperties(props.toString());
        in.getServer().setLogDir(tomcat.resolve("logs").toString());
        return in;
    }

    /** The application server's pools, as JMX would give them. */
    private ConnectionWatch watch(List<JmxProbe.NamedPool> pools) {
        JmxProbe jmx = new JmxProbe(env.secrets, new LocalJvmLocator()) {
            @Override
            public JmxProbe.PoolRead dataSourcePools(ObsConfig.Instance in) {
                return new JmxProbe.PoolRead(pools, null);
            }
        };
        ConnectionWatch w = new ConnectionWatch(new Probes(new EbxClient(env.secrets), env.secrets, env.store), jmx, env.store);
        w.every(Duration.ZERO);
        return w;
    }

    @Test
    void eachDataSourceByNameWithItsPoolAndItsSessions() throws Exception {
        ObsConfig cfg = new ObsConfig();
        ObsConfig.Instance in = instance("ebx.persistence.factory=h2.standalone\n");
        ConnectionWatch w = watch(List.of(
                new JmxProbe.NamedPool("jdbc/EBX_REPOSITORY", new Snapshot.Pool(3, 5, 40, 2, 10, -1L, false, true), null, null),
                new JmxProbe.NamedPool("jdbc/STAGING", new Snapshot.Pool(0, 2, 10, 0, 8, 30_000L, true, true), null, null),
                new JmxProbe.NamedPool("jdbc/SAME", new Snapshot.Pool(1, 1, 5, 0, 5, 30_000L, true, true), null, null)));
        try (Connection open = DriverManager.getConnection("jdbc:h2:mem:cwrepo;DB_CLOSE_DELAY=-1", "sa", "")) {
            open.setAutoCommit(false);
            open.createStatement().execute("CREATE TABLE IF NOT EXISTS T (I INT)");
            open.createStatement().execute("INSERT INTO T VALUES (1)");
            Snapshot.Connections c = w.look(cfg, in, null, true, true);
            assertThat(c.mode()).isEqualTo("pool");
            assertThat(c.dataSources()).extracting(Snapshot.DataSourceUse::name).containsExactly("jdbc/EBX_REPOSITORY", "jdbc/STAGING", "jdbc/SAME");
            Snapshot.DataSourceUse repo = c.dataSources().get(0);
            assertThat(repo.repository()).isTrue();
            assertThat(repo.pool().max()).isEqualTo(40);
            assertThat(repo.product()).isEqualTo("h2");
            assertThat(repo.sessions().status()).isEqualTo("OK");
            assertThat(repo.sessions().idleInTransaction()).isEqualTo(1);
            assertThat(c.dataSources().get(1).sessions().status()).isEqualTo("OK");
            // the same database and user as the repository: its sessions cannot be told apart
            assertThat(c.dataSources().get(2).sharedWith()).isEqualTo("jdbc/EBX_REPOSITORY");
            assertThat(repo.dailyPeaks()).hasSize(ConnectionWatch.PEAK_DAYS);
            open.rollback();

            List<Snapshot.Advice> advice = Advisor.connectionAdvice(cfg, c);
            assertThat(advice).extracting(Snapshot.Advice::reason).contains(
                    "jdbc/EBX_REPOSITORY does not test its connections before use.",
                    "Requests wait without limit when jdbc/EBX_REPOSITORY is full.");
            assertThat(advice).extracting(Snapshot.Advice::reason).noneMatch(r -> r.contains("STAGING") || r.contains("ebx.properties"));
        }
    }

    @Test
    void ebxPropertiesWithoutAPoolIsShownAndAPoolIsSuggested() throws Exception {
        ObsConfig cfg = new ObsConfig();
        ObsConfig.Instance in = instance("ebx.persistence.factory=h2.standalone\nebx.persistence.url=jdbc:h2:mem:cwdirect;DB_CLOSE_DELAY=-1\n"
                + "ebx.persistence.user=sa\nebx.persistence.password=\n");
        Snapshot.Connections c = watch(List.of()).look(cfg, in, null, true, true);
        assertThat(c.mode()).isEqualTo("direct");
        assertThat(c.dataSources()).singleElement().satisfies(d -> {
            assertThat(d.name()).isEqualTo("ebx.properties");
            assertThat(d.pool()).isNull();
            assertThat(d.sessions().status()).isEqualTo("OK");
        });
        // an H2 repository: nothing to say on a dev environment; elsewhere move to a production database (not a pool in front of H2)
        assertThat(Advisor.connectionAdvice(cfg, "dev", c)).isEmpty();
        assertThat(Advisor.connectionAdvice(cfg, "uat", c)).singleElement().satisfies(x -> {
            assertThat(x.level()).isEqualTo("INFO");
            assertThat(x.reason()).isEqualTo("The EBX repository is an H2 database: H2 is meant for development and evaluation.");
        });
        assertThat(Advisor.connectionAdvice(cfg, "prod", c)).singleElement().extracting(Snapshot.Advice::level).isEqualTo("WARNING");
        // another database without a pool: the pool is suggested
        Snapshot.Connections pg = new Snapshot.Connections("direct", List.of(new Snapshot.DataSourceUse("ebx.properties", true, null, null, null,
                "postgresql", List.of(), 0, 0)), 0, null, null);
        assertThat(Advisor.connectionAdvice(cfg, "prod", pg)).extracting(Snapshot.Advice::reason)
                .containsExactly("EBX connects to its repository from ebx.properties (ebx.persistence.url), without a connection pool of the application server.");
    }

    /** A pool in front of H2 that waits without limit: said on production only; other databases get it everywhere. */
    @Test
    void waitingWithoutLimitInFrontOfH2IsLeftOutBelowProduction() {
        ObsConfig cfg = new ObsConfig();
        Snapshot.Pool forever = new Snapshot.Pool(1, 2, 20, 0, 5, -1L, true, true);
        String reason = "Requests wait without limit when jdbc/EBX_REPOSITORY is full.";
        Snapshot.Connections h2 = new Snapshot.Connections("pool", List.of(
                new Snapshot.DataSourceUse("jdbc/EBX_REPOSITORY", true, forever, null, null, "h2", List.of(), 0, 0)), 0, null, null);
        for (String env : new String[] {"dev", "test", "uat"}) {
            assertThat(Advisor.connectionAdvice(cfg, env, h2)).as(env).extracting(Snapshot.Advice::reason).doesNotContain(reason);
        }
        assertThat(Advisor.connectionAdvice(cfg, "prod", h2)).extracting(Snapshot.Advice::reason).contains(reason);
        Snapshot.Connections pg = new Snapshot.Connections("pool", List.of(
                new Snapshot.DataSourceUse("jdbc/EBX_REPOSITORY", true, forever, null, null, "postgresql", List.of(), 0, 0)), 0, null, null);
        assertThat(Advisor.connectionAdvice(cfg, "dev", pg)).extracting(Snapshot.Advice::reason).contains(reason);
        // EBX on H2 straight from ebx.properties, with a pool of the server whose database is not known: left out below production
        Snapshot.Connections direct = new Snapshot.Connections("direct", List.of(
                new Snapshot.DataSourceUse("ebx.properties", true, null, null, null, "h2", List.of(), 0, 0),
                new Snapshot.DataSourceUse("jdbc/EBX_REPOSITORY", false, forever, null, null, null, List.of(), 0, 0)), 0, null, null);
        assertThat(Advisor.connectionAdvice(cfg, "dev", direct)).extracting(Snapshot.Advice::reason).doesNotContain(reason);
        assertThat(Advisor.connectionAdvice(cfg, "prod", direct)).extracting(Snapshot.Advice::reason).contains(reason);
    }

    @Test
    void poolsTooSmallOrTooLargeAreSuggestedFromTheirUse() {
        ObsConfig cfg = new ObsConfig();
        Snapshot.Pool pool = new Snapshot.Pool(4, 6, 100, 0, 10, 30_000L, true, true);
        List<Double> peaks = java.util.Arrays.asList(null, null, 9.0, 12.0, 8.0, 11.0, 10.0);
        Snapshot.Connections large = new Snapshot.Connections("pool", List.of(
                new Snapshot.DataSourceUse("jdbc/EBX_REPOSITORY", true, pool, null, null, "postgresql", peaks, 5, 0)), 0, null, null);
        assertThat(Advisor.connectionAdvice(cfg, large)).extracting(Snapshot.Advice::reason, Snapshot.Advice::fix).containsExactly(
                org.assertj.core.groups.Tuple.tuple("In 5 days jdbc/EBX_REPOSITORY never had more than 12 connections in use; its maximum is 100.",
                        "A maximum of about 25 is enough and frees database resources."));
        Snapshot.Connections full = new Snapshot.Connections("pool", List.of(
                new Snapshot.DataSourceUse("jdbc/EBX_REPOSITORY", true, pool, null, null, "postgresql", peaks, 5, 12)), 3, null, null);
        assertThat(Advisor.connectionAdvice(cfg, full)).extracting(Snapshot.Advice::reason).containsExactly(
                "3 threads are waiting for a database connection.", "jdbc/EBX_REPOSITORY was full for 12 minutes in the last 24 hours.");
        // too few days to judge the size
        Snapshot.Connections young = new Snapshot.Connections("pool", List.of(
                new Snapshot.DataSourceUse("jdbc/EBX_REPOSITORY", true, pool, null, null, "postgresql", peaks, 2, 0)), 0, null, null);
        assertThat(Advisor.connectionAdvice(cfg, young)).isEmpty();
    }

    /** With the database check off, the repository is still told apart from ebx.properties: its address, else its factory. */
    @Test
    void theRepositoryProductIsReadFromEbxPropertiesWhenTheDatabaseIsNotChecked() throws Exception {
        ObsConfig.Instance in = instance("ebx.persistence.factory=h2.server\nebx.persistence.url=jdbc:h2:tcp://localhost:9092/repository\n");
        in.getDatabase().setEnabled(false);
        assertThat(ConnectionWatch.product(ConnectionWatch.repositoryUrl(in))).isEqualTo("h2");
        // EBX through the pool, only the factory written
        assertThat(ConnectionWatch.product(ConnectionWatch.repositoryUrl(instance("ebx.persistence.factory=h2.standalone\n")))).isEqualTo("h2");
        assertThat(ConnectionWatch.product(ConnectionWatch.repositoryUrl(instance("ebx.persistence.factory=postgresql\n")))).isEqualTo("postgresql");
        ObsConfig.Instance none = new ObsConfig.Instance();
        assertThat(ConnectionWatch.repositoryUrl(none)).isNull();
    }
}
