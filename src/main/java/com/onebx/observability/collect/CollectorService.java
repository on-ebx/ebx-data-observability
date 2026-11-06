package com.onebx.observability.collect;

import com.onebx.observability.alert.Alert;
import com.onebx.observability.alert.AlertEngine;
import com.onebx.observability.alert.IgnoreRuleService;
import com.onebx.observability.config.ConfigService;
import com.onebx.observability.config.ObsConfig;
import com.onebx.observability.metrics.ObsMetrics;
import com.onebx.observability.store.ObsStore;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Runs one collection cycle per interval: every enabled EBX environment
 * is checked in parallel, results are stored, published as metrics, and
 * passed to the alert engine.
 */
@Service
public class CollectorService {

    private static final Logger LOG = LoggerFactory.getLogger(CollectorService.class);

    private final ConfigService config;
    private final Probes probes;
    private final LogTailer logs;
    private final ObsStore store;
    private final IgnoreRuleService ignore;
    private final AlertEngine alerts;
    private final ObsMetrics metrics;

    private final Map<String, Snapshot> latest = new ConcurrentHashMap<>();
    private final ScheduledExecutorService loop = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "obs-collector");
        t.setDaemon(true);
        return t;
    });
    private final ExecutorService workers = Executors.newFixedThreadPool(8, r -> {
        Thread t = new Thread(r, "obs-probe");
        t.setDaemon(true);
        return t;
    });
    private volatile Instant lastPurge = Instant.EPOCH;
    private volatile Instant lastCycle;

    public CollectorService(ConfigService config, Probes probes, LogTailer logs, ObsStore store,
                            IgnoreRuleService ignore, AlertEngine alerts, ObsMetrics metrics) {
        this.config = config;
        this.probes = probes;
        this.logs = logs;
        this.store = store;
        this.ignore = ignore;
        this.alerts = alerts;
        this.metrics = metrics;
    }

    @PostConstruct
    void start() {
        loop.schedule(this::scheduledCycle, 3, TimeUnit.SECONDS);
    }

    @PreDestroy
    void stop() {
        loop.shutdownNow();
        workers.shutdownNow();
    }

    public Map<String, Snapshot> latest() {
        Map<String, Snapshot> ordered = new LinkedHashMap<>();
        for (ObsConfig.Instance in : config.get().getInstances()) {
            Snapshot s = latest.get(in.getId());
            if (s == null) {
                s = new Snapshot();
                s.setId(in.getId());
                s.setEnvironment(in.getEnvironment());
                s.setBaseUrl(in.getBaseUrl());
                s.setOverall(in.isEnabled() ? "UNKNOWN" : "DISABLED");
            }
            ordered.put(in.getId(), s);
        }
        return ordered;
    }

    public Snapshot latest(String id) {
        return latest.get(id);
    }

    public Instant lastCycle() {
        return lastCycle;
    }

    private void scheduledCycle() {
        try {
            runCycle();
        } catch (Throwable t) {
            LOG.error("Collection cycle failed", t);
        } finally {
            Duration interval = config.get().getInterval();
            long ms = interval == null ? 30000 : Math.max(5000, interval.toMillis());
            if (!loop.isShutdown()) {
                loop.schedule(this::scheduledCycle, ms, TimeUnit.MILLISECONDS);
            }
        }
    }

    /** Runs one cycle now (also used by the "Check now" button). */
    public synchronized void runCycle() {
        config.reloadIfChanged();
        ObsConfig cfg = config.get();
        Set<String> ids = new HashSet<>();
        List<Future<?>> running = new ArrayList<>();
        for (ObsConfig.Instance in : cfg.getInstances()) {
            if (in.getId() == null || in.getBaseUrl() == null) {
                continue;
            }
            ids.add(in.getId());
            if (!in.isEnabled()) {
                continue;
            }
            running.add(workers.submit(() -> collect(cfg, in)));
        }
        long intervalMs = cfg.getInterval() == null ? 30000 : cfg.getInterval().toMillis();
        long deadline = System.currentTimeMillis() + Math.max(60000, intervalMs * 2);
        for (Future<?> f : running) {
            try {
                f.get(Math.max(1, deadline - System.currentTimeMillis()), TimeUnit.MILLISECONDS);
            } catch (Exception e) {
                f.cancel(true);
                LOG.warn("A collection task did not finish: {}", e.toString());
            }
        }
        latest.keySet().retainAll(ids);
        alerts.retire(ids);
        lastCycle = Instant.now();
        if (lastPurge.plus(Duration.ofHours(1)).isBefore(lastCycle)) {
            store.purge(cfg.getStore().getRetention());
            lastPurge = lastCycle;
        }
    }

    void collect(ObsConfig cfg, ObsConfig.Instance in) {
        long t0 = System.currentTimeMillis();
        Snapshot s = new Snapshot();
        s.setId(in.getId());
        s.setEnvironment(in.getEnvironment());
        s.setBaseUrl(in.getBaseUrl());

        Snapshot.Health h = probes.health(in);
        s.setHealth(h);
        store.sample(in.getId(), "health_up", null, "UP".equals(h.status()) ? 1 : 0);
        store.sample(in.getId(), "health_latency_ms", null, h.latencyMs());

        Snapshot.Database db = probes.database(in);
        s.setDatabase(db);
        if (!"OFF".equals(db.status())) {
            store.sample(in.getId(), "db_up", null, "UP".equals(db.status()) ? 1 : 0);
            store.sample(in.getId(), "db_latency_ms", null, db.latencyMs());
        }

        boolean up = "UP".equals(h.status());
        if (up) {
            s.setScheduler(probes.scheduler(in));
            Snapshot.Workflow wf = probes.workflow(in);
            s.setWorkflow(wf);
            if ("OK".equals(wf.status())) {
                store.sample(in.getId(), "workflow_latency_ms", null, wf.latencyMs());
            }
            List<Snapshot.TableCheck> checks = new ArrayList<>();
            for (ObsConfig.Check c : cfg.getChecks()) {
                if (c.appliesTo(in.getId()) && c.getDataspace() != null && c.getDataset() != null && c.getTable() != null) {
                    checks.add(probes.table(in, c));
                }
            }
            s.setChecks(checks);
        } else {
            Snapshot prev = latest.get(in.getId());
            if (prev != null) {
                s.setChecks(prev.getChecks());
            }
        }

        List<AlertEngine.Candidate> extra = new ArrayList<>();
        s.setLogs(processLogs(cfg, in, extra));
        if (s.getLogs().heartbeatMs() != null) {
            store.sample(in.getId(), "db_heartbeat_ms", null, s.getLogs().heartbeatMs());
        }

        s.setCollectedAt(Instant.now());
        s.setCycleMs(System.currentTimeMillis() - t0);
        alerts.evaluate(cfg, in, s, extra);
        latest.put(in.getId(), s);
        metrics.publish(s);
    }

    private Snapshot.Logs processLogs(ObsConfig cfg, ObsConfig.Instance in, List<AlertEngine.Candidate> extra) {
        if (!logs.enabled(in)) {
            return new Snapshot.Logs(false, 0, 0, 0, null, null);
        }
        LogTailer.Result r = logs.tail(in);
        int errors = 0;
        int warnings = 0;
        int ignored = 0;
        String lastError = null;
        Map<String, Integer> errorsByFile = new LinkedHashMap<>();
        Map<String, String> sampleByFile = new LinkedHashMap<>();
        for (String note : r.notes()) {
            store.event(in.getId(), "log-tailer", "service", "WARN", note, null, Instant.now());
        }
        for (LogTailer.Entry e : r.entries()) {
            String level = e.level();
            IgnoreRuleService.Match m = ignore.match(in.getId(), in.getEnvironment(), e.file(), e.category(), e.message());
            String ignoredBy = null;
            boolean alertable = true;
            if (m != null) {
                if (m.downgrade()) {
                    level = "ERROR".equals(level) || "FATAL".equals(level) ? "WARN" : level;
                } else {
                    ignoredBy = m.ruleId();
                    alertable = false;
                    if (m.ignore()) {
                        ignored++;
                    }
                }
            }
            store.event(in.getId(), e.file(), e.category(), level, e.message(), ignoredBy, e.ts());
            if (m != null && m.ignore()) {
                continue;
            }
            if ("ERROR".equals(level) || "FATAL".equals(level)) {
                errors++;
                lastError = e.message();
                if (alertable) {
                    errorsByFile.merge(e.file(), 1, Integer::sum);
                    sampleByFile.putIfAbsent(e.file(), firstLine(e.message()));
                    if (e.message() != null && e.message().contains("OutOfMemoryError")) {
                        extra.add(new AlertEngine.Candidate("ebx-memory", Alert.Severity.CRITICAL,
                                "EBX " + in.getId() + " ran out of memory", firstLine(e.message())));
                    } else if ("FATAL".equals(level)) {
                        extra.add(new AlertEngine.Candidate("log-fatal:" + e.file(), Alert.Severity.CRITICAL,
                                "Fatal error in " + e.file() + " on " + in.getId(), firstLine(e.message())));
                    }
                }
            } else if ("WARN".equals(level)) {
                warnings++;
            }
        }
        int limit = Math.max(1, cfg.getThresholds().getLogErrors());
        for (Map.Entry<String, Integer> fe : errorsByFile.entrySet()) {
            if (fe.getValue() >= limit) {
                extra.add(new AlertEngine.Candidate("log-errors:" + fe.getKey(), Alert.Severity.WARNING,
                        fe.getValue() + " errors in " + fe.getKey() + " on " + in.getId(),
                        "Example: " + sampleByFile.get(fe.getKey())));
            }
        }
        return new Snapshot.Logs(true, errors, warnings, ignored, r.maxHeartbeatMs(), lastError == null ? null : firstLine(lastError));
    }

    private static String firstLine(String s) {
        if (s == null) {
            return null;
        }
        int nl = s.indexOf('\n');
        String l = nl >= 0 ? s.substring(0, nl) : s;
        return l.length() > 300 ? l.substring(0, 300) + "..." : l;
    }
}
