package com.on.ebx.observability.full;

import com.on.ebx.observability.collect.Probes;
import com.on.ebx.observability.collect.Snapshot;
import com.on.ebx.observability.config.ConnectionRules;
import com.on.ebx.observability.config.ObsConfig;
import org.springframework.stereotype.Component;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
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

    // ---------------------------------------------------------------- space the database could give back
    /** Tables with less than this to give back are left out of the list (their space still counts in the total). */
    static final double MIN_TABLE_MB = 1;

    /** Whether a table has enough space to give back to be listed: a few dead rows are normal and not worth a line. */
    static boolean worthListing(double reclaimableMb) {
        return reclaimableMb >= MIN_TABLE_MB;
    }

    /** Per database type: the top tables (name, size MB, reclaimable MB, dead rows, last cleaned) and the total. */
    record ReclaimSql(String tables, String total, boolean upperCase, String how) { }

    static final ReclaimSql PG_RECLAIM = new ReclaimSql(
            "SELECT relname, pg_total_relation_size(relid) / 1048576.0, "
                    + "pg_total_relation_size(relid) / 1048576.0 * n_dead_tup / NULLIF(n_live_tup + n_dead_tup, 0), n_dead_tup, "
                    + "to_char(GREATEST(last_vacuum, last_autovacuum), 'YYYY-MM-DD HH24:MI') "
                    + "FROM pg_stat_user_tables WHERE lower(relname) LIKE ? ESCAPE '\\' AND n_dead_tup > 0 ORDER BY 3 DESC NULLS LAST LIMIT 10",
            "SELECT COALESCE(SUM(pg_total_relation_size(relid) * n_dead_tup / NULLIF(n_live_tup + n_dead_tup, 0)), 0) / 1048576.0 "
                    + "FROM pg_stat_user_tables WHERE lower(relname) LIKE ? ESCAPE '\\'",
            false,
            "Run VACUUM (ANALYZE) on these tables, or check that autovacuum keeps up with them. The space VACUUM frees is "
                    + "reused by EBX; only VACUUM FULL gives it back to the disk, and it locks the table while it runs: plan it "
                    + "with your DBA, in a maintenance window.");
    static final ReclaimSql SQLSERVER_RECLAIM = new ReclaimSql(
            "SELECT TOP 10 t.name, SUM(a.total_pages) * 8 / 1024.0, SUM(a.total_pages - a.used_pages) * 8 / 1024.0, NULL, NULL "
                    + "FROM sys.tables t JOIN sys.indexes i ON t.object_id = i.object_id "
                    + "JOIN sys.partitions p ON i.object_id = p.object_id AND i.index_id = p.index_id "
                    + "JOIN sys.allocation_units a ON p.partition_id = a.container_id "
                    + "WHERE LOWER(t.name) LIKE ? ESCAPE '\\' GROUP BY t.name ORDER BY SUM(a.total_pages - a.used_pages) DESC",
            "SELECT (SELECT COALESCE(SUM(a.total_pages - a.used_pages), 0) * 8 / 1024.0 FROM sys.tables t "
                    + "JOIN sys.indexes i ON t.object_id = i.object_id JOIN sys.partitions p ON i.object_id = p.object_id AND i.index_id = p.index_id "
                    + "JOIN sys.allocation_units a ON p.partition_id = a.container_id WHERE LOWER(t.name) LIKE ? ESCAPE '\\') "
                    + "+ (SELECT COALESCE(SUM(CAST(size AS BIGINT) - CAST(FILEPROPERTY(name, 'SpaceUsed') AS BIGINT)), 0) * 8.0 / 1024 "
                    + "FROM sys.database_files WHERE type = 0)",
            false,
            "Rebuild the indexes of these tables (ALTER INDEX ALL ON <table> REBUILD) to compact them. Free space inside the "
                    + "data files is reused by EBX; DBCC SHRINKFILE gives it back to the disk but fragments the indexes: plan it "
                    + "with your DBA.");
    static final ReclaimSql ORACLE_RECLAIM = new ReclaimSql(
            "SELECT * FROM (SELECT t.table_name, s.bytes / 1048576, "
                    + "GREATEST(s.bytes - NVL(t.num_rows, 0) * NVL(t.avg_row_len, 0) * 1.25, 0) / 1048576, NULL, "
                    + "TO_CHAR(t.last_analyzed, 'YYYY-MM-DD HH24:MI') FROM user_tables t JOIN user_segments s "
                    + "ON s.segment_name = t.table_name AND s.segment_type = 'TABLE' "
                    + "WHERE t.table_name LIKE ? ESCAPE '\\' AND t.num_rows IS NOT NULL ORDER BY 3 DESC) WHERE ROWNUM <= 10",
            "SELECT SUM(GREATEST(s.bytes - NVL(t.num_rows, 0) * NVL(t.avg_row_len, 0) * 1.25, 0)) / 1048576 FROM user_tables t "
                    + "JOIN user_segments s ON s.segment_name = t.table_name AND s.segment_type = 'TABLE' "
                    + "WHERE t.table_name LIKE ? ESCAPE '\\' AND t.num_rows IS NOT NULL",
            true,
            "Oracle has no VACUUM: ALTER TABLE <table> ENABLE ROW MOVEMENT, then ALTER TABLE <table> SHRINK SPACE CASCADE gives "
                    + "back the space above the data (online, but heavy): plan it with your DBA. The figures come from the table "
                    + "statistics (date shown): gather them again for a fresh estimate.");

    static ReclaimSql reclaimSql(String url) {
        if (url == null) {
            return null;
        }
        if (url.startsWith("jdbc:postgresql:")) {
            return PG_RECLAIM;
        }
        if (url.startsWith("jdbc:sqlserver:")) {
            return SQLSERVER_RECLAIM;
        }
        if (url.startsWith("jdbc:oracle:")) {
            return ORACLE_RECLAIM;
        }
        return null;
    }

    /** LIKE pattern for the EBX tables: the table prefix (EBX_ by default) with _ and % taken literally. */
    static String likePrefix(String prefix, boolean upper) {
        String p = prefix == null ? "" : prefix.replace("\\", "\\\\").replace("_", "\\_").replace("%", "\\%");
        return (upper ? p.toUpperCase(Locale.ROOT) : p.toLowerCase(Locale.ROOT)) + "%";
    }

    /**
     * Space the EBX tables could give back, from the database's own statistics, with the read-only account: nothing is
     * cleaned or changed. OFF for a database type without such statistics (H2).
     */
    public Snapshot.Reclaim reclaim(ObsConfig.Instance in) {
        Probes.DbTarget t = probes.dbTarget(in);
        if (t == null) {
            return null;
        }
        if (t.problem() != null) {
            return new Snapshot.Reclaim("ERROR", t.product(), null, null, List.of(), null, t.problem());
        }
        ReclaimSql q = reclaimSql(t.url());
        if (q == null) {
            return new Snapshot.Reclaim("OFF", t.product(), null, null, List.of(), null,
                    "Not available for this database type");
        }
        Properties p = new Properties();
        if (t.user() != null) {
            p.setProperty("user", t.user());
        }
        if (t.password() != null) {
            p.setProperty("password", t.password());
        }
        String like = likePrefix(probes.repositoryTablePrefix(in), q.upperCase());
        Probes.loadDriver(t.url());
        try (Connection c = ConnectionRules.connect(t.url(), p, in.getTimeout())) {
            c.setReadOnly(true);
            List<Snapshot.ReclaimTable> tables = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement(q.tables())) {
                ps.setQueryTimeout(30);
                ps.setString(1, like);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        String name = rs.getString(1);
                        double size = rs.getDouble(2);
                        double free = rs.getDouble(3);
                        if (!worthListing(free)) {
                            continue;
                        }
                        long dead = rs.getLong(4);
                        Long deadRows = rs.wasNull() ? null : dead;
                        tables.add(new Snapshot.ReclaimTable(name, round(size), round(free), deadRows, rs.getString(5)));
                    }
                }
            }
            Double total;
            try (PreparedStatement ps = c.prepareStatement(q.total())) {
                ps.setQueryTimeout(30);
                ps.setString(1, like);
                try (ResultSet rs = ps.executeQuery()) {
                    total = rs.next() ? round(rs.getDouble(1)) : null;
                }
            }
            Dialect d = dialect(t.url());
            Double size = d == null ? null : doubleValue(c, d.sizeMb());
            return new Snapshot.Reclaim("OK", t.product(), total, size == null ? null : round(size), tables, q.how(), null);
        } catch (Exception e) {
            return new Snapshot.Reclaim("ERROR", t.product(), null, null, List.of(), null,
                    e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    private static Double round(double v) {
        return Math.round(v * 10) / 10d;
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
