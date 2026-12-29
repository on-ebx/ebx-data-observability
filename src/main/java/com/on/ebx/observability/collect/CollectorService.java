package com.on.ebx.observability.collect;

import com.on.ebx.observability.alert.Alert;
import com.on.ebx.observability.alert.AlertEngine;
import com.on.ebx.observability.alert.IgnoreRuleService;
import com.on.ebx.observability.config.ConfigService;
import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.failover.FailoverService;
import com.on.ebx.observability.full.FullEdition;
import com.on.ebx.observability.metrics.ObsMetrics;
import com.on.ebx.observability.store.ObsStore;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.DependsOn;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Runs one collection cycle per interval: every enabled EBX environment
 * is checked in parallel, results are stored, published as metrics, and
 * passed to the alert engine.
 */
@Service
// passwords are encrypted (and the master key made) before the first check reads them
@DependsOn("secretsGuard")
public class CollectorService {

    private static final Logger LOG = LoggerFactory.getLogger(CollectorService.class);

    private final ConfigService config;
    private final Probes probes;
    private final LogTailer logs;
    private final ObsStore store;
    private final IgnoreRuleService ignore;
    private final AlertEngine alerts;
    private final ObsMetrics metrics;
    private final JmxProbe jmx;
    private final FullEdition full;
    private final FailoverService failover;
    /** A check under way: when it started, the step it is in, and its thread (to see where it waits). */
    static final class Running {
        final long started = System.currentTimeMillis();
        volatile String step = "starting";
        volatile Thread thread;
        volatile boolean reported;
    }
    /** environment id -> its check under way; at most one at a time per environment */
    private final Map<String, Running> busy = new ConcurrentHashMap<>();
    private static final ThreadLocal<Running> CURRENT = new ThreadLocal<>();
    private final Map<String, Long> lastData = new ConcurrentHashMap<>();
    private final Map<String, Long> lastDetail = new ConcurrentHashMap<>();

    private final Map<String, Snapshot> latest = new ConcurrentHashMap<>();
    /** The environment ids of the previous cycle: one no longer set is forgotten. */
    private Set<String> known = Set.of();
    /** Told the id of an environment removed from the settings (other services keeping something per environment). */
    private final List<Consumer<String>> forgetListeners = new CopyOnWriteArrayList<>();
    private final ScheduledExecutorService loop = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "obs-collector");
        t.setDaemon(true);
        return t;
    });
    private final ExecutorService workers;
    private final AtomicBoolean manualRunning = new AtomicBoolean();
    private volatile Instant lastPurge = Instant.EPOCH;
    private volatile Instant lastCycle;

    private final DiskProbe disks;
    /** EBX's license and start-up times, from kernel.log */
    private final EbxKernelLog kernel;
    /** Where the memory left after garbage collection is heading */
    private final ConnectionWatch connections;
    private final FileReads files;
    private final HeapForecast heapForecast;

    public CollectorService(ConfigService config, Probes probes, LogTailer logs, ObsStore store,
                            IgnoreRuleService ignore, AlertEngine alerts, ObsMetrics metrics, JmxProbe jmx,
                            FullEdition full, FailoverService failover, DiskProbe disks, EbxKernelLog kernel, HeapForecast heapForecast,
                            ConnectionWatch connections, FileReads files) {
        this.connections = connections;
        this.files = files;
        this.failover = failover;
        this.disks = disks;
        this.kernel = kernel;
        this.heapForecast = heapForecast;
        int threads = Math.max(1, Math.min(64, config.get().getWorkers()));
        AtomicInteger n = new AtomicInteger();
        this.workers = Executors.newFixedThreadPool(threads, r -> {
            Thread t = new Thread(r, "obs-probe-" + n.incrementAndGet());
            t.setDaemon(true);
            return t;
        });
        this.jmx = jmx;
        this.full = full;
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
            runCycle(false);
        } catch (Exception | LinkageError t) {
            // the loop must go on: the next cycle is scheduled below whatever happened (out of memory ends the JVM)
            LOG.error("Collection cycle failed", t);
        } finally {
            Duration interval = config.get().getInterval();
            long ms = interval == null ? 5000 : Math.max(1000, interval.toMillis());
            if (!loop.isShutdown()) {
                loop.schedule(this::scheduledCycle, ms, TimeUnit.MILLISECONDS);
            }
        }
    }

    /** Runs one cycle now and waits for it (the "Check now" button and the tests). */
    public void runCycle() {
        runCycle(true, true);
    }

    /** "Check now": runs at most one forced cycle at a time; false when one is already running. */
    public boolean runManualCycle() {
        if (!manualRunning.compareAndSet(false, true)) {
            return false;
        }
        try {
            runCycle(true, true);
            return true;
        } finally {
            manualRunning.set(false);
        }
    }

    public void runCycle(boolean wait) {
        runCycle(wait, false);
    }

    /**
     * One platform cycle. An environment whose previous collection is still running is
     * skipped, so a slow EBX never gets overlapping checks from this service.
     */
    public synchronized void runCycle(boolean wait, boolean force) {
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
                jmx.reset(in.getId());   // a disabled environment keeps no JMX connection open
                continue;
            }
            Running now = new Running();
            Running before = busy.putIfAbsent(in.getId(), now);
            if (before != null) {
                watchdog(cfg, in, before);
                continue;
            }
            running.add(workers.submit(() -> {
                now.thread = Thread.currentThread();
                CURRENT.set(now);
                try {
                    collect(cfg, in, force);
                } catch (Exception | LinkageError t) {
                    // one environment never stops the others (a JMX client class missing is a LinkageError)
                    LOG.warn("Collection of {} failed: {}", in.getId(), t.toString());
                } finally {
                    CURRENT.remove();
                    busy.remove(in.getId(), now);
                }
            }));
        }
        if (wait) {
            long deadline = System.currentTimeMillis() + 120_000;
            for (Future<?> f : running) {
                try {
                    f.get(Math.max(1, deadline - System.currentTimeMillis()), TimeUnit.MILLISECONDS);
                } catch (Exception e) {
                    LOG.warn("A collection task did not finish: {}", e.toString());
                }
            }
        }
        // an environment removed from the settings: its connection and what was kept for it go, so nothing grows over time
        Set<String> gone = new HashSet<>(known);
        gone.addAll(latest.keySet());
        gone.removeAll(ids);
        gone.forEach(this::forget);
        known = Set.copyOf(ids);
        if (cfg.isFullEdition()) {
            full.afterCycle(cfg, latest());
        }
        alerts.retire(ids);
        lastCycle = Instant.now();
        if (lastPurge.plus(Duration.ofHours(1)).isBefore(lastCycle)) {
            store.purge(cfg.getStore().getRetention(), cfg.getStore().getAuditRetention());
            lastPurge = lastCycle;
        }
    }

    /** Calls the listener with the id of each environment removed from the settings. */
    public void onForget(Consumer<String> listener) {
        forgetListeners.add(listener);
    }

    /** Forgets an environment removed from the settings: its connections and everything kept for it. */
    private void forget(String id) {
        jmx.forget(id);
        heapForecast.forget(id);
        connections.forget(id);
        disks.forget(id);
        files.forget(id);
        kernel.forget(id);
        logs.forget(id);
        probes.forget(id);
        metrics.forget(id);
        lastData.remove(id);
        lastDetail.remove(id);
        latest.remove(id);
        for (Consumer<String> l : forgetListeners) {
            try {
                l.accept(id);
            } catch (RuntimeException e) {
                LOG.warn("Could not forget {} everywhere: {}", id, e.toString());
            }
        }
    }

    /**
     * A check that has not finished for much longer than its timeouts allow is stuck (for example on a Java process
     * that stopped answering). Its environment would otherwise keep showing the last result, however old, and never
     * be checked again. So: the card says so (STALE, with the step it waits on), the place it waits is logged once,
     * its JMX connection is closed and the thread interrupted to free it; if it still does not end, it is abandoned
     * (its late result is ignored) and the next cycle starts a new check. A check still waiting for a free thread (the
     * others stuck) is never abandoned: a new one would only queue behind it.
     */
    private void watchdog(ObsConfig cfg, ObsConfig.Instance in, Running r) {
        long timeout = in.getTimeout() == null ? 10_000 : in.getTimeout().toMillis();
        long interval = cfg.getInterval() == null ? 5_000 : cfg.getInterval().toMillis();
        long stuckAfter = Math.max(120_000, 6 * timeout + interval);
        long age = System.currentTimeMillis() - r.started;
        if (age < stuckAfter) {
            return;
        }
        String what = "The check has not finished for " + (age / 60_000) + " min (waiting on: " + r.step + "); this result is from the previous check.";
        Snapshot shown = latest.get(in.getId());
        if (shown != null) {
            shown.setStuck(what);
            shown.setOverall("STALE");
        }
        if (!r.reported) {
            r.reported = true;
            Thread t = r.thread;
            StringBuilder where = new StringBuilder();
            if (t != null) {
                StackTraceElement[] st = t.getStackTrace();
                for (int i = 0; i < Math.min(st.length, 25); i++) {
                    where.append("\n    at ").append(st[i]);
                }
            }
            LOG.warn("The check of {} is stuck for {} s in '{}': closing its JMX connection and interrupting it.{}", in.getId(), age / 1000, r.step, where);
            store.event(in.getId(), "service", "collector", "WARN", "The check of " + in.displayName() + " was stuck for " + (age / 1000)
                    + " s in " + r.step + "; it was interrupted and is started again.", null, Instant.now());
            jmx.reset(in.getId());
            if (t != null) {
                t.interrupt();
            }
        } else if (r.thread != null && age > stuckAfter + 60_000 && busy.remove(in.getId(), r)) {
            LOG.warn("The check of {} still does not end after {} s; it is abandoned and a new check starts.", in.getId(), age / 1000);
            jmx.reset(in.getId());
        }
    }

    private <T> T timed(Snapshot s, String name, Supplier<T> check) {
        Running r = CURRENT.get();
        if (r != null) {
            r.step = name;
        }
        long t0 = System.nanoTime();
        try {
            return check.get();
        } finally {
            long ns = System.nanoTime() - t0;
            s.getTimings().put(name, ns / 1_000_000);
            s.getTimingsMicros().put(name, ns / 1_000);
        }
    }

    /**
     * The checks slower than {@code slow}. While EBX is starting its health request waits until it gives up: that is
     * expected, so it is not reported as a slow check.
     */
    static Map<String, Long> slowChecks(Map<String, Long> timings, Duration slow, boolean starting) {
        Map<String, Long> out = new LinkedHashMap<>();
        timings.forEach((k, v) -> {
            if (v > slow.toMillis() && !(starting && HEALTH_CHECK.equals(k))) {
                out.put(k, v);
            }
        });
        return out;
    }

    /** Name of the EBX health check in the timings (and in "slow check" warnings). */
    static final String HEALTH_CHECK = "EBX health";
    /** How long the health request waits for an EBX that was starting at the last check. */
    static final Duration STARTING_HEALTH_TIMEOUT = Duration.ofSeconds(3);

    /**
     * EBX does not answer but its JVM started less than {@code grace} ago: STARTING instead of down. Only an EBX that
     * cannot be reached, or answers 404 / 503 while its web applications deploy; an EBX that answered "stopped" or
     * "standby" keeps that status. After the grace time, the "down" text says EBX did not finish starting.
     */
    static Snapshot.Health startup(Snapshot.Health h, Snapshot.Jvm jvm, Duration grace) {
        boolean notAnswering = "UNREACHABLE".equals(h.status())
                || "DOWN".equals(h.status()) && (h.httpStatus() == 404 || h.httpStatus() == 503);
        if (!notAnswering || grace == null || grace.isZero() || jvm == null || !"OK".equals(jvm.status()) || jvm.uptimeSeconds() == null) {
            return h;
        }
        long up = jvm.uptimeSeconds();
        if (up < grace.toSeconds()) {
            return new Snapshot.Health(Probes.STARTING, h.httpStatus(), h.latencyMs(),
                    "EBX is starting: its JVM started " + human(up) + " ago (allowed: " + human(grace.toSeconds())
                            + ", obs.thresholds.startup-grace)");
        }
        if (up < 2 * grace.toSeconds()) {
            return new Snapshot.Health(h.status(), h.httpStatus(), h.latencyMs(),
                    "EBX did not finish starting: its JVM started " + human(up) + " ago" + (h.error() == null ? "" : ". " + h.error()));
        }
        return h;
    }

    /** 45 s, 3 min 12 s, 2 h 5 min: a length of time for the screens and events. */
    static String human(long seconds) {
        if (seconds < 60) {
            return seconds + " s";
        }
        if (seconds < 3600) {
            return seconds / 60 + " min" + (seconds % 60 == 0 ? "" : " " + seconds % 60 + " s");
        }
        return seconds / 3600 + " h" + (seconds % 3600 / 60 == 0 ? "" : " " + seconds % 3600 / 60 + " min");
    }

    /**
     * The EBX version: as EBX 6 writes it in each log line (6.2.3-hf-3), else the product version of kernel.log's
     * configuration block (EBX 5 writes a build number such as 1103:0032 in its lines, and 5.9.10 only there).
     */
    private String ebxVersion(ObsConfig.Instance in) {
        String v = logs.ebxVersion(in.getId());
        return v != null ? v : kernel.productVersion(in.getId());
    }

    private static boolean due(Map<String, Long> last, String id, Duration every) {
        Long at = last.get(id);
        return at == null || every == null || System.currentTimeMillis() - at >= every.toMillis();
    }

    void collect(ObsConfig cfg, ObsConfig.Instance in, boolean force) {
        long t0 = System.currentTimeMillis();
        boolean fullEdition = cfg.isFullEdition();
        Snapshot prev = latest.get(in.getId());
        Snapshot s = new Snapshot();
        s.setId(in.getId());
        s.setLabel(in.displayName());
        s.setEnvironment(in.getEnvironment());
        s.setBaseUrl(in.getBaseUrl());
        s.setEbxUrl(stripSlash(in.getBaseUrl()) + "/ebx/");
        s.setEdition(fullEdition ? "full" : "lite");

        List<AlertEngine.Candidate> extra = new ArrayList<>();
        // EBX was starting at the last check: a short wait is enough (it accepts the connection but answers only once
        // deployed), so the card refreshes at the usual pace instead of once per timeout
        boolean wasStarting = prev != null && prev.getHealth() != null && Probes.STARTING.equals(prev.getHealth().status());
        Snapshot.Health h = timed(s, HEALTH_CHECK, () -> wasStarting ? probes.health(in, STARTING_HEALTH_TIMEOUT) : probes.health(in));
        s.setHealth(h);
        if ("UP".equals(h.status()) && prev != null && prev.getHealth() != null && !"UP".equals(prev.getHealth().status())) {
            // EBX is back: it may have been upgraded, so ask again which REST services it has
            probes.forgetServiceAnswers(in.getId());
        }
        store.sample(in.getId(), "health_up", null, "UP".equals(h.status()) ? 1 : 0);
        boolean standby = Probes.STANDBY.equals(h.status());
        store.sample(in.getId(), "health_latency_ms", null, h.latencyMs());

        Snapshot.Database db = timed(s, "Repository database", () -> probes.database(in));
        s.setDatabase(db);
        if (!"OFF".equals(db.status())) {
            store.sample(in.getId(), "db_up", null, "UP".equals(db.status()) ? 1 : 0);
            store.sample(in.getId(), "db_latency_ms", null, db.latencyMs());
        }

        s.setEbx5(probes.isEbx5(in.getId()));
        boolean up = "UP".equals(h.status());
        // data health (EBX Data Observability only), on its own, slower interval
        if (fullEdition && probes.isEbx5(in.getId())) {
            // EBX 5.9 and 5.10 lack the REST services data health needs: no table is asked
            s.setChecks(new ArrayList<>());
            s.setDataNote(Probes.DATA_HEALTH_EBX5);
        } else if (fullEdition && standby) {
            s.setChecks(new ArrayList<>());
            s.setDataNote("Data health is checked on the active EBX: this DR environment is in standby.");
        } else if (fullEdition) {
            if (up && (force || prev == null || due(lastData, in.getId(), cfg.getDataInterval()))) {
                lastData.put(in.getId(), System.currentTimeMillis());
                List<Snapshot.TableCheck> checks = new ArrayList<>();
                for (ObsConfig.Check c : cfg.getChecks()) {
                    if (c.appliesTo(in.getId()) && c.getDataspace() != null && c.getDataset() != null && c.getTable() != null) {
                        checks.add(timed(s, "Data: " + c.getDataspace() + " " + c.getTable(), () -> probes.table(in, c)));
                    }
                }
                s.setChecks(checks);
                s.setDataCollectedAt(Instant.now());
            } else if (prev != null) {
                s.setChecks(prev.getChecks());
                s.setDataCollectedAt(prev.getDataCollectedAt());
            }
        }

        Snapshot.Logs logResult = timed(s, "EBX logs", () -> processLogs(cfg, in, extra));
        if (!ObsConfig.databaseMonitored(in) && logResult.heartbeatMs() != null) {
            // database monitoring is off: drop the repository heartbeat measured from persistence.log
            logResult = new Snapshot.Logs(logResult.enabled(), logResult.errors(), logResult.warnings(), logResult.ignored(),
                    null, logResult.lastError());
        }
        s.setLogs(logResult);
        s.setDisks(timed(s, "Disks", () -> disks.check(cfg, in, force)));
        s.setIndexes(disks.indexes(in));   // the last measure, at once: the walk of the folders runs in the background
        s.setFolderSizes(disks.folderSizes(in));
        // kernel.log, within a time limit (the folder may be a network share): the last figures while it does not answer
        Snapshot.Ebx before = prev == null ? null : prev.getEbx();
        s.setEbx(timed(s, "License and start-up", () -> files.within(in.getId() + "|kernel-log", FileReads.LIMIT,
                () -> Optional.ofNullable(logs.enabled(in) ? kernel.read(cfg, in) : null), first -> Optional.ofNullable(before)).orElse(null)));
        if (s.getLogs().heartbeatMs() != null) {
            store.sample(in.getId(), "db_heartbeat_ms", null, s.getLogs().heartbeatMs());
        }

        AppServer server = jmx.server(in);
        s.setAppServer(server.id());
        s.setAppServerName(server.label());
        s.setTomcat(timed(s, server.label() + " logs", () -> processTomcat(cfg, in, server, extra)));

        Snapshot.Jvm jvm = timed(s, "JMX", () -> jmx.read(in));
        s.setJvm(jvm);
        s.setHealth(startup(h, jvm, cfg.thresholdsInUse().getStartupGrace()));
        if ("UP".equals(h.status()) && prev != null && prev.getHealth() != null && Probes.STARTING.equals(prev.getHealth().status())
                && jvm.uptimeSeconds() != null) {
            store.event(in.getId(), "ebx", "health", "INFO", "EBX " + in.displayName() + " is up, " + human(jvm.uptimeSeconds())
                    + " after its JVM started", null, Instant.now());
        }
        AppServer seen = jmx.server(in);
        if (seen != server) {
            s.setAppServer(seen.id());
            s.setAppServerName(seen.label());
        }
        if ("OK".equals(jvm.status())) {
            sampleIf(in, "jvm_heap_percent", jvm.heapPercent());
            sampleIf(in, "jvm_heap_used_mb", jvm.heapUsedMb());
            sampleIf(in, "jvm_old_gen_after_gc_percent", jvm.oldGenAfterGcPercent());
            sampleIf(in, "jvm_gc_time_percent", jvm.gcTimePercent());
            sampleIf(in, "jvm_cpu_percent", jvm.cpuPercent());
            sampleIf(in, "jvm_threads", jvm.threads() == null ? null : jvm.threads().doubleValue());
            sampleIf(in, "tomcat_busy_threads", jvm.tomcatBusyThreads() == null ? null : jvm.tomcatBusyThreads().doubleValue());
            if (Boolean.TRUE.equals(jvm.restarted())) {
                store.event(in.getId(), "jmx", "jvm", "WARN", "The EBX JVM restarted (uptime went back to " + jvm.uptimeSeconds() + " s)", null, Instant.now());
            }
            // threads (stuck requests, long EBX tasks, locks), looked at once a minute; and where memory is heading
            ObsConfig.Thresholds th = cfg.thresholdsInUse();
            boolean restarted = Boolean.TRUE.equals(jvm.restarted());
            s.setThreads(timed(s, "Threads", () -> jmx.threads(in, th.getStuckThreadAfter(), th.getExpectedLongWork(), restarted)));
            if (s.getThreads() != null) {
                sampleIf(in, "jvm_stuck_threads", (double) s.getThreads().stuck().size());
            }
            s.setHeapForecast(heapForecast.update(in.getId(), jvm.oldGenAfterGcPercent(), System.currentTimeMillis(), restarted));
            s.setPlatform(jmx.platform(in, ebxVersion(in)));
            if (s.getPlatform() != null) {
                sampleIf(in, "machine_free_ram_mb", s.getPlatform().machineFreeRamMb());
            }
            if (fullEdition && cfg.getFull().getJmx().isEnabled()) {
                if (prev == null || due(lastDetail, in.getId(), cfg.getFull().getJmx().getInterval())) {
                    lastDetail.put(in.getId(), System.currentTimeMillis());
                    s.setJvmDetail(timed(s, "JMX details", () -> jmx.detail(in)));
                } else {
                    s.setJvmDetail(prev.getJvmDetail());
                }
            }
        } else if (ebxVersion(in) != null) {
            s.setPlatform(new Snapshot.Platform(ebxVersion(in), null, null, null, null, null, null, null, null,
                    null, null, null, null, null, null, null, null, null));
        }

        // the database connections per data source (both editions), looked at once a minute
        boolean jvmUp = "OK".equals(jvm.status());
        boolean dbUp = s.getDatabase() != null && "UP".equals(s.getDatabase().status());
        s.setConnections(timed(s, "Database connections", () -> connections.look(cfg, in, s.getThreads(), jvmUp, dbUp)));

        if (fullEdition) {
            timed(s, "Database details", () -> {
                full.collect(cfg, in, s, extra);
                return null;
            });
        }

        // report any single check that took longer than the configured limit (default 10 s)
        Duration slow = cfg.thresholdsInUse().getSlowCheck();
        if (slow != null) {
            for (Map.Entry<String, Long> t : slowChecks(s.getTimings(), slow, Probes.STARTING.equals(s.getHealth().status())).entrySet()) {
                extra.add(new AlertEngine.Candidate("slow-check:" + t.getKey(), Alert.Severity.WARNING,
                        t.getKey() + " check on " + in.getId() + " took " + String.format("%.1f", t.getValue() / 1000d) + " s",
                        "Limit " + slow.toSeconds() + " s (obs.thresholds.slow-check). The check gives up after the environment timeout, so EBX is never kept busy."));
            }
        }

        Running self = CURRENT.get();
        if (self != null && busy.get(in.getId()) != self) {
            return;   // abandoned as stuck (see watchdog): a newer check owns this environment, this late result is dropped
        }
        s.setCollectedAt(Instant.now());
        s.setCycleMs(System.currentTimeMillis() - t0);
        alerts.evaluate(cfg, in, s, extra);
        s.setAdvice(Advisor.advise(cfg, in, s));
        latest.put(in.getId(), s);
        if (LOG.isDebugEnabled()) {
            LOG.debug(checkLine(in, s));
        }
        metrics.publish(s);
        // acts only when this environment has a standby; follows an activation even when automatic failover is off
        failover.evaluate(cfg, in.getId(), latest());
    }

    private static String stripSlash(String u) {
        return u == null ? "" : (u.endsWith("/") ? u.substring(0, u.length() - 1) : u);
    }

    private void sampleIf(ObsConfig.Instance in, String metric, Double v) {
        if (v != null) {
            store.sample(in.getId(), metric, null, v);
        }
    }

    private record Counts(int errors, int warnings, int ignored, String lastError) { }

    /**
     * A log folder that did not answer within {@link FileReads#LIMIT} (a network share that dropped, say): nothing read
     * this time, said once in the events and the service log; its read ends, and is used, when the folder answers.
     */
    private LogTailer.Result stalled(ObsConfig.Instance in, boolean first, String what, String folder) {
        if (first) {
            String msg = "The " + what + " (" + folder + ") did not answer within " + FileReads.LIMIT.toSeconds()
                    + " s; the checks go on without it until it answers (a network share that dropped?).";
            LOG.warn("{} {}", in.logTag(), msg);
            store.event(in.getId(), "log-tailer", "service", "WARN", msg, null, Instant.now());
        }
        return new LogTailer.Result(List.of(), null, List.of(), null);
    }

    private Snapshot.Logs processLogs(ObsConfig cfg, ObsConfig.Instance in, List<AlertEngine.Candidate> extra) {
        LogTailer.Result r = files.within(in.getId() + "|ebx-logs", FileReads.LIMIT, () -> logs.enabled(in) ? logs.tail(in) : null,
                first -> stalled(in, first, "EBX log folder", in.getLogDir()));
        if (r == null) {
            return new Snapshot.Logs(false, 0, 0, 0, null, null);
        }
        Counts c = handle(cfg, in, r, extra, "log-errors:", "log-fatal:");
        return new Snapshot.Logs(true, c.errors(), c.warnings(), c.ignored(), r.maxHeartbeatMs(), c.lastError());
    }

    /** The application server's logs (Tomcat, JBoss or Liberty): errors, and requests from its access log. */
    private Snapshot.Tomcat processTomcat(ObsConfig cfg, ObsConfig.Instance in, AppServer server, List<AlertEngine.Candidate> extra) {
        LogTailer.Result r = files.within(in.getId() + "|server-logs", FileReads.LIMIT, () -> logs.serverLogsEnabled(in) ? logs.tailServer(in, server) : null,
                first -> stalled(in, first, server.label() + " log folder", in.getServer() == null ? null : in.getServer().getLogDir()));
        if (r == null) {
            return Snapshot.Tomcat.off();
        }
        Counts c = handle(cfg, in, r, extra, "tomcat-errors:", "tomcat-fatal:");
        LogTailer.Access a = r.access();
        if (a == null) {
            return new Snapshot.Tomcat(true, c.errors(), c.warnings(), 0, 0, 0, null, c.lastError());
        }
        double minutes = Math.max(1d / 60, (cfg.getInterval() == null ? 30 : cfg.getInterval().getSeconds()) / 60d);
        store.sample(in.getId(), "http_requests_per_min", null, a.requests() / minutes);
        store.sample(in.getId(), "http_5xx_per_min", null, a.errors5xx() / minutes);
        if (a.avgResponseMs() != null) {
            store.sample(in.getId(), "http_avg_response_ms", null, a.avgResponseMs());
        }
        int min = Math.max(1, cfg.thresholdsInUse().getHttpMinRequests());
        if (a.requests() >= min && 100d * a.errors5xx() / a.requests() > cfg.thresholdsInUse().getHttp5xxPercent()) {
            extra.add(new AlertEngine.Candidate("http-5xx", Alert.Severity.WARNING,
                    "EBX " + in.getId() + " returns server errors",
                    a.errors5xx() + " of " + a.requests() + " requests answered with HTTP 5xx since the last check"));
        }
        return new Snapshot.Tomcat(true, c.errors(), c.warnings(), a.requests(), a.errors5xx(), a.errors4xx(), a.avgResponseMs(), c.lastError());
    }

    private Counts handle(ObsConfig cfg, ObsConfig.Instance in, LogTailer.Result r, List<AlertEngine.Candidate> extra,
                          String errorsKey, String fatalKey) {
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
                        extra.add(new AlertEngine.Candidate(fatalKey + e.file(), Alert.Severity.CRITICAL,
                                "Fatal error in " + e.file() + " on " + in.getId(), firstLine(e.message())));
                    }
                }
            } else if ("WARN".equals(level)) {
                warnings++;
            }
        }
        int limit = Math.max(1, cfg.thresholdsInUse().getLogErrors());
        for (Map.Entry<String, Integer> fe : errorsByFile.entrySet()) {
            if (fe.getValue() >= limit) {
                extra.add(new AlertEngine.Candidate(errorsKey + fe.getKey(), Alert.Severity.WARNING,
                        fe.getValue() + " errors in " + fe.getKey() + " on " + in.getId(),
                        "Example: " + sampleByFile.get(fe.getKey())));
            }
        }
        return new Counts(errors, warnings, ignored, lastError == null ? null : firstLine(lastError));
    }

    private static String firstLine(String s) {
        if (s == null) {
            return null;
        }
        int nl = s.indexOf('\n');
        String l = nl >= 0 ? s.substring(0, nl) : s;
        return l.length() > 300 ? l.substring(0, 300) + "..." : l;
    }

    /** The debug line of one check: [env=ft "FT"] overall, EBX, database and memory, and how long it took. */
    static String checkLine(ObsConfig.Instance in, Snapshot s) {
        StringBuilder b = new StringBuilder("CHECK ").append(in.logTag()).append(" overall=").append(s.getOverall());
        if (s.getHealth() != null) {
            b.append(" ebx=").append(s.getHealth().status());
            if (s.getHealth().latencyMs() > 0) {
                b.append(' ').append(s.getHealth().latencyMs()).append(" ms");
            }
            if (s.getHealth().error() != null) {
                b.append(" (").append(s.getHealth().error()).append(')');
            }
        }
        if (s.getDatabase() != null) {
            b.append(" database=").append(s.getDatabase().status());
            if (s.getDatabase().error() != null) {
                b.append(" (").append(s.getDatabase().error()).append(')');
            }
        }
        if (s.getJvm() != null && s.getJvm().status() != null) {
            b.append(" jvm=").append(s.getJvm().status());
        }
        return b.append(" | took ").append(s.getCycleMs()).append(" ms").toString();
    }
}
