package com.on.ebx.observability.collect;

import tools.jackson.databind.JsonNode;
import com.on.ebx.observability.config.EbxPropertiesReader;
import com.on.ebx.observability.config.JndiDataSourceReader;
import com.on.ebx.observability.config.ConnectionRules;
import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.config.SecretResolver;
import com.on.ebx.observability.ebx.EbxClient;
import com.on.ebx.observability.ebx.EbxJson;
import com.on.ebx.observability.store.ObsStore;
import org.springframework.stereotype.Component;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;

/** The individual checks run against one EBX environment. All read-only. */
@Component
public class Probes {

    private static final String TECH_UPDATE_TIME = "update_time";
    private static final String TECH_SORT_PATH = "ebx-metadata/system/update_time";

    private final EbxClient ebx;
    private final SecretResolver secrets;
    private final ObsStore store;

    /** instance|subject -> last row count and when it last changed */
    private final Map<String, long[]> countHistory = new ConcurrentHashMap<>();
    /** instance|subject -> true when sorting on the technical update time was refused */
    private final Map<String, Boolean> sortRefused = new ConcurrentHashMap<>();

    public Probes(EbxClient ebx, SecretResolver secrets, ObsStore store) {
        this.ebx = ebx;
        this.secrets = secrets;
        this.store = store;
    }

    // ---------------------------------------------------------------- platform health
    /** environment id -> true when it is an EBX 5 (5.9, 5.10): it has no health service, and no data health (see below) */
    private final Map<String, Boolean> ebx5 = new ConcurrentHashMap<>();
    /** environment id -> when it last answered without a health service; asked again after {@link #SERVICE_RECHECK} */
    static final long SERVICE_RECHECK = Duration.ofHours(6).toMillis();
    private final Map<String, Long> healthServiceMissing = new ConcurrentHashMap<>();

    /** True once the environment answered like EBX 5.9 or 5.10. */
    public boolean isEbx5(String instanceId) {
        return ebx5.getOrDefault(instanceId, false);
    }

    /** True when the environment is EBX 5.9 or 5.10; asks it (one health check) when that is not known yet. */
    public boolean isEbx5(ObsConfig.Instance in) {
        if (!ebx5.containsKey(in.getId()) && !healthServiceMissing.containsKey(in.getId())) {
            health(in);
        }
        return isEbx5(in.getId());
    }

    /**
     * Data health needs REST services EBX 5.9 and 5.10 do not have (the :count operation, sorting on the technical
     * update time, listing dataspaces and datasets), so it is not offered for them.
     */
    public static final String DATA_HEALTH_EBX5 = "Data health is not supported on EBX 5.9 and 5.10: these versions lack the REST services "
            + "it needs (record counts, the last update time of a table, listing dataspaces and datasets). It works from EBX 6.";

    /**
     * EBX 6 answers its health service without a login. EBX 5.9 and 5.10 have none (their REST layer asks for a login
     * first, HTTP 401, or does not know the path, HTTP 404); they are then asked for their repository state
     * (/ebx/?repositoryInformationRequest=state, no login): O = this EBX owns its repository and serves.
     */
    public Snapshot.Health health(ObsConfig.Instance in) {
        return health(in, null);
    }

    /**
     * The same, giving up after {@code limit} (when shorter than the environment's timeout): an EBX that is starting
     * accepts the connection but answers only once deployed, so waiting the full timeout tells nothing more.
     */
    public Snapshot.Health health(ObsConfig.Instance in, Duration limit) {
        if (in.isDr()) {
            // a DR environment usually waits in standby: its repository state says so without a login, and without
            // asking a health service a standby EBX would refuse (logged on its side every check)
            Snapshot.Health st = repositoryState(in, limit);
            if (st != null && STANDBY.equals(st.status())) {
                return st;
            }
        }
        Long since = healthServiceMissing.get(in.getId());
        if (since != null && System.currentTimeMillis() - since < SERVICE_RECHECK) {
            // known EBX 5: no call to the missing health service, which EBX would log as a refused request every check
            Snapshot.Health legacy = repositoryState(in, limit);
            if (legacy != null) {
                return legacy;
            }
        }
        EbxClient.Result r = ebx.get(in, EbxClient.HEALTH, limit);
        if (!r.reachable()) {
            return new Snapshot.Health("UNREACHABLE", 0, r.millis(), r.error());
        }
        if (r.status() == 200) {
            ebx5.put(in.getId(), false);
            return new Snapshot.Health("UP", 200, r.millis(), null);
        }
        if (r.status() == 401 || r.status() == 404) {
            Snapshot.Health legacy = repositoryState(in, limit);
            if (legacy != null) {
                ebx5.put(in.getId(), true);
                healthServiceMissing.put(in.getId(), System.currentTimeMillis());
                return legacy;
            }
        }
        String why = r.status() == 503 ? "EBX reports it is not ready (HTTP 503)" : "Health check returned HTTP " + r.status();
        return new Snapshot.Health("DOWN", r.status(), r.millis(), why);
    }

    /** Health status of a DR environment waiting in failover standby mode: expected, so neither up nor down. */
    public static final String STANDBY = "STANDBY";
    /**
     * EBX does not answer yet, but its JVM started a short time ago (within obs.thresholds.startup-grace): it is
     * starting. Neither up nor down: no "down" alert and no failover, until the grace time has passed.
     */
    public static final String STARTING = "STARTING";
    public static final String DR_STANDBY = "DR environment in failover standby mode (S): ready to take over, it does not own the repository";

    /**
     * The health of an EBX from its repository state (no login): O = it owns its repository and serves; S = standby
     * (expected on a DR environment: STANDBY; elsewhere: DOWN); N = another EBX holds the repository; D = stopped.
     * Null when it does not answer the request.
     */
    Snapshot.Health repositoryState(ObsConfig.Instance in) {
        return repositoryState(in, null);
    }

    Snapshot.Health repositoryState(ObsConfig.Instance in, Duration limit) {
        EbxClient.Result r = ebx.get(in, EbxClient.REPOSITORY_STATE, limit);
        if (!r.reachable()) {
            return new Snapshot.Health("UNREACHABLE", 0, r.millis(), r.error());
        }
        String state = r.ok() && r.body() != null ? r.body().trim() : "";
        return switch (state) {
            case "O" -> new Snapshot.Health("UP", 200, r.millis(), null);
            case "S" -> in.isDr() ? new Snapshot.Health(STANDBY, 200, r.millis(), DR_STANDBY)
                    : new Snapshot.Health("DOWN", 200, r.millis(), "EBX waits in failover standby mode (S): it does not own the repository");
            case "N" -> new Snapshot.Health("DOWN", 200, r.millis(), "EBX could not take the repository: another EBX holds it (N)");
            case "D" -> new Snapshot.Health("DOWN", 200, r.millis(), "EBX is stopped (D)");
            default -> null;
        };
    }

    // ---------------------------------------------------------------- repository database
    public record DbTarget(String url, String user, String password, String product, String problem) { }

    public DbTarget dbTarget(ObsConfig.Instance in) {
        ObsConfig.Database db = in.getDatabase() == null ? new ObsConfig.Database() : in.getDatabase();
        if (!db.monitored()) {
            return null;
        }
        if (db.getUrl() != null && !db.getUrl().isBlank()) {
            return new DbTarget(db.getUrl(), db.getUser(), secrets.resolve(db.getPassword()), product(db.getUrl()), null);
        }
        if (in.getEbxProperties() != null && !in.getEbxProperties().isBlank()) {
            try {
                EbxPropertiesReader.Repository repo = EbxPropertiesReader.read(in.getEbxProperties());
                if (repo.unsupported()) {
                    return new DbTarget(null, null, null, repo.factory(), "SAP HANA is not supported");
                }
                if (repo.url() == null) {
                    // EBX then uses the JNDI datasource jdbc/EBX_REPOSITORY of the application server
                    JndiDataSourceReader.DataSource ds = JndiDataSourceReader.find(
                            JndiDataSourceReader.serverFolderOfLogs(in.getServer() == null ? null : in.getServer().getLogDir()));
                    if (ds != null) {
                        return new DbTarget(ds.url(), ds.user(), ds.password(), product(ds.url()), null);
                    }
                    return new DbTarget(null, null, null, repo.factory(), "ebx.persistence.url is not set in " + in.getEbxProperties()
                            + ", and the JNDI datasource " + JndiDataSourceReader.NAME + " was not found in the server's context.xml or server.xml: "
                            + "give the database JDBC URL, user and password for this environment.");
                }
                return new DbTarget(repo.url(), repo.user(), repo.password(), repo.factory(), null);
            } catch (Exception e) {
                return new DbTarget(null, null, null, null, "Cannot read " + in.getEbxProperties() + ": " + e.getMessage());
            }
        }
        return null;
    }

    /**
     * Table prefix of an environment's EBX repository (ebx.persistence.table.prefix): from its ebx.properties when
     * that is set, else obs.instances[n].database.table-prefix, else EBX's default EBX_. An empty prefix is valid.
     */
    public String repositoryTablePrefix(ObsConfig.Instance in) {
        if (in.getEbxProperties() != null && !in.getEbxProperties().isBlank()) {
            try {
                String p = EbxPropertiesReader.read(in.getEbxProperties()).tablePrefix();
                if (p != null) {
                    return p;
                }
            } catch (Exception e) {
                // falls back to the setting or the default
            }
        }
        ObsConfig.Database db = in.getDatabase();
        if (db != null && db.getTablePrefix() != null) {
            return db.getTablePrefix().trim();
        }
        return "EBX_";
    }

    public Snapshot.Database database(ObsConfig.Instance in) {
        DbTarget t = dbTarget(in);
        if (t == null) {
            return new Snapshot.Database("OFF", null, 0, null);
        }
        if (t.problem() != null) {
            return new Snapshot.Database("ERROR", t.product(), 0, t.problem());
        }
        String refused = ConnectionRules.jdbcProblem(t.url());
        if (refused != null) {
            return new Snapshot.Database("ERROR", t.product(), 0, refused);
        }
        long t0 = System.nanoTime();
        Properties p = new Properties();
        if (t.user() != null) {
            p.setProperty("user", t.user());
        }
        if (t.password() != null) {
            p.setProperty("password", t.password());
        }
        loadDriver(t.url());
        try (Connection c = ConnectionRules.connect(t.url(), p, in.getTimeout()); Statement s = readOnly(c).createStatement()) {
            s.setQueryTimeout((int) Math.max(1, in.getTimeout().getSeconds()));
            try (ResultSet rs = s.executeQuery(EbxPropertiesReader.validationQuery(t.url()))) {
                rs.next();
            }
            return new Snapshot.Database("UP", t.product(), (System.nanoTime() - t0) / 1_000_000, null);
        } catch (Exception e) {
            return new Snapshot.Database("DOWN", t.product(), (System.nanoTime() - t0) / 1_000_000,
                    e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    /** The check only reads: the connection is read-only (where the driver supports it). */
    static Connection readOnly(Connection c) {
        try {
            c.setReadOnly(true);
        } catch (Exception e) {
            // drivers without read-only mode: the check runs SELECT 1 only
        }
        return c;
    }

    /** Registers the JDBC driver explicitly; ServiceLoader discovery is unreliable inside an executable jar. */
    public static void loadDriver(String url) {
        String cls = null;
        if (url.startsWith("jdbc:postgresql:")) {
            cls = "org.postgresql.Driver";
        } else if (url.startsWith("jdbc:oracle:")) {
            cls = "oracle.jdbc.OracleDriver";
        } else if (url.startsWith("jdbc:sqlserver:")) {
            cls = "com.microsoft.sqlserver.jdbc.SQLServerDriver";
        } else if (url.startsWith("jdbc:h2:")) {
            cls = "org.h2.Driver";
        }
        if (cls != null) {
            try {
                Class.forName(cls);
            } catch (ClassNotFoundException e) {
                // reported by the connection attempt that follows
            }
        }
    }

    static String product(String url) {
        if (url == null) {
            return null;
        }
        if (url.startsWith("jdbc:postgresql:")) {
            return "postgresql";
        }
        if (url.startsWith("jdbc:oracle:")) {
            return "oracle";
        }
        if (url.startsWith("jdbc:sqlserver:")) {
            return url.contains("database.windows.net") ? "azure.sql" : "sqlserver";
        }
        if (url.startsWith("jdbc:h2:")) {
            return "h2";
        }
        return "jdbc";
    }

    // ---------------------------------------------------------------- sign-in (Test button only)
    /** Forgets an environment removed from the settings. */
    public void forget(String instanceId) {
        ebx5.remove(instanceId);
        healthServiceMissing.remove(instanceId);
        String prefix = instanceId + "|";
        countHistory.keySet().removeIf(k -> k.startsWith(prefix));
        sortRefused.keySet().removeIf(k -> k.startsWith(prefix));
    }

    /** Number of environments and tables something is kept for (tests). */
    int kept() {
        return ebx5.size() + healthServiceMissing.size() + countHistory.size() + sortRefused.size();
    }

    /** Called when EBX comes back after being down: it may have been upgraded meanwhile. */
    public void forgetServiceAnswers(String instanceId) {
        healthServiceMissing.remove(instanceId);
    }

    /**
     * Whether EBX accepts the EBX user, for the Test button of the environment wizard only (never on a schedule):
     * one read of the dataspace list of the data service (2 rows: EBX answers HTTP 400 to a page size below 2), which data health uses too. OFF without a user.
     */
    public Snapshot.SignIn signIn(ObsConfig.Instance in) {
        if (in.getUser() == null || in.getUser().isBlank()) {
            return new Snapshot.SignIn("OFF", 0, "No EBX user given");
        }
        EbxClient.Result r = ebx.get(in, EbxClient.DATA + "?pageSize=2", true);   // EBX refuses a page size below 2 (HTTP 400)
        if (!r.reachable()) {
            return new Snapshot.SignIn("ERROR", r.millis(), r.error());
        }
        if (r.status() == 401 || r.status() == 403) {
            return new Snapshot.SignIn("AUTH", r.millis(), "EBX refused the user (HTTP " + r.status() + ")");
        }
        if (!r.ok()) {
            return new Snapshot.SignIn("ERROR", r.millis(), "The data service answered HTTP " + r.status());
        }
        return new Snapshot.SignIn("OK", r.millis(), null);
    }

    /** A data health check that EBX refused for the EBX user (HTTP 401 or 403). */
    public static boolean refused(Snapshot.TableCheck t) {
        return t != null && "ERROR".equals(t.status()) && t.error() != null && t.error().matches("HTTP 40[13]\\b.*");
    }

    // ---------------------------------------------------------------- business-critical tables
    public Snapshot.TableCheck table(ObsConfig.Instance in, ObsConfig.Check c) {
        String subject = c.subject();
        String base = EbxClient.tablePath(c.getDataspace(), c.getDataset(), c.getTable());
        Long limitSec = c.getFreshness() == null ? null : c.getFreshness().getSeconds();

        EbxClient.Result cnt = ebx.get(in, base + ":count", true);
        Long rows = cnt.ok() ? EbxJson.parseCount(cnt.body()) : null;
        if (!cnt.ok()) {
            String err = cnt.error() != null ? cnt.error() : "HTTP " + cnt.status() + describeError(cnt.body());
            return new Snapshot.TableCheck(subject, c.getDataspace(), c.getDataset(), c.getTable(), null, null, false, limitSec, null, "ERROR", err, c.displayName());
        }

        String key = in.getId() + "|" + subject;
        Instant now = Instant.now();
        if (rows != null) {
            long[] h = countHistory.get(key);
            if (h == null || h[0] != rows) {
                countHistory.put(key, new long[] {rows, h == null ? 0 : now.toEpochMilli()});
            }
        }

        Long age = null;
        boolean approx = false;
        if (c.getFreshness() != null) {
            ZoneId zone = in.getTimezone() != null ? ZoneId.of(in.getTimezone()) : ZoneId.systemDefault();
            Instant latest;
            if (c.getDateField() != null && !c.getDateField().isBlank()) {
                String field = c.getDateField().replaceFirst("^\\./", "");
                EbxClient.Result r = ebx.get(in, base + "?pageSize=5&sort=" + EbxClient.enc(field + ":desc"), true);
                String leaf = field.contains("/") ? field.substring(field.lastIndexOf('/') + 1) : field;
                latest = r.ok() ? EbxJson.maxTimestamp(EbxJson.parse(r.body()), leaf, zone) : null;
            } else {
                latest = null;
                if (!sortRefused.getOrDefault(key, false)) {
                    EbxClient.Result r = ebx.get(in, base + "?pageSize=5&includeMetadata=system&sort=" + EbxClient.enc(TECH_SORT_PATH + ":desc"), true);
                    if (r.ok()) {
                        latest = EbxJson.maxTimestamp(EbxJson.parse(r.body()), TECH_UPDATE_TIME, zone);
                    } else if (r.status() >= 400 && r.status() < 500) {
                        sortRefused.put(key, true);
                    }
                }
                if (latest == null) {
                    approx = true;
                    EbxClient.Result r = ebx.get(in, base + "?pageSize=200&includeMetadata=system", true);
                    latest = r.ok() ? EbxJson.maxTimestamp(EbxJson.parse(r.body()), TECH_UPDATE_TIME, zone) : null;
                }
            }
            long[] h = countHistory.get(key);
            if (h != null && h[1] > 0) {
                Instant changed = Instant.ofEpochMilli(h[1]);
                if (latest == null || changed.isAfter(latest)) {
                    latest = changed;
                }
            }
            if (latest != null) {
                age = Math.max(0, Duration.between(latest, now).getSeconds());
            }
        }

        Double baseline = null;
        if (c.getVolumeDeviation() != null) {
            baseline = store.average(in.getId(), "table_rows", subject, Duration.ofHours(24), 10);
        }
        if (rows != null) {
            store.sample(in.getId(), "table_rows", subject, rows);
        }
        if (age != null) {
            store.sample(in.getId(), "table_age_seconds", subject, age);
        }

        String status = "OK";
        String error = null;
        if (rows == null) {
            status = "ERROR";
            error = "Unexpected count response";
        } else if (c.getMinRows() != null && rows < c.getMinRows()) {
            status = "LOW";
        } else if (c.getMaxRows() != null && rows > c.getMaxRows()) {
            status = "HIGH";
        } else if (baseline != null && baseline > 0 && Math.abs(rows - baseline) / baseline > c.getVolumeDeviation()) {
            status = "DEVIATION";
        }
        if ("OK".equals(status) && limitSec != null) {
            if (age == null) {
                status = "UNKNOWN_AGE";
            } else if (age > limitSec) {
                status = "STALE";
            }
        }
        return new Snapshot.TableCheck(subject, c.getDataspace(), c.getDataset(), c.getTable(), rows, age, approx, limitSec, baseline, status, error, c.displayName());
    }

    private static String describeError(String body) {
        JsonNode n = EbxJson.parse(body);
        if (n == null) {
            return "";
        }
        String msg = n.path("message").asString(n.path("userMessage").asString(""));
        return msg.isBlank() ? "" : ": " + msg;
    }
}
