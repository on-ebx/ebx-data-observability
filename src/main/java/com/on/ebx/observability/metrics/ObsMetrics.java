package com.on.ebx.observability.metrics;

import com.on.ebx.observability.collect.Snapshot;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tags;
import org.springframework.stereotype.Component;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Publishes the collected state as Micrometer metrics, so Prometheus /
 * Grafana and any OTLP backend see the same numbers as the live dashboard.
 * All metric names start with ebx_obs_. A value no longer published (a removed environment, data source or table) is
 * removed from the registry, so it neither stays in Prometheus nor holds memory.
 */
@Component
public class ObsMetrics {

    private static final class Holder {
        volatile double value = Double.NaN;
        Meter meter;
    }

    private final MeterRegistry registry;
    /** environment id -> metric name and tags -> its gauge */
    private final Map<String, Map<String, Holder>> gauges = new ConcurrentHashMap<>();

    public ObsMetrics(MeterRegistry registry) {
        this.registry = registry;
    }

    public void publish(Snapshot s) {
        Round r = new Round(s.getId());
        Tags t = Tags.of("instance", s.getId(), "environment", nz(s.getEnvironment()));
        r.gauge("ebx.obs.up", t, "UP".equals(s.getHealth().status()) ? 1 : 0);
        // 1 while a DR environment waits in standby (ebx_obs_up is then 0, as it does not serve)
        r.gauge("ebx.obs.standby", t, "STANDBY".equals(s.getHealth().status()) ? 1 : 0);
        // 1 while EBX starts (its JVM runs, EBX does not answer yet, within obs.thresholds.startup-grace)
        r.gauge("ebx.obs.starting", t, "STARTING".equals(s.getHealth().status()) ? 1 : 0);
        // the disks of EBX: kind=repository (ebx.repository.directory) or logs (the EBX log folder)
        for (Snapshot.Disk d : s.getDisks()) {
            Tags k = t.and("kind", d.kind());
            if (d.usedPercent() != null) {
                r.gauge("ebx.obs.disk.used.percent", k, d.usedPercent());
            }
            if (d.freeMb() != null) {
                r.gauge("ebx.obs.disk.free.mb", k, d.freeMb());
            }
            if (d.readMs() != null) {
                r.gauge("ebx.obs.disk.read.ms", k, d.readMs());
            }
            if (d.writeMs() != null) {
                r.gauge("ebx.obs.disk.write.ms", k, d.writeMs());
            }
        }
        Snapshot.Ebx ebx = s.getEbx();
        if (ebx != null && ebx.license() != null && ebx.license().daysLeft() != null) {
            r.gauge("ebx.obs.license.days.left", t, ebx.license().daysLeft());
        }
        if (ebx != null && ebx.startups() != null) {
            r.gaugeIf("ebx.obs.startup.seconds", t, ebx.startups().lastSeconds());
            r.gaugeIf("ebx.obs.startup.average.seconds", t, ebx.startups().averageSeconds());
        }
        Snapshot.Threads th = s.getThreads();
        if (th != null && th.checked()) {
            r.gauge("ebx.obs.threads.stuck", t, th.stuck().size());
            r.gauge("ebx.obs.threads.blocked", t, th.blocked());
        }
        // the database connections per data source (both editions); waiting: threads waiting for a pool connection
        Snapshot.Connections cs = s.getConnections();
        if (cs != null) {
            r.gauge("ebx.obs.db.connections.waiting", t, cs.waiting());
            for (Snapshot.DataSourceUse d : cs.dataSources()) {
                Tags dt = t.and("datasource", d.name());
                if (d.pool() != null) {
                    r.gaugeIf("ebx.obs.db.pool.active", dt, d.pool().active() == null ? null : d.pool().active().doubleValue());
                    r.gaugeIf("ebx.obs.db.pool.max", dt, d.pool().max() == null ? null : d.pool().max().doubleValue());
                }
                Snapshot.Sessions ss = d.sessions();
                if (ss != null && "OK".equals(ss.status()) && d.sharedWith() == null) {
                    r.gauge("ebx.obs.db.connections.active", dt, ss.active());
                    r.gauge("ebx.obs.db.connections.idle", dt, ss.idle());
                    r.gauge("ebx.obs.db.connections.stale", dt, ss.stale());
                    r.gauge("ebx.obs.db.connections.idle.in.transaction", dt, ss.idleInTransaction());
                }
            }
        }
        Snapshot.HeapForecast hf = s.getHeapForecast();
        if (hf != null && hf.hoursToFull() != null) {
            r.gauge("ebx.obs.heap.full.hours", t, hf.hoursToFull());
        }
        Snapshot.Reclaim rc = s.getReclaim();
        if (rc != null && rc.reclaimableMb() != null) {
            r.gauge("ebx.obs.db.reclaimable.mb", t, rc.reclaimableMb());
        }
        r.gauge("ebx.obs.health.latency.ms", t, s.getHealth().latencyMs());
        if (!"OFF".equals(s.getDatabase().status())) {
            Tags dt = t.and("database", nz(s.getDatabase().product()));
            r.gauge("ebx.obs.db.up", dt, "UP".equals(s.getDatabase().status()) ? 1 : 0);
            r.gauge("ebx.obs.db.latency.ms", dt, s.getDatabase().latencyMs());
        }
        if (s.getLogs().heartbeatMs() != null) {
            r.gauge("ebx.obs.db.heartbeat.ms", t, s.getLogs().heartbeatMs());
        }
        if (s.getLogs().enabled()) {
            r.gauge("ebx.obs.log.errors", t, s.getLogs().errors());
            r.gauge("ebx.obs.log.warnings", t, s.getLogs().warnings());
            r.gauge("ebx.obs.log.ignored", t, s.getLogs().ignored());
        }
        for (Snapshot.TableCheck c : s.getChecks()) {
            Tags ct = t.and("dataspace", c.dataspace(), "dataset", c.dataset(), "table", c.table());
            if (c.rows() != null) {
                r.gauge("ebx.obs.table.rows", ct, c.rows());
            }
            if (c.ageSeconds() != null) {
                r.gauge("ebx.obs.table.age.seconds", ct, c.ageSeconds());
            }
            r.gauge("ebx.obs.table.ok", ct, "OK".equals(c.status()) ? 1 : 0);
        }
        Snapshot.Jvm j = s.getJvm();
        if (j != null && "OK".equals(j.status())) {
            r.gaugeIf("ebx.obs.jvm.heap.used.mb", t, j.heapUsedMb());
            r.gaugeIf("ebx.obs.jvm.heap.max.mb", t, j.heapMaxMb());
            r.gaugeIf("ebx.obs.jvm.heap.percent", t, j.heapPercent());
            r.gaugeIf("ebx.obs.jvm.oldgen.after.gc.percent", t, j.oldGenAfterGcPercent());
            r.gaugeIf("ebx.obs.jvm.nonheap.used.mb", t, j.nonHeapUsedMb());
            r.gaugeIf("ebx.obs.jvm.gc.time.percent", t, j.gcTimePercent());
            r.gaugeIf("ebx.obs.jvm.cpu.percent", t, j.cpuPercent());
            r.gaugeIf("ebx.obs.jvm.threads", t, j.threads() == null ? null : j.threads().doubleValue());
            r.gaugeIf("ebx.obs.jvm.deadlocked.threads", t, j.deadlocked() == null ? null : j.deadlocked().doubleValue());
            r.gaugeIf("ebx.obs.jvm.uptime.seconds", t, j.uptimeSeconds() == null ? null : j.uptimeSeconds().doubleValue());
            r.gaugeIf("ebx.obs.tomcat.busy.threads", t, j.tomcatBusyThreads() == null ? null : j.tomcatBusyThreads().doubleValue());
            r.gaugeIf("ebx.obs.tomcat.max.threads", t, j.tomcatMaxThreads() == null ? null : j.tomcatMaxThreads().doubleValue());
        }
        if (j != null) {
            r.gauge("ebx.obs.jmx.up", t, "OK".equals(j.status()) ? 1 : 0);
        }
        Snapshot.Tomcat tc = s.getTomcat();
        if (tc != null && tc.enabled()) {
            r.gauge("ebx.obs.tomcat.log.errors", t, tc.errors());
            r.gauge("ebx.obs.tomcat.requests", t, tc.requests());
            r.gauge("ebx.obs.tomcat.http.5xx", t, tc.errors5xx());
            r.gauge("ebx.obs.tomcat.http.4xx", t, tc.errors4xx());
            r.gaugeIf("ebx.obs.tomcat.avg.response.ms", t, tc.avgResponseMs());
        }
        Snapshot.DeepDatabase dd = s.getDeepDatabase();
        if (dd != null && "OK".equals(dd.status())) {
            r.gaugeIf("ebx.obs.db.connections", t, dd.connections() == null ? null : dd.connections().doubleValue());
            r.gaugeIf("ebx.obs.db.max.connections", t, dd.maxConnections() == null ? null : dd.maxConnections().doubleValue());
            r.gaugeIf("ebx.obs.db.long.queries", t, dd.longQueries() == null ? null : dd.longQueries().doubleValue());
            r.gaugeIf("ebx.obs.db.blocked.sessions", t, dd.blockedSessions() == null ? null : dd.blockedSessions().doubleValue());
            r.gaugeIf("ebx.obs.db.size.mb", t, dd.sizeMb());
        }
        r.gauge("ebx.obs.alerts.open", t.and("severity", "critical"), s.getOpenCritical());
        r.gauge("ebx.obs.alerts.open", t.and("severity", "warning"), s.getOpenWarning());
        r.finish();
    }

    /** Removes the metrics of an environment removed from the settings. */
    public void forget(String id) {
        Map<String, Holder> mine = gauges.remove(id);
        if (mine != null) {
            mine.values().forEach(h -> registry.remove(h.meter));
        }
    }

    /** Number of metrics kept for an environment (tests). */
    int count(String id) {
        Map<String, Holder> mine = gauges.get(id);
        return mine == null ? 0 : mine.size();
    }

    /** One publication of an environment: the gauges it sets; those it no longer sets are removed at the end. */
    private final class Round {
        private final Map<String, Holder> mine;
        private final Set<String> seen = new HashSet<>();

        Round(String id) {
            this.mine = gauges.computeIfAbsent(id, k -> new ConcurrentHashMap<>());
        }

        void gaugeIf(String name, Tags tags, Double value) {
            if (value != null) {
                gauge(name, tags, value);
            }
        }

        void gauge(String name, Tags tags, double value) {
            String key = name + tags;
            seen.add(key);
            Holder h = mine.computeIfAbsent(key, k -> {
                Holder nh = new Holder();
                nh.meter = Gauge.builder(name, nh, x -> x.value).tags(tags).register(registry);
                return nh;
            });
            h.value = value;
        }

        void finish() {
            mine.entrySet().removeIf(e -> {
                if (seen.contains(e.getKey())) {
                    return false;
                }
                registry.remove(e.getValue().meter);
                return true;
            });
        }
    }

    private static String nz(String s) {
        return s == null ? "unknown" : s;
    }
}
