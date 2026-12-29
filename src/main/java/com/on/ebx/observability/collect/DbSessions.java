package com.on.ebx.observability.collect;

import com.on.ebx.observability.config.ConnectionRules;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * The sessions one database user holds in its database, as the database itself lists them: running a statement, idle,
 * idle for long (stale) or idle in an open transaction. One read-only query (plus the database's totals), in the
 * database's own session list: pg_stat_activity, v$session, sys.dm_exec_sessions or H2's INFORMATION_SCHEMA.SESSIONS.
 * This service's own sessions are left out (it names them {@value ConnectionRules#APPLICATION_NAME}). Statement text is
 * never read: it may hold values people typed.
 */
public final class DbSessions {

    /** One session: active (running), idle or tx (idle in a transaction); for how long, since when, from where. */
    record Row(String kind, Long idleSeconds, Long transactionSeconds, String host) { }

    /** The queries of one database type: the user's sessions (parameter: the user), all sessions, and the limit. */
    record Sql(String sessions, String total, String max, boolean upperUser) { }

    static final Sql POSTGRESQL = new Sql(
            "SELECT CASE WHEN state = 'active' THEN 'active' WHEN state LIKE 'idle in transaction%' THEN 'tx' WHEN state = 'idle' THEN 'idle' "
                    + "WHEN state IS NULL THEN 'hidden' ELSE 'other' END, CAST(EXTRACT(EPOCH FROM (now() - state_change)) AS BIGINT), "
                    + "CAST(EXTRACT(EPOCH FROM (now() - xact_start)) AS BIGINT), COALESCE(client_hostname, host(client_addr)) "
                    + "FROM pg_stat_activity WHERE usename = ? AND datname = current_database() AND pid <> pg_backend_pid() "
                    + "AND COALESCE(application_name, '') <> '" + ConnectionRules.APPLICATION_NAME + "'",
            "SELECT COUNT(*) FROM pg_stat_activity WHERE backend_type = 'client backend'",
            "SELECT CAST(current_setting('max_connections') AS INTEGER)", false);
    static final Sql ORACLE = new Sql(
            "SELECT CASE WHEN s.status = 'ACTIVE' THEN 'active' WHEN s.taddr IS NOT NULL THEN 'tx' ELSE 'idle' END, s.last_call_et, "
                    + "CASE WHEN t.start_date IS NULL THEN NULL ELSE ROUND((SYSDATE - t.start_date) * 86400) END, s.machine "
                    + "FROM v$session s LEFT JOIN v$transaction t ON t.addr = s.taddr WHERE s.username = ? AND s.type = 'USER' "
                    + "AND s.sid <> TO_NUMBER(SYS_CONTEXT('USERENV', 'SID')) AND NVL(s.program, ' ') <> '" + ConnectionRules.APPLICATION_NAME + "'",
            "SELECT COUNT(*) FROM v$session WHERE type = 'USER'",
            "SELECT TO_NUMBER(value) FROM v$parameter WHERE name = 'sessions'", true);
    static final Sql SQLSERVER = new Sql(
            "SELECT CASE WHEN s.status IN ('running', 'runnable', 'suspended') THEN 'active' WHEN s.open_transaction_count > 0 THEN 'tx' ELSE 'idle' END, "
                    + "DATEDIFF(SECOND, s.last_request_end_time, SYSDATETIME()), "
                    + "CASE WHEN s.open_transaction_count > 0 THEN DATEDIFF(SECOND, s.last_request_start_time, SYSDATETIME()) END, s.host_name "
                    + "FROM sys.dm_exec_sessions s WHERE s.is_user_process = 1 AND s.login_name = ? AND s.database_id = DB_ID() "
                    + "AND s.session_id <> @@SPID AND ISNULL(s.program_name, '') <> '" + ConnectionRules.APPLICATION_NAME + "'",
            "SELECT COUNT(*) FROM sys.dm_exec_sessions WHERE is_user_process = 1",
            "SELECT @@MAX_CONNECTIONS", false);
    static final Sql H2 = new Sql(
            "SELECT CASE WHEN SESSION_STATE = 'RUNNING' THEN 'active' WHEN CONTAINS_UNCOMMITTED THEN 'tx' ELSE 'idle' END, "
                    + "DATEDIFF('SECOND', SLEEP_SINCE, CURRENT_TIMESTAMP), "
                    + "CASE WHEN CONTAINS_UNCOMMITTED THEN DATEDIFF('SECOND', SLEEP_SINCE, CURRENT_TIMESTAMP) END, CLIENT_ADDR "
                    + "FROM INFORMATION_SCHEMA.SESSIONS WHERE USER_NAME = ? AND SESSION_ID <> SESSION_ID()",
            "SELECT COUNT(*) FROM INFORMATION_SCHEMA.SESSIONS", null, true);

    private DbSessions() { }

    /** The queries for a JDBC address, or null for a database type without them. */
    static Sql sql(String url) {
        String u = url == null ? "" : url.toLowerCase(Locale.ROOT);
        if (u.startsWith("jdbc:postgresql:")) {
            return POSTGRESQL;
        }
        if (u.startsWith("jdbc:oracle:")) {
            return ORACLE;
        }
        if (u.startsWith("jdbc:sqlserver:")) {
            return SQLSERVER;
        }
        if (u.startsWith("jdbc:h2:")) {
            return H2;
        }
        return null;
    }

    /** The sessions of user in the database of this connection (read only; each query within timeout seconds). */
    public static Snapshot.Sessions read(Connection c, String url, String user, Duration staleAfter, int timeoutSeconds) {
        Sql q = sql(url);
        if (q == null) {
            return Snapshot.Sessions.failed("UNSUPPORTED", "Connections are not looked at for this database type.");
        }
        if (user == null || user.isBlank()) {
            return Snapshot.Sessions.failed("ERROR", "The database user of this data source is not known.");
        }
        List<Row> rows = new ArrayList<>();
        boolean hidden = false;
        try (PreparedStatement ps = c.prepareStatement(q.sessions())) {
            ps.setQueryTimeout(timeoutSeconds);
            ps.setString(1, q.upperUser() ? user.trim().toUpperCase(Locale.ROOT) : user.trim());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String kind = rs.getString(1);
                    if ("hidden".equals(kind)) {
                        hidden = true;
                    }
                    rows.add(new Row(kind, longOrNull(rs, 2), longOrNull(rs, 3), rs.getString(4)));
                }
            }
        } catch (SQLException e) {
            return Snapshot.Sessions.failed("NOT_CHECKED", notAllowed(url, e));
        }
        if (hidden) {
            return Snapshot.Sessions.failed("NOT_CHECKED", grant(url));
        }
        return classify(rows, count(c, q.total(), timeoutSeconds), count(c, q.max(), timeoutSeconds), staleAfter);
    }

    /**
     * The client machine of a session: some databases (H2) give its address with the port of the connection
     * ({@code 127.0.0.1:51604}, {@code [::1]:51604}), which would count every connection as a machine of its own.
     */
    static String machine(String host) {
        if (host == null || host.isBlank()) {
            return "?";
        }
        String h = host.trim();
        if (h.startsWith("[")) {
            int end = h.indexOf(']');
            return end > 1 ? h.substring(1, end) : h;
        }
        int colon = h.indexOf(':');
        boolean port = colon > 0 && colon == h.lastIndexOf(':') && colon < h.length() - 1
                && h.substring(colon + 1).chars().allMatch(Character::isDigit);
        return port ? h.substring(0, colon) : h;
    }

    /** Counts and ages from the session rows; see {@link Snapshot.Sessions}. */
    static Snapshot.Sessions classify(List<Row> rows, Integer total, Integer max, Duration staleAfter) {
        int active = 0;
        int idle = 0;
        int stale = 0;
        int tx = 0;
        Long oldestIdle = null;
        Long oldestTx = null;
        String txHost = null;
        Map<String, Integer> hosts = new TreeMap<>();
        long staleSec = staleAfter == null ? Long.MAX_VALUE : staleAfter.toSeconds();
        for (Row r : rows) {
            hosts.merge(machine(r.host()), 1, Integer::sum);
            switch (r.kind()) {
                case "active" -> active++;
                case "tx" -> {
                    tx++;
                    // the transaction's age when known, else how long the session has waited
                    Long age = r.transactionSeconds() != null ? r.transactionSeconds() : r.idleSeconds();
                    if (age != null && (oldestTx == null || age > oldestTx)) {
                        oldestTx = age;
                        txHost = machine(r.host());
                    }
                }
                case "idle" -> {
                    idle++;
                    if (r.idleSeconds() != null) {
                        if (r.idleSeconds() >= staleSec) {
                            stale++;
                        }
                        oldestIdle = oldestIdle == null ? r.idleSeconds() : Math.max(oldestIdle, r.idleSeconds());
                    }
                }
                default -> { }
            }
        }
        return new Snapshot.Sessions("OK", active, idle, stale, tx, oldestIdle, oldestTx, txHost, total, max,
                hosts.size() > 1 ? hosts : Map.of(), null);
    }

    /** What to grant so the user may see the other sessions. */
    static String grant(String url) {
        String u = url == null ? "" : url.toLowerCase(Locale.ROOT);
        if (u.startsWith("jdbc:postgresql:")) {
            return "The database user cannot see the other sessions: grant it pg_read_all_stats, or use EBX's own database user.";
        }
        if (u.startsWith("jdbc:oracle:")) {
            return "The database user cannot read v$session: grant it SELECT_CATALOG_ROLE, or use EBX's own database user with that role.";
        }
        if (u.startsWith("jdbc:sqlserver:")) {
            return "The database user cannot see the other sessions: grant it VIEW SERVER STATE.";
        }
        return "The database user cannot see the other sessions.";
    }

    private static String notAllowed(String url, SQLException e) {
        String m = e.getMessage() == null ? "" : e.getMessage().toLowerCase(Locale.ROOT);
        if (m.contains("permission") || m.contains("privilege") || m.contains("denied") || m.contains("ora-00942") || m.contains("not authorized")) {
            return grant(url);
        }
        return "The session list could not be read: " + e.getMessage();
    }

    private static Integer count(Connection c, String sql, int timeoutSeconds) {
        if (sql == null) {
            return null;
        }
        try (Statement s = c.createStatement()) {
            s.setQueryTimeout(timeoutSeconds);
            try (ResultSet rs = s.executeQuery(sql)) {
                return rs.next() ? rs.getInt(1) : null;
            }
        } catch (SQLException e) {
            return null;
        }
    }

    private static Long longOrNull(ResultSet rs, int i) throws SQLException {
        long v = rs.getLong(i);
        return rs.wasNull() ? null : Math.max(0, v);
    }
}
