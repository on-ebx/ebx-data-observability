package com.on.ebx.observability.full;

import com.on.ebx.observability.collect.Probes;
import com.on.ebx.observability.collect.Snapshot;
import com.on.ebx.observability.config.ConnectionRules;
import com.on.ebx.observability.config.ObsConfig;
import org.springframework.stereotype.Component;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.Properties;

/**
 * Full edition: deeper, read-only statistics of the EBX repository database,
 * per database type (PostgreSQL, Oracle, SQL Server / Azure SQL, H2).
 * Each statement runs on its own; one that is not permitted only leaves its value empty.
 */
@Component
public class DeepDatabaseProbe {

    /** connections, max connections, long queries (param: seconds), blocked sessions, size in MB */
    record Dialect(String connections, String maxConnections, String longQueries, String blocked, String sizeMb) { }

    static final Dialect POSTGRESQL = new Dialect(
            "SELECT COUNT(*) FROM pg_stat_activity",
            "SELECT CAST(current_setting('max_connections') AS INTEGER)",
            "SELECT COUNT(*) FROM pg_stat_activity WHERE state = 'active' AND query_start < now() - make_interval(secs => ?)",
            "SELECT COUNT(*) FROM pg_stat_activity WHERE wait_event_type = 'Lock'",
            "SELECT pg_database_size(current_database()) / 1048576.0");
    static final Dialect ORACLE = new Dialect(
            "SELECT COUNT(*) FROM v$session WHERE type = 'USER'",
            "SELECT TO_NUMBER(value) FROM v$parameter WHERE name = 'sessions'",
            "SELECT COUNT(*) FROM v$session WHERE type = 'USER' AND status = 'ACTIVE' AND last_call_et > ?",
            "SELECT COUNT(*) FROM v$session WHERE blocking_session IS NOT NULL",
            "SELECT SUM(bytes) / 1048576 FROM user_segments");
    static final Dialect SQLSERVER = new Dialect(
            "SELECT COUNT(*) FROM sys.dm_exec_sessions WHERE is_user_process = 1",
            "SELECT @@MAX_CONNECTIONS",
            "SELECT COUNT(*) FROM sys.dm_exec_requests WHERE session_id > 50 AND total_elapsed_time > ? * 1000",
            "SELECT COUNT(*) FROM sys.dm_exec_requests WHERE blocking_session_id <> 0",
            "SELECT SUM(CAST(size AS BIGINT)) * 8.0 / 1024 FROM sys.database_files");
    static final Dialect H2 = new Dialect(
            "SELECT COUNT(*) FROM INFORMATION_SCHEMA.SESSIONS",
            null,
            "SELECT COUNT(*) FROM INFORMATION_SCHEMA.SESSIONS WHERE EXECUTING_STATEMENT IS NOT NULL "
                    + "AND EXECUTING_STATEMENT_START < DATEADD('SECOND', -?, CURRENT_TIMESTAMP)",
            "SELECT COUNT(*) FROM INFORMATION_SCHEMA.SESSIONS WHERE BLOCKER_ID IS NOT NULL",
            null);

    private final Probes probes;

    public DeepDatabaseProbe(Probes probes) {
        this.probes = probes;
    }

    static Dialect dialect(String url) {
        if (url == null) {
            return null;
        }
        if (url.startsWith("jdbc:postgresql:")) {
            return POSTGRESQL;
        }
        if (url.startsWith("jdbc:oracle:")) {
            return ORACLE;
        }
        if (url.startsWith("jdbc:sqlserver:")) {
            return SQLSERVER;
        }
        if (url.startsWith("jdbc:h2:")) {
            return H2;
        }
        return null;
    }

    public Snapshot.DeepDatabase check(ObsConfig cfg, ObsConfig.Instance in) {
        Probes.DbTarget t = probes.dbTarget(in);
        if (t == null) {
            return null;
        }
        if (t.problem() != null) {
            return new Snapshot.DeepDatabase("ERROR", t.product(), null, null, null, null, null, t.problem());
        }
        Dialect d = dialect(t.url());
        if (d == null) {
            return new Snapshot.DeepDatabase("ERROR", t.product(), null, null, null, null, null, "No detailed checks for this database type");
        }
        Properties p = new Properties();
        if (t.user() != null) {
            p.setProperty("user", t.user());
        }
        if (t.password() != null) {
            p.setProperty("password", t.password());
        }
        long longSec = cfg.getFull().getDatabase().getLongQuery().getSeconds();
        Probes.loadDriver(t.url());
        try (Connection c = ConnectionRules.connect(t.url(), p, in.getTimeout())) {
            c.setReadOnly(true);
            Integer conns = intValue(c, d.connections(), null);
            Integer max = intValue(c, d.maxConnections(), null);
            Integer longQ = intValue(c, d.longQueries(), longSec);
            Integer blocked = intValue(c, d.blocked(), null);
            Double size = doubleValue(c, d.sizeMb());
            return new Snapshot.DeepDatabase("OK", t.product(), conns, max, longQ, blocked, size, null);
        } catch (Exception e) {
            return new Snapshot.DeepDatabase("ERROR", t.product(), null, null, null, null, null,
                    e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    private static Integer intValue(Connection c, String sql, Long param) {
        Double v = query(c, sql, param);
        return v == null ? null : v.intValue();
    }

    private static Double doubleValue(Connection c, String sql) {
        return query(c, sql, null);
    }

    private static Double query(Connection c, String sql, Long param) {
        if (sql == null) {
            return null;
        }
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setQueryTimeout(10);
            if (param != null) {
                ps.setLong(1, param);
            }
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    double v = rs.getDouble(1);
                    return rs.wasNull() ? null : v;
                }
            }
        } catch (Exception e) {
            // not permitted or not available on this version: leave the value empty
        }
        return null;
    }
}
