package com.onebx.observability.store;

import com.onebx.observability.alert.Alert;
import com.onebx.observability.config.ConfigService;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Local DuckDB store: metric samples, events, alerts and AI proposals.
 * One file under obs.home; fast for the live report and for MCP queries.
 */
@Service
public class ObsStore {

    private static final Logger LOG = LoggerFactory.getLogger(ObsStore.class);

    private final Connection conn;
    private final AtomicLong eventSeq = new AtomicLong();
    private final Path dbFile;

    public ObsStore(ConfigService config) throws Exception {
        Path home = Path.of(config.get().getHome()).toAbsolutePath().normalize();
        Files.createDirectories(home);
        this.dbFile = home.resolve("observability.duckdb");
        Class.forName("org.duckdb.DuckDBDriver");
        this.conn = DriverManager.getConnection("jdbc:duckdb:" + dbFile.toString().replace('\\', '/'));
        try (Statement s = conn.createStatement()) {
            s.execute("CREATE TABLE IF NOT EXISTS samples(ts BIGINT, instance VARCHAR, metric VARCHAR, subject VARCHAR, value DOUBLE)");
            s.execute("CREATE TABLE IF NOT EXISTS events(id BIGINT, ts BIGINT, instance VARCHAR, source VARCHAR, category VARCHAR, "
                    + "level VARCHAR, message VARCHAR, ignored_by VARCHAR)");
            s.execute("CREATE TABLE IF NOT EXISTS alerts(id VARCHAR PRIMARY KEY, instance VARCHAR, environment VARCHAR, rule_key VARCHAR, "
                    + "severity VARCHAR, status VARCHAR, title VARCHAR, detail VARCHAR, first_seen BIGINT, last_seen BIGINT, "
                    + "last_notified BIGINT, resolved_at BIGINT, occurrences BIGINT, suppressed_by VARCHAR)");
            s.execute("CREATE TABLE IF NOT EXISTS proposals(id VARCHAR PRIMARY KEY, ts BIGINT, client VARCHAR, payload VARCHAR, status VARCHAR, decided_by VARCHAR)");
            try (ResultSet rs = s.executeQuery("SELECT COALESCE(MAX(id), 0) FROM events")) {
                rs.next();
                eventSeq.set(rs.getLong(1));
            }
        }
        LOG.info("Observability store: {}", dbFile);
    }

    public Path file() {
        return dbFile;
    }

    @PreDestroy
    public synchronized void close() {
        try {
            conn.close();
        } catch (SQLException e) {
            LOG.debug("close: {}", e.getMessage());
        }
    }

    // ---------------------------------------------------------------- samples
    public synchronized void sample(String instance, String metric, String subject, double value) {
        try (PreparedStatement ps = conn.prepareStatement("INSERT INTO samples VALUES (?, ?, ?, ?, ?)")) {
            ps.setLong(1, (Instant.now()).toEpochMilli());
            ps.setString(2, instance);
            ps.setString(3, metric);
            ps.setString(4, subject == null ? "" : subject);
            ps.setDouble(5, value);
            ps.executeUpdate();
        } catch (SQLException e) {
            LOG.warn("sample insert failed: {}", e.getMessage());
        }
    }

    /** Points for a chart, bucketed so a chart never gets more than ~240 points. */
    public synchronized List<double[]> series(String instance, String metric, String subject, int hours) {
        long bucketMs = Math.max(30, hours * 3600L / 240) * 1000L;
        String sql = "SELECT (ts // " + bucketMs + ") * " + bucketMs + " AS b, AVG(value) FROM samples "
                + "WHERE instance = ? AND metric = ? AND subject = ? AND ts >= ? GROUP BY b ORDER BY b";
        List<double[]> out = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, instance);
            ps.setString(2, metric);
            ps.setString(3, subject == null ? "" : subject);
            ps.setLong(4, (Instant.now().minus(Duration.ofHours(hours))).toEpochMilli());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new double[] {rs.getDouble(1), rs.getDouble(2)});
                }
            }
        } catch (SQLException e) {
            LOG.warn("series query failed: {}", e.getMessage());
        }
        return out;
    }

    /** Average over a window, used as the volume baseline. Null when there is not enough history. */
    public synchronized Double average(String instance, String metric, String subject, Duration window, int minSamples) {
        String sql = "SELECT AVG(value), COUNT(*) FROM samples WHERE instance = ? AND metric = ? AND subject = ? AND ts >= ?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, instance);
            ps.setString(2, metric);
            ps.setString(3, subject == null ? "" : subject);
            ps.setLong(4, (Instant.now().minus(window)).toEpochMilli());
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next() && rs.getLong(2) >= minSamples) {
                    return rs.getDouble(1);
                }
            }
        } catch (SQLException e) {
            LOG.warn("average query failed: {}", e.getMessage());
        }
        return null;
    }

    // ---------------------------------------------------------------- events
    public synchronized long event(String instance, String source, String category, String level, String message, String ignoredBy, Instant ts) {
        long id = eventSeq.incrementAndGet();
        try (PreparedStatement ps = conn.prepareStatement("INSERT INTO events VALUES (?, ?, ?, ?, ?, ?, ?, ?)")) {
            ps.setLong(1, id);
            ps.setLong(2, (ts == null ? Instant.now() : ts).toEpochMilli());
            ps.setString(3, instance);
            ps.setString(4, source);
            ps.setString(5, category);
            ps.setString(6, level);
            ps.setString(7, message == null ? "" : (message.length() > 4000 ? message.substring(0, 4000) : message));
            ps.setString(8, ignoredBy);
            ps.executeUpdate();
        } catch (SQLException e) {
            LOG.warn("event insert failed: {}", e.getMessage());
        }
        return id;
    }

    public synchronized List<StoredEvent> searchEvents(String query, String instance, String level, int hours, int limit, boolean includeIgnored) {
        StringBuilder sql = new StringBuilder("SELECT id, ts, instance, source, category, level, message, ignored_by FROM events WHERE ts >= ?");
        List<Object> args = new ArrayList<>();
        args.add(Instant.now().minus(Duration.ofHours(Math.max(1, hours))).toEpochMilli());
        if (query != null && !query.isBlank()) {
            sql.append(" AND (message ILIKE ? OR source ILIKE ? OR category ILIKE ?)");
            String like = "%" + query.trim() + "%";
            args.add(like);
            args.add(like);
            args.add(like);
        }
        if (instance != null && !instance.isBlank()) {
            sql.append(" AND instance = ?");
            args.add(instance);
        }
        if (level != null && !level.isBlank()) {
            sql.append(" AND level = ?");
            args.add(level.toUpperCase());
        }
        if (!includeIgnored) {
            sql.append(" AND ignored_by IS NULL");
        }
        sql.append(" ORDER BY ts DESC, id DESC LIMIT ").append(Math.min(Math.max(limit, 1), 1000));
        List<StoredEvent> out = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(sql.toString())) {
            for (int i = 0; i < args.size(); i++) {
                ps.setObject(i + 1, args.get(i));
            }
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new StoredEvent(rs.getLong(1), Instant.ofEpochMilli(rs.getLong(2)), rs.getString(3), rs.getString(4),
                            rs.getString(5), rs.getString(6), rs.getString(7), rs.getString(8)));
                }
            }
        } catch (SQLException e) {
            LOG.warn("event search failed: {}", e.getMessage());
        }
        return out;
    }

    /** How many events each ignore rule absorbed in the window (rule id -> count). */
    public synchronized Map<String, Long> ignoredCounts(int hours) {
        Map<String, Long> out = new LinkedHashMap<>();
        String sql = "SELECT ignored_by, COUNT(*) FROM events WHERE ignored_by IS NOT NULL AND ts >= ? GROUP BY ignored_by";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, (Instant.now().minus(Duration.ofHours(hours))).toEpochMilli());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.put(rs.getString(1), rs.getLong(2));
                }
            }
        } catch (SQLException e) {
            LOG.warn("ignored count failed: {}", e.getMessage());
        }
        return out;
    }

    // ---------------------------------------------------------------- alerts
    public synchronized void saveAlert(Alert a) {
        String sql = "INSERT OR REPLACE INTO alerts VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, a.getId());
            ps.setString(2, a.getInstance());
            ps.setString(3, a.getEnvironment());
            ps.setString(4, a.getRuleKey());
            ps.setString(5, a.getSeverity().name());
            ps.setString(6, a.getStatus().name());
            ps.setString(7, a.getTitle());
            ps.setString(8, a.getDetail());
            setMs(ps, 9, a.getFirstSeen());
            setMs(ps, 10, a.getLastSeen());
            setMs(ps, 11, a.getLastNotified());
            setMs(ps, 12, a.getResolvedAt());
            ps.setLong(13, a.getOccurrences());
            ps.setString(14, a.getSuppressedBy());
            ps.executeUpdate();
        } catch (SQLException e) {
            LOG.warn("alert save failed: {}", e.getMessage());
        }
    }

    public synchronized List<Alert> alerts(String status, String instance, int limit) {
        StringBuilder sql = new StringBuilder("SELECT * FROM alerts WHERE 1=1");
        List<String> args = new ArrayList<>();
        if (status != null && !status.isBlank()) {
            sql.append(" AND status = ?");
            args.add(status.toUpperCase());
        }
        if (instance != null && !instance.isBlank()) {
            sql.append(" AND instance = ?");
            args.add(instance);
        }
        sql.append(" ORDER BY last_seen DESC LIMIT ").append(Math.min(Math.max(limit, 1), 1000));
        List<Alert> out = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(sql.toString())) {
            for (int i = 0; i < args.size(); i++) {
                ps.setString(i + 1, args.get(i));
            }
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(readAlert(rs));
                }
            }
        } catch (SQLException e) {
            LOG.warn("alert query failed: {}", e.getMessage());
        }
        return out;
    }

    public synchronized Alert alert(String id) {
        try (PreparedStatement ps = conn.prepareStatement("SELECT * FROM alerts WHERE id = ?")) {
            ps.setString(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? readAlert(rs) : null;
            }
        } catch (SQLException e) {
            LOG.warn("alert read failed: {}", e.getMessage());
            return null;
        }
    }

    private static Alert readAlert(ResultSet rs) throws SQLException {
        Alert a = new Alert();
        a.setId(rs.getString("id"));
        a.setInstance(rs.getString("instance"));
        a.setEnvironment(rs.getString("environment"));
        a.setRuleKey(rs.getString("rule_key"));
        a.setSeverity(Alert.Severity.valueOf(rs.getString("severity")));
        a.setStatus(Alert.Status.valueOf(rs.getString("status")));
        a.setTitle(rs.getString("title"));
        a.setDetail(rs.getString("detail"));
        a.setFirstSeen(instMs(rs, "first_seen"));
        a.setLastSeen(instMs(rs, "last_seen"));
        a.setLastNotified(instMs(rs, "last_notified"));
        a.setResolvedAt(instMs(rs, "resolved_at"));
        a.setOccurrences(rs.getLong("occurrences"));
        a.setSuppressedBy(rs.getString("suppressed_by"));
        return a;
    }

    // ---------------------------------------------------------------- proposals
    public synchronized void saveProposal(String id, String client, String payload) {
        try (PreparedStatement ps = conn.prepareStatement("INSERT INTO proposals VALUES (?, ?, ?, ?, 'PENDING', NULL)")) {
            ps.setString(1, id);
            ps.setLong(2, (Instant.now()).toEpochMilli());
            ps.setString(3, client);
            ps.setString(4, payload);
            ps.executeUpdate();
        } catch (SQLException e) {
            LOG.warn("proposal save failed: {}", e.getMessage());
        }
    }

    public synchronized List<Map<String, Object>> proposals(String status) {
        List<Map<String, Object>> out = new ArrayList<>();
        String sql = "SELECT id, ts, client, payload, status, decided_by FROM proposals"
                + (status == null ? "" : " WHERE status = ?") + " ORDER BY ts DESC LIMIT 200";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            if (status != null) {
                ps.setString(1, status);
            }
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", rs.getString(1));
                    m.put("ts", Instant.ofEpochMilli(rs.getLong(2)).toString());
                    m.put("client", rs.getString(3));
                    m.put("payload", rs.getString(4));
                    m.put("status", rs.getString(5));
                    m.put("decidedBy", rs.getString(6));
                    out.add(m);
                }
            }
        } catch (SQLException e) {
            LOG.warn("proposal query failed: {}", e.getMessage());
        }
        return out;
    }

    public synchronized String proposalPayload(String id) {
        try (PreparedStatement ps = conn.prepareStatement("SELECT payload FROM proposals WHERE id = ? AND status = 'PENDING'")) {
            ps.setString(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        } catch (SQLException e) {
            return null;
        }
    }

    public synchronized void decideProposal(String id, String status, String by) {
        try (PreparedStatement ps = conn.prepareStatement("UPDATE proposals SET status = ?, decided_by = ? WHERE id = ?")) {
            ps.setString(1, status);
            ps.setString(2, by);
            ps.setString(3, id);
            ps.executeUpdate();
        } catch (SQLException e) {
            LOG.warn("proposal update failed: {}", e.getMessage());
        }
    }

    // ---------------------------------------------------------------- housekeeping
    public synchronized void purge(Duration retention) {
        long cutoff = Instant.now().minus(retention).toEpochMilli();
        try (PreparedStatement a = conn.prepareStatement("DELETE FROM samples WHERE ts < ?");
             PreparedStatement b = conn.prepareStatement("DELETE FROM events WHERE ts < ?");
             PreparedStatement c = conn.prepareStatement("DELETE FROM alerts WHERE status <> 'OPEN' AND last_seen < ?")) {
            a.setLong(1, cutoff);
            b.setLong(1, cutoff);
            c.setLong(1, cutoff);
            int n = a.executeUpdate() + b.executeUpdate() + c.executeUpdate();
            if (n > 0) {
                LOG.info("Purged {} rows older than {}", n, retention);
            }
        } catch (SQLException e) {
            LOG.warn("purge failed: {}", e.getMessage());
        }
    }

    private static void setMs(PreparedStatement ps, int index, Instant i) throws SQLException {
        if (i == null) {
            ps.setNull(index, Types.BIGINT);
        } else {
            ps.setLong(index, i.toEpochMilli());
        }
    }

    private static Instant instMs(ResultSet rs, String column) throws SQLException {
        long v = rs.getLong(column);
        return rs.wasNull() ? null : Instant.ofEpochMilli(v);
    }
}
