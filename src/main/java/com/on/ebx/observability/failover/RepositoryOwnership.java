package com.on.ebx.observability.failover;

import com.on.ebx.observability.collect.Probes;
import com.on.ebx.observability.config.ConnectionRules;
import com.on.ebx.observability.config.ObsConfig;
import org.springframework.stereotype.Component;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * Who holds an environment's EBX repository, read from the repository database itself.
 *
 * <p>EBX keeps one registration per EBX server in its {@code <prefix>RRO} table (EBX 5.2.7 and later, 6.x included).
 * The server that holds the repository has {@code state = 'O'}, and while it runs it raises {@code heart_beat_count}
 * every {@code heart_beat_interval} milliseconds. A holder whose count no longer moves has stopped. The read is a
 * plain SELECT with the monitoring database account: nothing is written.
 */
@Component
public class RepositoryOwnership {

    /** A server registered as holding the repository. */
    public record Holder(long id, String host, String address, long heartBeats, long intervalMs, Timestamp heartBeatTime) {
        public String who() {
            String h = host == null || host.isBlank() ? null : host.trim();
            String a = address == null || address.isBlank() ? null : address.trim();
            return h == null && a == null ? "registration " + id : h == null ? a : a == null || a.equals(h) ? h : h + " (" + a + ")";
        }
    }

    /** One read: ok with the holders (none = the repository is free), or why it could not be read. */
    public record Reading(boolean ok, String table, List<Holder> holders, String error) {
        static Reading failed(String table, String error) {
            return new Reading(false, table, List.of(), error);
        }
    }

    private static final Pattern PREFIX = Pattern.compile("[A-Za-z0-9_]*");

    private final Probes probes;

    public RepositoryOwnership(Probes probes) {
        this.probes = probes;
    }

    public Reading read(ObsConfig.Instance in) {
        Probes.DbTarget t = probes.dbTarget(in);
        if (t == null) {
            return Reading.failed(null, "the repository database of " + in.displayName() + " is not monitored");
        }
        if (t.problem() != null) {
            return Reading.failed(null, t.problem());
        }
        String prefix = probes.repositoryTablePrefix(in);
        if (!PREFIX.matcher(prefix).matches()) {
            return Reading.failed(null, "unexpected repository table prefix '" + prefix + "'");
        }
        String table = prefix + "RRO";
        Properties p = new Properties();
        if (t.user() != null) {
            p.setProperty("user", t.user());
        }
        if (t.password() != null) {
            p.setProperty("password", t.password());
        }
        Probes.loadDriver(t.url());
        int timeout = (int) Math.max(1, in.getTimeout().getSeconds());
        try (Connection c = ConnectionRules.connect(t.url(), p, Duration.ofSeconds(timeout))) {
            c.setReadOnly(true);
            String name = found.getOrDefault(key(in, t.url(), table), table);
            try {
                return new Reading(true, name, holders(c, name, timeout), null);
            } catch (SQLException first) {
                // not under that name (another prefix, case or schema): look the table up in the database's catalogue
                String other = locate(c, prefix);
                if (other == null || other.equals(name)) {
                    return Reading.failed(table, "cannot read " + table + ": " + first.getClass().getSimpleName() + ": " + first.getMessage()
                            + " (no EBX repository table ending in RRO was found with this database account; check the table prefix,"
                            + " ebx.persistence.table.prefix in ebx.properties or database.table-prefix)");
                }
                List<Holder> out = holders(c, other, timeout);
                found.put(key(in, t.url(), table), other);
                return new Reading(true, other, out, null);
            }
        } catch (Exception e) {
            return Reading.failed(table, "cannot read " + table + ": " + e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    /** Where the RRO table was found when it is not at its expected name (per environment, database and expected name). */
    private final Map<String, String> found = new ConcurrentHashMap<>();

    private static String key(ObsConfig.Instance in, String url, String table) {
        return in.getId() + "|" + url + "|" + table;
    }

    private static List<Holder> holders(Connection c, String table, int timeout) throws SQLException {
        String sql = "SELECT id, host_name, host_address, heart_beat_count, heart_beat_interval, heart_beat_time FROM " + table + " WHERE state = 'O'";
        try (PreparedStatement s = c.prepareStatement(sql)) {
            s.setQueryTimeout(timeout);
            List<Holder> out = new ArrayList<>();
            try (ResultSet rs = s.executeQuery()) {
                while (rs.next()) {
                    out.add(new Holder(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getLong(4), rs.getLong(5), rs.getTimestamp(6)));
                }
            }
            return out;
        }
    }

    /**
     * The EBX registration table in the database's catalogue: &lt;prefix&gt;RRO in any letter case first, else the only
     * table ending in RRO that has EBX's heart_beat_count column. Returned as a quoted, schema-qualified name; null when
     * none (or several) is found.
     */
    static String locate(Connection c, String prefix) throws SQLException {
        DatabaseMetaData md = c.getMetaData();
        String q = md.getIdentifierQuoteString() == null || md.getIdentifierQuoteString().isBlank() ? "" : md.getIdentifierQuoteString().trim();
        List<String[]> hits = new ArrayList<>();
        for (String pattern : new String[] {"%RRO", "%rro"}) {
            try (ResultSet rs = md.getTables(null, null, pattern, new String[] {"TABLE"})) {
                while (rs.next()) {
                    String schema = rs.getString("TABLE_SCHEM"), name = rs.getString("TABLE_NAME");
                    if (name != null && name.toUpperCase(Locale.ROOT).endsWith("RRO")
                            && hits.stream().noneMatch(h -> h[1].equals(name) && Objects.equals(h[0], schema))) {
                        hits.add(new String[] {schema, name, rs.getString("TABLE_CAT")});
                    }
                }
            }
        }
        String want = (prefix == null ? "" : prefix) + "RRO";
        List<String[]> exact = hits.stream().filter(h -> h[1].equalsIgnoreCase(want)).toList();
        List<String[]> pick = !exact.isEmpty() ? exact : hits.stream().filter(h -> hasHeartBeat(md, h)).toList();
        if (pick.size() != 1) {
            return null;
        }
        String[] h = pick.get(0);
        return (h[0] == null || h[0].isBlank() ? "" : q + h[0] + q + ".") + q + h[1] + q;
    }

    private static boolean hasHeartBeat(DatabaseMetaData md, String[] h) {
        try (ResultSet rs = md.getColumns(h[2], h[0], h[1], null)) {
            while (rs.next()) {
                if ("heart_beat_count".equalsIgnoreCase(rs.getString("COLUMN_NAME"))) {
                    return true;
                }
            }
        } catch (SQLException e) {
            return false;
        }
        return false;
    }
}
