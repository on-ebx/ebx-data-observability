package com.on.ebx.observability.full;

import com.on.ebx.observability.alert.Alert;
import com.on.ebx.observability.collect.Probes;
import com.on.ebx.observability.config.ConnectionRules;
import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.config.SecretResolver;
import com.on.ebx.observability.store.ObsStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.sql.Types;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Properties;

/**
 * Full edition: copies samples, events and alerts from the local DuckDB store
 * into a database of choice (PostgreSQL, Oracle, SQL Server, Azure SQL, H2),
 * incrementally. Tables are created on first use with the configured prefix.
 */
@Component
public class ArchiveService {

    private static final Logger LOG = LoggerFactory.getLogger(ArchiveService.class);
    private static final int BATCH = 5000;

    private final ObsStore store;
    private final SecretResolver secrets;
    private volatile long lastRun;
    private volatile String lastResult = "not run yet";

    public ArchiveService(ObsStore store, SecretResolver secrets) {
        this.store = store;
        this.secrets = secrets;
    }

    public String lastResult() {
        return lastResult;
    }

    public synchronized void maybeRun(ObsConfig cfg) {
        ObsConfig.Archive a = cfg.getFull().getArchive();
        if (!a.isEnabled() || a.getUrl() == null || a.getUrl().isBlank()) {
            return;
        }
        if (System.currentTimeMillis() - lastRun < a.getInterval().toMillis()) {
            return;
        }
        lastRun = System.currentTimeMillis();
        Properties p = new Properties();
        if (a.getUser() != null) {
            p.setProperty("user", a.getUser());
        }
        String pwd = secrets.resolve(a.getPassword());
        if (pwd != null) {
            p.setProperty("password", pwd);
        }
        String prefix = a.getTablePrefix() == null ? "OBS_" : a.getTablePrefix().replaceAll("[^A-Za-z0-9_]", "");
        Probes.loadDriver(a.getUrl());
        try (Connection c = ConnectionRules.connect(a.getUrl(), p, Duration.ofSeconds(30))) {
            boolean oracle = a.getUrl().startsWith("jdbc:oracle:");
            String text = oracle ? "VARCHAR2" : "VARCHAR";
            String num = oracle ? "NUMBER(19)" : "BIGINT";
            String dbl = oracle ? "BINARY_DOUBLE" : a.getUrl().startsWith("jdbc:sqlserver:") ? "FLOAT" : "DOUBLE PRECISION";
            ensure(c, prefix + "SAMPLES", "CREATE TABLE " + prefix + "SAMPLES (TS " + num + ", INSTANCE_ID " + text + "(64), METRIC "
                    + text + "(128), SUBJECT " + text + "(512), METRIC_VALUE " + dbl + ")");
            ensure(c, prefix + "EVENTS", "CREATE TABLE " + prefix + "EVENTS (ID " + num + ", TS " + num + ", INSTANCE_ID " + text
                    + "(64), SOURCE " + text + "(256), CATEGORY " + text + "(256), LVL " + text + "(16), MESSAGE " + text
                    + "(4000), IGNORED_BY " + text + "(32))");
            ensure(c, prefix + "ALERTS", "CREATE TABLE " + prefix + "ALERTS (ID " + text + "(32), INSTANCE_ID " + text + "(64), ENVIRONMENT "
                    + text + "(32), RULE_KEY " + text + "(512), SEVERITY " + text + "(16), STATUS " + text + "(16), TITLE " + text
                    + "(1000), DETAIL " + text + "(4000), FIRST_SEEN " + num + ", LAST_SEEN " + num + ", RESOLVED_AT " + num
                    + ", OCCURRENCES " + num + ", SUPPRESSED_BY " + text + "(32))");
            c.setAutoCommit(false);
            int samples = copy(c, "samples", "INSERT INTO " + prefix + "SAMPLES VALUES (?, ?, ?, ?, ?)", maxTs(c, prefix + "SAMPLES"));
            int events = copy(c, "events", "INSERT INTO " + prefix + "EVENTS VALUES (?, ?, ?, ?, ?, ?, ?, ?)", maxTs(c, prefix + "EVENTS"));
            int alerts = copyAlerts(c, prefix);
            c.commit();
            lastResult = Instant.now() + ": archived " + samples + " samples, " + events + " events, " + alerts + " alerts";
            LOG.info(lastResult);
        } catch (Exception e) {
            lastResult = Instant.now() + ": archive failed: " + e.getMessage();
            LOG.warn(lastResult);
            store.event("service", "archive", "full", "ERROR", "Archive to " + a.getUrl() + " failed: " + e.getMessage(), null, Instant.now());
        }
    }

    private static void ensure(Connection c, String table, String ddl) throws Exception {
        DatabaseMetaData md = c.getMetaData();
        for (String name : new String[] {table, table.toLowerCase(Locale.ROOT), table.toUpperCase(Locale.ROOT)}) {
            try (ResultSet rs = md.getTables(null, null, name, new String[] {"TABLE"})) {
                if (rs.next()) {
                    return;
                }
            }
        }
        try (Statement s = c.createStatement()) {
            s.execute(ddl);
        }
    }

    private static long maxTs(Connection c, String table) throws Exception {
        try (Statement s = c.createStatement(); ResultSet rs = s.executeQuery("SELECT MAX(TS) FROM " + table)) {
            if (rs.next()) {
                long v = rs.getLong(1);
                return rs.wasNull() ? 0 : v;
            }
        }
        return 0;
    }

    private int copy(Connection c, String source, String insert, long after) throws Exception {
        List<Object[]> rows = store.rowsSince(source, after, BATCH);
        if (rows.isEmpty()) {
            return 0;
        }
        try (PreparedStatement ps = c.prepareStatement(insert)) {
            for (Object[] r : rows) {
                for (int i = 0; i < r.length; i++) {
                    Object v = r[i];
                    if (v instanceof String str && str.length() > 4000) {
                        v = str.substring(0, 4000);
                    }
                    if (v == null) {
                        ps.setNull(i + 1, Types.VARCHAR);
                    } else {
                        ps.setObject(i + 1, v);
                    }
                }
                ps.addBatch();
            }
            ps.executeBatch();
        }
        return rows.size();
    }

    private int copyAlerts(Connection c, String prefix) throws Exception {
        long after;
        try (Statement s = c.createStatement(); ResultSet rs = s.executeQuery("SELECT MAX(LAST_SEEN) FROM " + prefix + "ALERTS")) {
            after = rs.next() ? rs.getLong(1) : 0;
        }
        List<Alert> changed = store.alertsChangedSince(after);
        if (changed.isEmpty()) {
            return 0;
        }
        try (PreparedStatement del = c.prepareStatement("DELETE FROM " + prefix + "ALERTS WHERE ID = ?");
             PreparedStatement ins = c.prepareStatement("INSERT INTO " + prefix + "ALERTS VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
            for (Alert a : changed) {
                del.setString(1, a.getId());
                del.addBatch();
                ins.setString(1, a.getId());
                ins.setString(2, a.getInstance());
                ins.setString(3, a.getEnvironment());
                ins.setString(4, a.getRuleKey());
                ins.setString(5, a.getSeverity().name());
                ins.setString(6, a.getStatus().name());
                ins.setString(7, a.getTitle());
                ins.setString(8, a.getDetail() == null ? null : (a.getDetail().length() > 4000 ? a.getDetail().substring(0, 4000) : a.getDetail()));
                ins.setObject(9, ms(a.getFirstSeen()), Types.BIGINT);
                ins.setObject(10, ms(a.getLastSeen()), Types.BIGINT);
                ins.setObject(11, ms(a.getResolvedAt()), Types.BIGINT);
                ins.setLong(12, a.getOccurrences());
                ins.setString(13, a.getSuppressedBy());
                ins.addBatch();
            }
            del.executeBatch();
            ins.executeBatch();
        }
        return changed.size();
    }

    private static Long ms(Instant i) {
        return i == null ? null : i.toEpochMilli();
    }
}
