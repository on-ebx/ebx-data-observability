package com.on.ebx.observability.collect;

import com.on.ebx.observability.config.ConnectionRules;
import com.on.ebx.observability.config.EbxPropertiesReader;
import com.on.ebx.observability.config.JndiDataSourceReader;
import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.store.ObsStore;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.sql.Connection;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;
import java.util.Arrays;

/**
 * The database connections of an EBX, per data source, looked at once a minute in both editions: what the application
 * server's pools say over JMX (in use, idle, maximum, and how each pool is set) and what the database says of each data
 * source's user (active, idle, stale, idle in a transaction; see {@link DbSessions}). The repository comes first, as EBX
 * reaches it: through the server's pool jdbc/EBX_REPOSITORY, or directly from ebx.properties. Other data sources of the
 * server are listed by JNDI name; their sessions are read when Tomcat's configuration gives their address and user.
 * Connections in use are recorded per data source for the daily peaks of the last week.
 */
@Component
public class ConnectionWatch {

    static final Duration EVERY = Duration.ofMinutes(1);
    static final Duration PEAKS_EVERY = Duration.ofMinutes(10);
    static final int PEAK_DAYS = 7;
    /** Data sources whose sessions are read, at most (one short connection each a minute). */
    static final int MAX_READ = 8;
    static final String METRIC = "db_connections_in_use";
    static final String DIRECT = "ebx.properties";

    private final Probes probes;
    private final JmxProbe jmx;
    private final ObsStore store;
    private final Map<String, Snapshot.Connections> last = new ConcurrentHashMap<>();
    private final Map<String, Long> lastAt = new ConcurrentHashMap<>();
    private final Map<String, Long> peaksAt = new ConcurrentHashMap<>();
    private final Map<String, Map<String, Peaks>> peaks = new ConcurrentHashMap<>();
    private volatile Duration every = EVERY;

    /** Daily peaks of one data source, kept between their (ten-minute) refreshes. */
    private record Peaks(List<Double> days, int withFigures, int fullMinutes) { }

    /** A data source being put together: its name, whether it is the repository, its pool and how to reach its database. */
    private static final class Entry {
        final String name;
        final boolean repository;
        Snapshot.Pool pool;
        String url;
        String user;
        String password;
        /** An address that tells the database type when the database is not read (the pool's). */
        String productUrl;

        Entry(String name, boolean repository) {
            this.name = name;
            this.repository = repository;
        }
    }

    public ConnectionWatch(Probes probes, JmxProbe jmx, ObsStore store) {
        this.probes = probes;
        this.jmx = jmx;
        this.store = store;
    }

    /** Sets how often the connections are looked at (tests: every check). */
    public void every(Duration d) {
        this.every = d;
    }

    /** How EBX reaches its repository: pool, direct or settings (null when nothing says). */
    static String mode(ObsConfig.Instance in) {
        ObsConfig.Database db = in.getDatabase();
        if (db != null && db.getUrl() != null && !db.getUrl().isBlank()) {
            return "settings";
        }
        if (in.getEbxProperties() == null || in.getEbxProperties().isBlank()) {
            return db != null && db.monitored() ? "settings" : null;
        }
        try {
            return EbxPropertiesReader.read(in.getEbxProperties()).url() != null ? "direct" : "pool";
        } catch (Exception e) {
            return "settings";
        }
    }

    /**
     * The connections of this environment, looked at most once a minute (in between, the last look). threads: the last
     * look at the threads (for those waiting for a connection); jvmUp: JMX answers (for the pools); databaseUp: the
     * repository database answers (its sessions are read only then). Null when there is nothing to show.
     */
    public Snapshot.Connections look(ObsConfig cfg, ObsConfig.Instance in, Snapshot.Threads threads, boolean jvmUp, boolean databaseUp) {
        String id = in.getId();
        long now = System.currentTimeMillis();
        Long at = lastAt.get(id);
        if (at != null && now - at < every.toMillis() && last.containsKey(id)) {
            Snapshot.Connections c = last.get(id);
            return new Snapshot.Connections(c.mode(), c.dataSources(), waiting(threads), c.poolsProblem(), c.checkedAt());
        }
        lastAt.put(id, now);
        String mode = mode(in);
        JmxProbe.PoolRead read = jvmUp ? jmx.dataSourcePools(in) : new JmxProbe.PoolRead(List.of(), null);
        List<JmxProbe.NamedPool> pools = read.pools();
        if (mode == null && pools.isEmpty()) {
            last.remove(id);
            return null;
        }
        List<Entry> entries = entries(in, mode, pools, databaseUp);
        Duration stale = cfg.thresholdsInUse().getStaleConnectionAfter();
        Map<String, Snapshot.Sessions> byKey = new HashMap<>();
        Map<String, String> firstOf = new HashMap<>();
        List<Snapshot.DataSourceUse> out = new ArrayList<>();
        boolean refreshPeaks = due(peaksAt, id, now, PEAKS_EVERY);
        Map<String, Peaks> kept = peaks.computeIfAbsent(id, k -> new ConcurrentHashMap<>());
        Map<String, double[]> daily = refreshPeaks || entries.stream().anyMatch(e -> !kept.containsKey(e.name))
                ? store.dailyPeaks(id, METRIC, PEAK_DAYS) : Map.of();
        // the databases are read one after the other, within the environment's timeout in all: the rest keep their last figures
        long budget = now + (in.getTimeout() == null ? 10_000L : in.getTimeout().toMillis());
        Snapshot.Connections before = last.get(id);
        for (Entry e : entries) {
            Snapshot.Sessions sessions = null;
            String shared = null;
            if (e.url != null) {
                String key = e.url.trim().toLowerCase(Locale.ROOT) + "|" + (e.user == null ? "" : e.user.trim().toLowerCase(Locale.ROOT));
                if (byKey.containsKey(key)) {
                    sessions = byKey.get(key);
                    shared = firstOf.get(key);
                } else if (byKey.size() < MAX_READ && System.currentTimeMillis() < budget) {
                    sessions = sessions(in, e, stale);
                    byKey.put(key, sessions);
                    firstOf.put(key, e.name);
                }
            }
            if (sessions == null && e.url != null && before != null) {
                sessions = before.dataSources().stream().filter(x -> x.name().equals(e.name)).map(Snapshot.DataSourceUse::sessions).findFirst().orElse(null);
            }
            Integer inUse = e.pool != null && e.pool.active() != null ? e.pool.active()
                    : sessions != null && "OK".equals(sessions.status()) && shared == null ? Integer.valueOf(sessions.active() + sessions.idleInTransaction()) : null;
            if (inUse != null) {
                store.sample(id, METRIC, e.name, inUse);
            }
            Peaks p = kept.get(e.name);
            if (refreshPeaks || p == null) {
                p = peaks(id, e, daily.get(e.name));
                kept.put(e.name, p);
            }
            out.add(new Snapshot.DataSourceUse(e.name, e.repository, e.pool, sessions, shared, product(e.url != null ? e.url : e.productUrl), p.days(), p.withFigures(), p.fullMinutes()));
        }
        Snapshot.Connections c = new Snapshot.Connections(mode == null ? "settings" : mode, out, waiting(threads), read.problem(), Instant.ofEpochMilli(now));
        last.put(id, c);
        return c;
    }

    /** The repository first (as EBX reaches it), then the other pools of the server. */
    private List<Entry> entries(ObsConfig.Instance in, String mode, List<JmxProbe.NamedPool> pools, boolean databaseUp) {
        Map<String, Entry> byName = new LinkedHashMap<>();
        if (mode != null) {
            Entry repo = new Entry("direct".equals(mode) ? DIRECT : "pool".equals(mode) ? JndiDataSourceReader.NAME : "Repository database", true);
            Probes.DbTarget t = probes.dbTarget(in);
            repo.productUrl = t != null && t.url() != null ? t.url() : repositoryUrl(in);
            if (databaseUp && t != null && t.problem() == null) {
                repo.url = t.url();
                repo.user = t.user();
                repo.password = t.password();
            }
            byName.put(repo.name, repo);
        }
        String folder = in.getServer() == null ? null : JndiDataSourceReader.serverFolderOfLogs(in.getServer().getLogDir());
        Map<String, JndiDataSourceReader.DataSource> defined = JndiDataSourceReader.all(folder);
        for (JmxProbe.NamedPool p : pools) {
            String name = JndiDataSourceReader.shortName(p.name());
            boolean repository = name.equals(JndiDataSourceReader.NAME) && !"direct".equals(mode);
            // the repository's pool goes with the repository, unless EBX connects directly (then it is another data source)
            Entry e = repository && !byName.isEmpty() && !"direct".equals(mode) ? byName.values().iterator().next() : byName.get(name);
            if (e == null) {
                e = new Entry(name, repository);
                JndiDataSourceReader.DataSource d = defined.get(name);
                if (d != null && ConnectionRules.jdbcProblem(d.url()) == null) {
                    e.url = d.url();
                    e.user = d.user();
                    e.password = d.password();
                }
                byName.put(name, e);
            }
            e.pool = p.pool();
            e.productUrl = p.url();
        }
        return new ArrayList<>(byName.values());
    }

    private static Snapshot.Sessions sessions(ObsConfig.Instance in, Entry e, Duration stale) {
        String problem = ConnectionRules.jdbcProblem(e.url);
        if (problem != null) {
            return Snapshot.Sessions.failed("ERROR", problem);
        }
        if (DbSessions.sql(e.url) == null) {
            return Snapshot.Sessions.failed("UNSUPPORTED", "Connections are not looked at for this database type.");
        }
        Properties p = new Properties();
        if (e.user != null) {
            p.setProperty("user", e.user);
        }
        if (e.password != null) {
            p.setProperty("password", e.password);
        }
        Probes.loadDriver(e.url);
        int timeout = (int) Math.max(1, in.getTimeout().toSeconds());
        try (Connection c = ConnectionRules.connect(e.url, p, in.getTimeout())) {
            Probes.readOnly(c);
            return DbSessions.read(c, e.url, e.user, stale, timeout);
        } catch (Exception ex) {
            return Snapshot.Sessions.failed("ERROR", ex.getClass().getSimpleName() + ": " + ex.getMessage());
        }
    }

    private Peaks peaks(String id, Entry e, double[] d) {
        List<Double> days = new ArrayList<>();
        if (d == null) {
            d = new double[PEAK_DAYS];
            Arrays.fill(d, Double.NaN);
        }
        int with = 0;
        for (double v : d) {
            days.add(Double.isNaN(v) ? null : v);
            with += Double.isNaN(v) ? 0 : 1;
        }
        int full = e.pool != null && e.pool.max() != null && e.pool.max() > 0
                ? store.minutesAtLeast(id, METRIC, e.name, Duration.ofHours(24), e.pool.max()) : 0;
        return new Peaks(days, with, full);
    }

    private static boolean due(Map<String, Long> at, String id, long now, Duration every) {
        Long t = at.get(id);
        if (t == null || now - t >= every.toMillis()) {
            at.put(id, now);
            return true;
        }
        return false;
    }

    private static int waiting(Snapshot.Threads t) {
        return t == null ? 0 : t.waitingForConnection();
    }

    /**
     * Which database the repository is, from ebx.properties, when the database itself is not checked (its check is off,
     * or not set up): ebx.persistence.url, or the factory (h2.standalone, h2.server...) when EBX uses the pool. Only to
     * tell the product (an H2 repository is a development set-up); nothing is connected to. Null when not known.
     */
    static String repositoryUrl(ObsConfig.Instance in) {
        if (in.getEbxProperties() == null || in.getEbxProperties().isBlank()) {
            return null;
        }
        try {
            EbxPropertiesReader.Repository r = EbxPropertiesReader.read(in.getEbxProperties());
            if (r.url() != null && !r.url().isBlank()) {
                return r.url();
            }
            String f = r.factory() == null ? "" : r.factory().trim().toLowerCase(Locale.ROOT);
            return f.startsWith("h2") ? "jdbc:h2:" : f.startsWith("postgresql") ? "jdbc:postgresql:" : f.startsWith("oracle") ? "jdbc:oracle:"
                    : f.startsWith("sqlserver") ? "jdbc:sqlserver:" : null;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /** postgresql, oracle, sqlserver or h2, from a JDBC address (null when unknown). */
    static String product(String url) {
        String u = url == null ? "" : url.toLowerCase(Locale.ROOT);
        for (String p : new String[] {"postgresql", "oracle", "sqlserver", "h2"}) {
            if (u.startsWith("jdbc:" + p + ":")) {
                return p;
            }
        }
        return null;
    }

    /** Forgets an environment (removed from the settings). */
    public void forget(String id) {
        last.remove(id);
        lastAt.remove(id);
        peaks.remove(id);
        peaksAt.remove(id);
    }
}
