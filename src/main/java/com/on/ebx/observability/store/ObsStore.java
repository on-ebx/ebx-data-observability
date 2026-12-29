package com.on.ebx.observability.store;

import com.on.ebx.observability.alert.Alert;
import com.on.ebx.observability.config.ConfigService;
import jakarta.annotation.PreDestroy;
import org.duckdb.DuckDBAppender;
import org.duckdb.DuckDBConnection;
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
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.Arrays;
import java.util.HashMap;

/**
 * Local DuckDB store: metric samples, events, alerts and AI proposals.
 * One file, obs.home/data/observability.duckdb (with its write-ahead log
 * observability.duckdb.wal next to it); fast for the live dashboard and for MCP queries.
 * <p>
 * Built for sustained load: samples and events are buffered in memory and written
 * by one background writer in batched transactions (every obs.store.flush-interval);
 * reads flush first, so they always see what was recorded. Raw samples older than
 * obs.store.raw-retention are rolled up into one-minute averages, which keeps long
 * chart ranges (7 days, 1 month) fast. DuckDB's memory is capped by obs.store.memory-limit.
 */
@Service
public class ObsStore {

    private static final Logger LOG = LoggerFactory.getLogger(ObsStore.class);

    /** true while the DuckDB appender works (it always does with the bundled driver) */
    private volatile boolean appender = true;

    private record SampleRow(long ts, String instance, String metric, String subject, double value) { }

    private record EventRow(long id, long ts, String instance, String source, String category, String level, String message, String ignoredBy) { }

    private final Connection conn;
    private final AtomicLong eventSeq = new AtomicLong();
    private final AtomicLong dropped = new AtomicLong();
    private final Path dbFile;
    private final ConfigService config;
    private final LinkedBlockingQueue<Object> buffer;
    private final ScheduledExecutorService writer = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "obs-store-writer");
        t.setDaemon(true);
        return t;
    });
    private volatile long lastDropWarning;

    /** Source of the audit trail in events: kept for obs.store.audit-retention, never deleted from the screens. */
    public static final String AUDIT = "audit";

    public ObsStore(ConfigService config) throws Exception {
        this.config = config;
        this.buffer = new LinkedBlockingQueue<>(Math.max(1000, config.get().getStore().getMaxBuffered()));
        Path data = config.get().dataDir();
        Files.createDirectories(data);
        this.dbFile = data.resolve("observability.duckdb");
        moveFromOldLocation(config.get().homeDir(), dbFile);
        Class.forName("org.duckdb.DuckDBDriver");
        this.conn = DriverManager.getConnection("jdbc:duckdb:" + dbFile.toString().replace('\\', '/'));
        try (Statement s = conn.createStatement()) {
            String mem = config.get().getStore().getMemoryLimit();
            if (mem != null && mem.trim().matches("(?i)\\d+(\\.\\d+)?\\s*(KB|MB|GB|TB|KiB|MiB|GiB|TiB)")) {
                s.execute("SET memory_limit='" + mem.trim() + "'");
            }
            s.execute("CREATE TABLE IF NOT EXISTS samples(ts BIGINT, instance VARCHAR, metric VARCHAR, subject VARCHAR, value DOUBLE)");
            s.execute("CREATE TABLE IF NOT EXISTS samples_1m(ts BIGINT, instance VARCHAR, metric VARCHAR, subject VARCHAR, value DOUBLE)");
            s.execute("CREATE TABLE IF NOT EXISTS events(id BIGINT, ts BIGINT, instance VARCHAR, source VARCHAR, category VARCHAR, "
                    + "level VARCHAR, message VARCHAR, ignored_by VARCHAR)");
            s.execute("CREATE TABLE IF NOT EXISTS alerts(id VARCHAR PRIMARY KEY, instance VARCHAR, environment VARCHAR, rule_key VARCHAR, "
                    + "severity VARCHAR, status VARCHAR, title VARCHAR, detail VARCHAR, first_seen BIGINT, last_seen BIGINT, "
                    + "last_notified BIGINT, resolved_at BIGINT, occurrences BIGINT, suppressed_by VARCHAR)");
            // who dismissed a warning, and when (added later: stores made before get the columns here)
            s.execute("ALTER TABLE alerts ADD COLUMN IF NOT EXISTS dismissed_by VARCHAR");
            s.execute("ALTER TABLE alerts ADD COLUMN IF NOT EXISTS dismissed_at BIGINT");
            s.execute("ALTER TABLE alerts ADD COLUMN IF NOT EXISTS ack_by VARCHAR");
            s.execute("ALTER TABLE alerts ADD COLUMN IF NOT EXISTS ack_at BIGINT");
            // every message sent (or not) for the delivery log, the broken-destination warning and the noise report
            s.execute("CREATE TABLE IF NOT EXISTS deliveries(ts BIGINT, instance VARCHAR, rule_key VARCHAR, alert_id VARCHAR, kind VARCHAR, "
                    + "recipient VARCHAR, channel VARCHAR, ok BOOLEAN, message VARCHAR)");
            s.execute("CREATE TABLE IF NOT EXISTS proposals(id VARCHAR PRIMARY KEY, ts BIGINT, client VARCHAR, payload VARCHAR, status VARCHAR, decided_by VARCHAR)");
            // per-user screen preferences (the Overview layout)
            s.execute("CREATE TABLE IF NOT EXISTS prefs(username VARCHAR, name VARCHAR, value VARCHAR, updated BIGINT, PRIMARY KEY(username, name))");
            try (ResultSet rs = s.executeQuery("SELECT COALESCE(MAX(id), 0) FROM events")) {
                rs.next();
                eventSeq.set(rs.getLong(1));
            }
        }
        long every = Math.max(100, config.get().getStore().getFlushInterval() == null ? 1000 : config.get().getStore().getFlushInterval().toMillis());
        writer.scheduleWithFixedDelay(this::flushQuietly, every, every, TimeUnit.MILLISECONDS);
        LOG.info("Observability store: {}", dbFile);
    }

    // ---------------------------------------------------------------- write buffer
    private void enqueue(Object row) {
        while (!buffer.offer(row)) {
            // full: keep the newest data, drop the oldest buffered row
            if (buffer.poll() != null) {
                dropped.incrementAndGet();
            }
            long now = System.currentTimeMillis();
            if (now - lastDropWarning > 60_000) {
                lastDropWarning = now;
                LOG.warn("Store write buffer full ({} rows); oldest rows dropped so far: {}. Raise obs.store.max-buffered or check disk speed.",
                        buffer.size(), dropped.get());
            }
        }
    }

    /** Rows waiting for the writer. */
    public int buffered() {
        return buffer.size();
    }

    /** Rows dropped because the buffer was full (since start). */
    public long droppedRows() {
        return dropped.get();
    }

    private void flushQuietly() {
        try {
            flush();
        } catch (RuntimeException t) {
            LOG.warn("store flush failed: {}", t.toString());
        }
    }

    /** Writes everything buffered, in batched transactions. */
    public synchronized void flush() {
        // only what is buffered now: steady producers cannot keep a reader waiting
        int left = buffer.size();
        while (left > 0) {
            List<Object> batch = new ArrayList<>(Math.min(left, 20_000));
            buffer.drainTo(batch, Math.min(left, 20_000));
            if (batch.isEmpty()) {
                return;
            }
            left -= batch.size();
            writeBatch(batch);
        }
    }

    private void writeBatch(List<Object> batch) {
        if (appender) {
            int[] written = {0};
            try {
                append(batch, written);
                return;
            } catch (SQLException | LinkageError e) {
                if (written[0] > 0) {
                    LOG.warn("store batch of {} rows failed after {} rows: {}", batch.size(), written[0], e.getMessage());
                    return;
                }
                // the appender cannot be used here: plain batched inserts from now on
                appender = false;
                LOG.info("store: DuckDB appender not usable ({}); using batched inserts", e.toString());
            }
        }
        insert(batch);
    }

    /**
     * DuckDB's appender writes rows straight into the table, far faster than batched INSERTs
     * (which the DuckDB JDBC driver runs one row at a time). A whole batch is one append per table.
     */
    private void append(List<Object> batch, int[] written) throws SQLException {
        DuckDBConnection duck = conn.unwrap(DuckDBConnection.class);
        boolean anyEvent = false;
        try (DuckDBAppender a = duck.createAppender(DuckDBConnection.DEFAULT_SCHEMA, "samples")) {
            for (Object o : batch) {
                if (o instanceof SampleRow r) {
                    a.beginRow();
                    a.append(r.ts());
                    a.append(r.instance());
                    a.append(r.metric());
                    a.append(r.subject());
                    a.append(r.value());
                    a.endRow();
                    written[0]++;
                } else if (o instanceof EventRow) {
                    anyEvent = true;
                }
            }
        }
        if (!anyEvent) {
            return;
        }
        try (DuckDBAppender a = duck.createAppender(DuckDBConnection.DEFAULT_SCHEMA, "events")) {
            for (Object o : batch) {
                if (o instanceof EventRow e) {
                    a.beginRow();
                    a.append(e.id());
                    a.append(e.ts());
                    a.append(e.instance());
                    a.append(e.source());
                    a.append(e.category());
                    a.append(e.level());
                    a.append(e.message());
                    a.append(e.ignoredBy());
                    a.endRow();
                    written[0]++;
                }
            }
        }
    }

    private void insert(List<Object> batch) {
        try {
            conn.setAutoCommit(false);
            try (PreparedStatement ps = conn.prepareStatement("INSERT INTO samples VALUES (?, ?, ?, ?, ?)");
                 PreparedStatement pe = conn.prepareStatement("INSERT INTO events VALUES (?, ?, ?, ?, ?, ?, ?, ?)")) {
                int ns = 0;
                int ne = 0;
                for (Object o : batch) {
                    if (o instanceof SampleRow r) {
                        ps.setLong(1, r.ts());
                        ps.setString(2, r.instance());
                        ps.setString(3, r.metric());
                        ps.setString(4, r.subject());
                        ps.setDouble(5, r.value());
                        ps.addBatch();
                        ns++;
                    } else if (o instanceof EventRow e) {
                        pe.setLong(1, e.id());
                        pe.setLong(2, e.ts());
                        pe.setString(3, e.instance());
                        pe.setString(4, e.source());
                        pe.setString(5, e.category());
                        pe.setString(6, e.level());
                        pe.setString(7, e.message());
                        pe.setString(8, e.ignoredBy());
                        pe.addBatch();
                        ne++;
                    }
                }
                if (ns > 0) {
                    ps.executeBatch();
                }
                if (ne > 0) {
                    pe.executeBatch();
                }
            }
            conn.commit();
        } catch (SQLException e) {
            LOG.warn("store batch of {} rows failed: {}", batch.size(), e.getMessage());
            try {
                conn.rollback();
            } catch (SQLException ignored) {
                // nothing more to do
            }
        } finally {
            try {
                conn.setAutoCommit(true);
            } catch (SQLException ignored) {
                // connection is closing
            }
        }
    }

    public Path file() {
        return dbFile;
    }

    /** Releases 1.0-1.2 kept the store directly in obs.home: move it into obs.home/data once. */
    private static void moveFromOldLocation(Path home, Path target) {
        Path old = home.resolve("observability.duckdb");
        if (!Files.exists(old) || Files.exists(target)) {
            return;
        }
        try {
            Files.move(old, target);
            Path oldWal = home.resolve("observability.duckdb.wal");
            if (Files.exists(oldWal)) {
                Files.move(oldWal, target.resolveSibling("observability.duckdb.wal"));
            }
            LOG.info("Moved the store from {} to {}", old, target);
        } catch (Exception e) {
            LOG.warn("Could not move the store from {} to {}: {}", old, target, e.getMessage());
        }
    }

    /** Size of the store on disk (file plus write-ahead log), in bytes. */
    public long sizeOnDisk() {
        long n = 0;
        for (Path p : List.of(dbFile, dbFile.resolveSibling(dbFile.getFileName() + ".wal"))) {
            n += sizeOf(p);
        }
        return n;
    }

    /**
     * A file's size, 0 when it is missing. Read from its attributes only: on Windows, Java 17 answers Files.exists by
     * opening the file, which fails while DuckDB holds it open, so the size would read 0.
     */
    static long sizeOf(Path p) {
        try {
            return Files.size(p);
        } catch (Exception e) {
            return 0;   // missing (no write-ahead log right after a checkpoint), or a file being rewritten
        }
    }

    /** Memory DuckDB holds outside the Java heap, and its limit (obs.store.memory-limit), in bytes; -1 when unknown. */
    public record Memory(long usedBytes, long limitBytes) { }

    /** DuckDB's own memory, for the Diagnostics panel. Cheap: two in-memory catalog queries. */
    public synchronized Memory memory() {
        long used = -1, limit = -1;
        try (Statement s = conn.createStatement()) {
            try (ResultSet rs = s.executeQuery("SELECT COALESCE(SUM(memory_usage_bytes), 0) FROM duckdb_memory()")) {
                if (rs.next()) {
                    used = rs.getLong(1);
                }
            }
            try (ResultSet rs = s.executeQuery("SELECT current_setting('memory_limit')")) {
                if (rs.next()) {
                    limit = parseSize(rs.getString(1));
                }
            }
        } catch (SQLException e) {
            LOG.debug("DuckDB memory not readable: {}", e.toString());
        }
        return new Memory(used, limit);
    }

    /** "488.2 MiB", "2.0 GiB", "512 KB" or "1024 bytes" as bytes; -1 when not a size. */
    static long parseSize(String text) {
        Matcher m = text == null ? null
                : Pattern.compile("(?i)\\s*([\\d.]+)\\s*(bytes?|b|kib|kb|mib|mb|gib|gb|tib|tb)?\\s*").matcher(text);
        if (m == null || !m.matches()) {
            return -1;
        }
        String unit = m.group(2) == null ? "b" : m.group(2).toLowerCase(Locale.ROOT);
        long factor = switch (unit) {
            case "kib" -> 1L << 10;
            case "kb" -> 1_000L;
            case "mib" -> 1L << 20;
            case "mb" -> 1_000_000L;
            case "gib" -> 1L << 30;
            case "gb" -> 1_000_000_000L;
            case "tib" -> 1L << 40;
            case "tb" -> 1_000_000_000_000L;
            default -> 1L;
        };
        try {
            return Math.round(Double.parseDouble(m.group(1)) * factor);
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /** Row counts per table, for the Storage screen. */
    public synchronized Map<String, Long> counts() {
        flush();
        Map<String, Long> out = new LinkedHashMap<>();
        for (String t : List.of("samples", "samples_1m", "events", "alerts", "proposals")) {
            try (Statement s = conn.createStatement(); ResultSet rs = s.executeQuery("SELECT COUNT(*) FROM " + t)) {
                rs.next();
                out.put(t, rs.getLong(1));
            } catch (SQLException e) {
                out.put(t, -1L);
            }
        }
        return out;
    }

    /** Oldest kept data point (epoch ms), or null when empty. */
    public synchronized Long oldest() {
        try (Statement s = conn.createStatement();
             ResultSet rs = s.executeQuery("SELECT MIN(m) FROM (SELECT MIN(ts) m FROM samples UNION ALL SELECT MIN(ts) FROM samples_1m UNION ALL SELECT MIN(ts) FROM events)")) {
            if (rs.next()) {
                long v = rs.getLong(1);
                return rs.wasNull() ? null : v;
            }
        } catch (SQLException e) {
            LOG.debug("oldest: {}", e.getMessage());
        }
        return null;
    }

    /**
     * Empties the history (samples, events, closed alerts; open alerts and pending proposals stay)
     * and gives the space back to the file. Returns the rows removed.
     */
    public synchronized long clearHistory() {
        buffer.clear();
        long n = 0;
        try (Statement s = conn.createStatement()) {
            n += s.executeUpdate("DELETE FROM samples");
            n += s.executeUpdate("DELETE FROM samples_1m");
            n += s.executeUpdate("DELETE FROM events WHERE source IS DISTINCT FROM '" + AUDIT + "'");   // the audit trail stays
            n += s.executeUpdate("DELETE FROM alerts WHERE status NOT IN ('OPEN', 'DISMISSED')");
            n += s.executeUpdate("DELETE FROM proposals WHERE status <> 'PENDING'");
            s.execute("CHECKPOINT");
        } catch (SQLException e) {
            throw new IllegalStateException("Could not clear the history: " + e.getMessage(), e);
        }
        LOG.info("History cleared: {} rows removed", n);
        return n;
    }

    @PreDestroy
    public synchronized void close() {
        writer.shutdown();
        flushQuietly();
        try {
            conn.close();
        } catch (SQLException e) {
            LOG.debug("close: {}", e.getMessage());
        }
    }

    // ---------------------------------------------------------------- samples
    /** Records one value; returns at once (written by the background writer). */
    public void sample(String instance, String metric, String subject, double value) {
        sampleAt(System.currentTimeMillis(), instance, metric, subject, value);
    }

    /** Records one value measured at {@code ts} (epoch ms): imports and tests. */
    public void sampleAt(long ts, String instance, String metric, String subject, double value) {
        if (Double.isNaN(value) || Double.isInfinite(value)) {
            return;
        }
        enqueue(new SampleRow(ts, instance, metric, subject == null ? "" : subject, value));
    }

    /** Points for a chart over the last {@code minutes}, bucketed to at most ~300 points. */
    public synchronized List<double[]> series(String instance, String metric, String subject, int minutes) {
        flush();
        long bucketMs = Math.max(1000L, minutes * 60_000L / 300);
        String sql = "SELECT (ts // " + bucketMs + ") * " + bucketMs + " AS b, AVG(value) FROM ("
                + "SELECT ts, value FROM samples WHERE instance = ? AND metric = ? AND subject = ? AND ts >= ? "
                + "UNION ALL SELECT ts, value FROM samples_1m WHERE instance = ? AND metric = ? AND subject = ? AND ts >= ?"
                + ") GROUP BY b ORDER BY b";
        List<double[]> out = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            long from = Instant.now().minus(Duration.ofMinutes(minutes)).toEpochMilli();
            for (int k = 0; k < 2; k++) {
                ps.setString(1 + 4 * k, instance);
                ps.setString(2 + 4 * k, metric);
                ps.setString(3 + 4 * k, subject == null ? "" : subject);
                ps.setLong(4 + 4 * k, from);
            }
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

    /**
     * Points of one measure for every subject of one environment over the last {@code minutes} (the record count of each
     * checked table), as {@link #series} gives each, read in one query: {"<subject>": [[time, value], ...]}.
     */
    public synchronized Map<String, List<double[]>> subjectSeries(String instance, String metric, int minutes) {
        flush();
        Map<String, List<double[]>> out = new LinkedHashMap<>();
        long bucketMs = Math.max(1000L, minutes * 60_000L / 300);
        String sql = "SELECT subject, (ts // " + bucketMs + ") * " + bucketMs + " AS b, AVG(value) FROM ("
                + "SELECT ts, subject, value FROM samples WHERE instance = ? AND metric = ? AND subject <> '' AND ts >= ? "
                + "UNION ALL SELECT ts, subject, value FROM samples_1m WHERE instance = ? AND metric = ? AND subject <> '' AND ts >= ?"
                + ") GROUP BY subject, b ORDER BY subject, b";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            long from = Instant.now().minus(Duration.ofMinutes(minutes)).toEpochMilli();
            for (int k = 0; k < 2; k++) {
                ps.setString(1 + 3 * k, instance);
                ps.setString(2 + 3 * k, metric);
                ps.setLong(3 + 3 * k, from);
            }
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.computeIfAbsent(rs.getString(1), x -> new ArrayList<>()).add(new double[] {rs.getDouble(2), rs.getDouble(3)});
                }
            }
        } catch (SQLException e) {
            LOG.warn("series query failed: {}", e.getMessage());
        }
        return out;
    }

    /**
     * Points for several charts of one environment over the last {@code minutes}, as {@link #series} gives each (no
     * subject), read in one query: one pass over the history instead of one per chart.
     */
    public synchronized Map<String, List<double[]>> seriesOf(String instance, List<String> metrics, int minutes) {
        flush();
        Map<String, List<double[]>> out = new LinkedHashMap<>();
        if (metrics.isEmpty()) {
            return out;
        }
        long bucketMs = Math.max(1000L, minutes * 60_000L / 300);
        String in = String.join(",", Collections.nCopies(metrics.size(), "?"));
        String sql = "SELECT metric, (ts // " + bucketMs + ") * " + bucketMs + " AS b, AVG(value) FROM ("
                + "SELECT ts, metric, value FROM samples WHERE instance = ? AND subject = '' AND metric IN (" + in + ") AND ts >= ? "
                + "UNION ALL SELECT ts, metric, value FROM samples_1m WHERE instance = ? AND subject = '' AND metric IN (" + in + ") AND ts >= ?"
                + ") GROUP BY metric, b ORDER BY metric, b";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            long from = Instant.now().minus(Duration.ofMinutes(minutes)).toEpochMilli();
            int k = 1;
            for (int part = 0; part < 2; part++) {
                ps.setString(k++, instance);
                for (String m : metrics) {
                    ps.setString(k++, m);
                }
                ps.setLong(k++, from);
            }
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.computeIfAbsent(rs.getString(1), x -> new ArrayList<>()).add(new double[] {rs.getDouble(2), rs.getDouble(3)});
                }
            }
        } catch (SQLException e) {
            LOG.warn("series query failed: {}", e.getMessage());
        }
        return out;
    }

    /**
     * The highest value of each of the last {@code days} days, per subject (UTC days, oldest first; NaN for a day without
     * figures): the busiest moment per day, from the raw figures and the one-minute averages they are rolled up into.
     */
    public synchronized Map<String, double[]> dailyPeaks(String instance, String metric, int days) {
        flush();
        Map<String, double[]> out = new HashMap<>();
        long day = 86_400_000L;
        long today = System.currentTimeMillis() / day * day;
        long from = today - (days - 1) * day;
        // one query for every subject of the metric (every data source), not one each
        String sql = "SELECT subject, ts // " + day + " AS d, MAX(value) FROM ("
                + "SELECT subject, ts, value FROM samples WHERE instance = ? AND metric = ? AND ts >= ? "
                + "UNION ALL SELECT subject, ts, value FROM samples_1m WHERE instance = ? AND metric = ? AND ts >= ?) GROUP BY subject, d";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            for (int k = 0; k < 2; k++) {
                ps.setString(1 + 3 * k, instance);
                ps.setString(2 + 3 * k, metric);
                ps.setLong(3 + 3 * k, from);
            }
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    double[] v = out.computeIfAbsent(rs.getString(1), x -> {
                        double[] d = new double[days];
                        Arrays.fill(d, Double.NaN);
                        return d;
                    });
                    int i = (int) (rs.getLong(2) - from / day);
                    if (i >= 0 && i < days) {
                        v[i] = rs.getDouble(3);
                    }
                }
            }
        } catch (SQLException e) {
            LOG.warn("daily peaks query failed: {}", e.getMessage());
        }
        return out;
    }

    /** Minutes, within the window, with at least one figure at or above the threshold (a pool at its maximum, say). */
    public synchronized int minutesAtLeast(String instance, String metric, String subject, Duration window, double threshold) {
        flush();
        String sql = "SELECT COUNT(DISTINCT ts // 60000) FROM ("
                + "SELECT ts, value FROM samples WHERE instance = ? AND metric = ? AND subject = ? AND ts >= ? "
                + "UNION ALL SELECT ts, value FROM samples_1m WHERE instance = ? AND metric = ? AND subject = ? AND ts >= ?) WHERE value >= ?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            long from = Instant.now().minus(window).toEpochMilli();
            for (int k = 0; k < 2; k++) {
                ps.setString(1 + 4 * k, instance);
                ps.setString(2 + 4 * k, metric);
                ps.setString(3 + 4 * k, subject == null ? "" : subject);
                ps.setLong(4 + 4 * k, from);
            }
            ps.setDouble(9, threshold);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        } catch (SQLException e) {
            LOG.warn("minutes query failed: {}", e.getMessage());
            return 0;
        }
    }

    /** Average over a window, used as the volume baseline. Null when there is not enough history. */
    public synchronized Double average(String instance, String metric, String subject, Duration window, int minSamples) {
        flush();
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
    /** Records one event; returns its id at once (written by the background writer). */
    public long event(String instance, String source, String category, String level, String message, String ignoredBy, Instant ts) {
        long id = eventSeq.incrementAndGet();
        enqueue(new EventRow(id, (ts == null ? Instant.now() : ts).toEpochMilli(), instance, source, category, level,
                message == null ? "" : (message.length() > 4000 ? message.substring(0, 4000) : message), ignoredBy));
        return id;
    }

    public synchronized List<StoredEvent> searchEvents(String query, String instance, String level, int hours, int limit, boolean includeIgnored) {
        flush();
        StringBuilder sql = new StringBuilder("SELECT id, ts, instance, source, category, level, message, ignored_by FROM events WHERE ts >= ?");
        List<Object> args = new ArrayList<>();
        args.add(Instant.now().minus(Duration.ofHours(Math.max(1, hours))).toEpochMilli());
        if (query != null && !query.isBlank()) {
            // the words are matched as typed: % and _ are not wildcards
            sql.append(" AND (message ILIKE ? ESCAPE '\\' OR source ILIKE ? ESCAPE '\\' OR category ILIKE ? ESCAPE '\\')");
            String like = "%" + likeLiteral(query.trim()) + "%";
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

    /** One page of events, newest first, and how many match in all. */
    public record EventPage(long total, int page, int size, List<StoredEvent> rows) { }

    /** The search filter of the Events tab: SQL condition plus its arguments. */
    private static String eventFilter(String query, String instance, String level, int hours, boolean includeIgnored, List<Object> args) {
        StringBuilder sql = new StringBuilder("ts >= ?");
        args.add(Instant.now().minus(Duration.ofHours(Math.max(1, hours))).toEpochMilli());
        if (query != null && !query.isBlank()) {
            // the words are matched as typed: % and _ are not wildcards
            sql.append(" AND (message ILIKE ? ESCAPE '\\' OR source ILIKE ? ESCAPE '\\' OR category ILIKE ? ESCAPE '\\')");
            String like = "%" + likeLiteral(query.trim()) + "%";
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
        return sql.toString();
    }

    /** Text for ILIKE ... ESCAPE '\' that matches itself: \, % and _ are escaped. */
    static String likeLiteral(String text) {
        return text.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    /** Page {@code page} (from 1) of {@code size} rows (10, 50 or 100) of the events that match the filter. */
    public synchronized EventPage pageEvents(String query, String instance, String level, int hours, boolean includeIgnored, int page, int size) {
        flush();
        int sz = size <= 10 ? 10 : size <= 50 ? 50 : 100;
        List<Object> args = new ArrayList<>();
        String where = eventFilter(query, instance, level, hours, includeIgnored, args);
        long total = 0;
        List<StoredEvent> out = new ArrayList<>();
        try {
            try (PreparedStatement ps = conn.prepareStatement("SELECT COUNT(*) FROM events WHERE " + where)) {
                bind(ps, args);
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    total = rs.getLong(1);
                }
            }
            int pages = (int) Math.max(1, (total + sz - 1) / sz);
            int pg = Math.min(Math.max(page, 1), pages);
            try (PreparedStatement ps = conn.prepareStatement("SELECT id, ts, instance, source, category, level, message, ignored_by FROM events WHERE "
                    + where + " ORDER BY ts DESC, id DESC LIMIT " + sz + " OFFSET " + ((long) (pg - 1) * sz))) {
                bind(ps, args);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        out.add(new StoredEvent(rs.getLong(1), Instant.ofEpochMilli(rs.getLong(2)), rs.getString(3), rs.getString(4),
                                rs.getString(5), rs.getString(6), rs.getString(7), rs.getString(8)));
                    }
                }
            }
            return new EventPage(total, pg, sz, out);
        } catch (SQLException e) {
            LOG.warn("event page failed: {}", e.getMessage());
            return new EventPage(0, 1, sz, out);
        }
    }

    /**
     * "Similar" events: same environment, source, category and level, and the same message once its numbers are
     * set aside (times, ids, counts and durations change from one occurrence to the next).
     */
    private static final String SIMILAR = "EXISTS (SELECT 1 FROM events s WHERE s.id IN (%s)"
            + " AND s.instance IS NOT DISTINCT FROM e.instance AND s.source IS NOT DISTINCT FROM e.source"
            + " AND s.category IS NOT DISTINCT FROM e.category AND s.level IS NOT DISTINCT FROM e.level"
            + " AND regexp_replace(coalesce(s.message, ''), '[0-9]+', '#', 'g') = regexp_replace(coalesce(e.message, ''), '[0-9]+', '#', 'g'))";

    /**
     * Deletes the given events, and with {@code similar} every event like one of them (any time). With
     * {@code dryRun} only counts. Returns the number of events (to be) deleted. The space is given back to the file.
     */
    public synchronized long deleteEvents(List<Long> ids, boolean similar, boolean dryRun) {
        List<Long> list = ids == null ? List.of() : ids.stream().filter(Objects::nonNull).distinct().limit(1000).toList();
        if (list.isEmpty()) {
            return 0;
        }
        flush();
        String in = String.join(",", Collections.nCopies(list.size(), "?"));
        String where = similar ? "e.id IN (" + in + ") OR " + String.format(SIMILAR, in) : "e.id IN (" + in + ")";
        List<Object> args = new ArrayList<>(list);
        if (similar) {
            args.addAll(list);
        }
        return deleteWhere(where, args, dryRun, "selected events" + (similar ? " and similar ones" : ""));
    }

    /** Deletes (or with {@code dryRun} counts) every event that matches the Events tab filter. */
    public synchronized long deleteMatchingEvents(String query, String instance, String level, int hours, boolean includeIgnored, boolean dryRun) {
        flush();
        List<Object> args = new ArrayList<>();
        String where = eventFilter(query, instance, level, hours, includeIgnored, args);
        return deleteWhere(where, args, dryRun, "events matching the search");
    }

    private long deleteWhere(String where, List<Object> args, boolean dryRun, String what) {
        // the audit trail is never deleted from the screens
        String sql = (dryRun ? "SELECT COUNT(*) FROM events e WHERE (" : "DELETE FROM events e WHERE (") + where
                + ") AND e.source IS DISTINCT FROM '" + AUDIT + "'";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            bind(ps, args);
            long n;
            if (dryRun) {
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    n = rs.getLong(1);
                }
                return n;
            }
            n = ps.executeUpdate();
            if (n > 0) {
                try (Statement s = conn.createStatement()) {
                    s.execute("CHECKPOINT");   // give the space back to the file
                }
                LOG.info("Deleted {} {}", n, what);
            }
            return n;
        } catch (SQLException e) {
            throw new IllegalStateException("Could not delete the events: " + e.getMessage(), e);
        }
    }

    private static void bind(PreparedStatement ps, List<Object> args) throws SQLException {
        for (int i = 0; i < args.size(); i++) {
            ps.setObject(i + 1, args.get(i));
        }
    }

    // ---------------------------------------------------------------- per-user preferences
    /** A user's saved preference (for example "overview-layout"), or null. */
    public synchronized String pref(String user, String name) {
        try (PreparedStatement ps = conn.prepareStatement("SELECT value FROM prefs WHERE username = ? AND name = ?")) {
            ps.setString(1, user);
            ps.setString(2, name);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        } catch (SQLException e) {
            LOG.warn("reading preference {} failed: {}", name, e.getMessage());
            return null;
        }
    }

    public synchronized void savePref(String user, String name, String value) {
        try (PreparedStatement ps = conn.prepareStatement("INSERT OR REPLACE INTO prefs(username, name, value, updated) VALUES (?, ?, ?, ?)")) {
            ps.setString(1, user);
            ps.setString(2, name);
            ps.setString(3, value);
            ps.setLong(4, System.currentTimeMillis());
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("Could not save the preference: " + e.getMessage(), e);
        }
    }

    public synchronized void deletePref(String user, String name) {
        try (PreparedStatement ps = conn.prepareStatement("DELETE FROM prefs WHERE username = ? AND name = ?")) {
            ps.setString(1, user);
            ps.setString(2, name);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("Could not reset the preference: " + e.getMessage(), e);
        }
    }

    /** How many events each ignore rule absorbed in the window (rule id -> count). */
    public synchronized Map<String, Long> ignoredCounts(int hours) {
        flush();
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
        String sql = "INSERT OR REPLACE INTO alerts (id, instance, environment, rule_key, severity, status, title, detail, first_seen, "
                + "last_seen, last_notified, resolved_at, occurrences, suppressed_by, dismissed_by, dismissed_at, ack_by, ack_at) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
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
            ps.setString(15, a.getDismissedBy());
            setMs(ps, 16, a.getDismissedAt());
            ps.setString(17, a.getAckBy());
            setMs(ps, 18, a.getAckAt());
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
        a.setDismissedBy(rs.getString("dismissed_by"));
        a.setDismissedAt(instMs(rs, "dismissed_at"));
        a.setAckBy(rs.getString("ack_by"));
        a.setAckAt(instMs(rs, "ack_at"));
        return a;
    }

    // ---------------------------------------------------------------- deliveries (notify/DeliveryLog)

    /** One message to one recipient: delivered or not, and what happened. */
    public record Delivery(long ts, String instance, String ruleKey, String alertId, String kind, String recipient, String channel,
                           boolean ok, String message) { }

    public synchronized void saveDelivery(Delivery d) {
        try (PreparedStatement ps = conn.prepareStatement("INSERT INTO deliveries VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
            ps.setLong(1, d.ts());
            ps.setString(2, d.instance());
            ps.setString(3, d.ruleKey());
            ps.setString(4, d.alertId());
            ps.setString(5, d.kind());
            ps.setString(6, d.recipient());
            ps.setString(7, d.channel());
            ps.setBoolean(8, d.ok());
            ps.setString(9, d.message());
            ps.executeUpdate();
        } catch (SQLException e) {
            LOG.warn("delivery save failed: {}", e.getMessage());
        }
    }

    /** The deliveries of the last hours, newest first. */
    public synchronized List<Delivery> deliveries(int hours, int limit) {
        List<Delivery> out = new ArrayList<>();
        String sql = "SELECT * FROM deliveries WHERE ts >= ? ORDER BY ts DESC LIMIT " + Math.min(Math.max(limit, 1), 20000);
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, Instant.now().minus(Duration.ofHours(Math.max(1, hours))).toEpochMilli());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new Delivery(rs.getLong("ts"), rs.getString("instance"), rs.getString("rule_key"), rs.getString("alert_id"),
                            rs.getString("kind"), rs.getString("recipient"), rs.getString("channel"), rs.getBoolean("ok"), rs.getString("message")));
                }
            }
        } catch (SQLException e) {
            LOG.warn("delivery query failed: {}", e.getMessage());
        }
        return out;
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

    // ---------------------------------------------------------------- archive reads (Full edition)
    /** Rows of a table with ts after the watermark, oldest first: samples or events. */
    public synchronized List<Object[]> rowsSince(String table, long afterTs, int limit) {
        flush();
        if (!table.equals("samples") && !table.equals("events")) {
            throw new IllegalArgumentException(table);
        }
        List<Object[]> out = new ArrayList<>();
        String sql = "SELECT * FROM " + table + " WHERE ts > ? ORDER BY ts LIMIT " + Math.max(1, limit);
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, afterTs);
            try (ResultSet rs = ps.executeQuery()) {
                int n = rs.getMetaData().getColumnCount();
                while (rs.next()) {
                    Object[] row = new Object[n];
                    for (int i = 0; i < n; i++) {
                        row[i] = rs.getObject(i + 1);
                    }
                    out.add(row);
                }
            }
        } catch (SQLException e) {
            LOG.warn("archive read failed: {}", e.getMessage());
        }
        return out;
    }

    /** Alerts whose last_seen or resolved_at moved after the watermark. */
    public synchronized List<Alert> alertsChangedSince(long afterTs) {
        List<Alert> out = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT * FROM alerts WHERE last_seen > ? OR resolved_at > ? ORDER BY last_seen LIMIT 5000")) {
            ps.setLong(1, afterTs);
            ps.setLong(2, afterTs);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(readAlert(rs));
                }
            }
        } catch (SQLException e) {
            LOG.warn("archive alert read failed: {}", e.getMessage());
        }
        return out;
    }

    // ---------------------------------------------------------------- housekeeping
    public synchronized void purge(Duration retention) {
        purge(retention, retention);
    }

    /** Removes what is older than {@code retention}; the audit trail is kept for {@code auditRetention} (at least as long). */
    public synchronized void purge(Duration retention, Duration auditRetention) {
        flush();
        rollUp();
        long cutoff = Instant.now().minus(retention).toEpochMilli();
        Duration keepAudit = auditRetention == null || auditRetention.compareTo(retention) < 0 ? retention : auditRetention;
        long auditCutoff = Instant.now().minus(keepAudit).toEpochMilli();
        try (PreparedStatement r = conn.prepareStatement("DELETE FROM samples_1m WHERE ts < ?")) {
            r.setLong(1, cutoff);
            r.executeUpdate();
        } catch (SQLException e) {
            LOG.warn("purge of rolled-up samples failed: {}", e.getMessage());
        }
        try (PreparedStatement a = conn.prepareStatement("DELETE FROM samples WHERE ts < ?");
             PreparedStatement b = conn.prepareStatement("DELETE FROM events WHERE ts < ? AND (source IS DISTINCT FROM '" + AUDIT + "' OR ts < ?)");
             PreparedStatement c = conn.prepareStatement("DELETE FROM alerts WHERE status NOT IN ('OPEN', 'DISMISSED') AND last_seen < ?");
             PreparedStatement d = conn.prepareStatement("DELETE FROM deliveries WHERE ts < ?");
             // AI proposals already decided (pending ones wait for a person)
             PreparedStatement p = conn.prepareStatement("DELETE FROM proposals WHERE status <> 'PENDING' AND ts < ?")) {
            a.setLong(1, cutoff);
            b.setLong(1, cutoff);
            b.setLong(2, auditCutoff);
            c.setLong(1, cutoff);
            d.setLong(1, cutoff);
            p.setLong(1, cutoff);
            int n = a.executeUpdate() + b.executeUpdate() + c.executeUpdate() + d.executeUpdate() + p.executeUpdate();
            if (n > 0) {
                LOG.info("Purged {} rows older than {}", n, retention);
                try (Statement cp = conn.createStatement()) {
                    cp.execute("CHECKPOINT");
                }
            }
        } catch (SQLException e) {
            LOG.warn("purge failed: {}", e.getMessage());
        }
    }

    /** Raw samples older than obs.store.raw-retention become one-minute averages. */
    private void rollUp() {
        Duration raw = config.get().getStore().getRawRetention();
        if (raw == null || raw.isZero() || raw.isNegative()) {
            return;
        }
        long cutoff = (Instant.now().minus(raw).toEpochMilli() / 60_000L) * 60_000L;
        try {
            conn.setAutoCommit(false);
            try (PreparedStatement ins = conn.prepareStatement("INSERT INTO samples_1m SELECT (ts // 60000) * 60000, instance, metric, subject, AVG(value) "
                    + "FROM samples WHERE ts < ? GROUP BY 1, 2, 3, 4");
                 PreparedStatement del = conn.prepareStatement("DELETE FROM samples WHERE ts < ?")) {
                ins.setLong(1, cutoff);
                int n = ins.executeUpdate();
                del.setLong(1, cutoff);
                int d = del.executeUpdate();
                if (d > 0) {
                    LOG.info("Rolled up {} raw samples into {} one-minute averages", d, n);
                }
            }
            conn.commit();
        } catch (SQLException e) {
            LOG.warn("roll-up failed: {}", e.getMessage());
            try {
                conn.rollback();
            } catch (SQLException ignored) {
                // nothing more to do
            }
        } finally {
            try {
                conn.setAutoCommit(true);
            } catch (SQLException ignored) {
                // closing
            }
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
