package com.on.ebx.observability.failover;

import com.on.ebx.observability.collect.Probes;
import com.on.ebx.observability.config.ObsConfig;
import org.springframework.stereotype.Component;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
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
        DriverManager.setLoginTimeout(timeout);
        String sql = "SELECT id, host_name, host_address, heart_beat_count, heart_beat_interval, heart_beat_time FROM " + table + " WHERE state = 'O'";
        try (Connection c = DriverManager.getConnection(t.url(), p); PreparedStatement s = c.prepareStatement(sql)) {
            c.setReadOnly(true);
            s.setQueryTimeout(timeout);
            List<Holder> out = new ArrayList<>();
            try (ResultSet rs = s.executeQuery()) {
                while (rs.next()) {
                    out.add(new Holder(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getLong(4), rs.getLong(5), rs.getTimestamp(6)));
                }
            }
            return new Reading(true, table, out, null);
        } catch (Exception e) {
            return Reading.failed(table, "cannot read " + table + ": " + e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }
}
