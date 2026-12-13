package com.on.ebx.observability.metrics;

import com.on.ebx.observability.collect.Snapshot;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tags;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Publishes the collected state as Micrometer metrics, so Prometheus /
 * Grafana and any OTLP backend see the same numbers as the live dashboard.
 * All metric names start with ebx_obs_.
 */
@Component
public class ObsMetrics {

    private static final class Holder {
        volatile double value = Double.NaN;
    }

    private final MeterRegistry registry;
    private final Map<String, Holder> gauges = new ConcurrentHashMap<>();

    public ObsMetrics(MeterRegistry registry) {
        this.registry = registry;
    }

    public void publish(Snapshot s) {
        Tags t = Tags.of("instance", s.getId(), "environment", nz(s.getEnvironment()));
        gauge("ebx.obs.up", t, "UP".equals(s.getHealth().status()) ? 1 : 0);
        // 1 while a DR environment waits in standby (ebx_obs_up is then 0, as it does not serve)
        gauge("ebx.obs.standby", t, "STANDBY".equals(s.getHealth().status()) ? 1 : 0);
        // 1 while EBX starts (its JVM runs, EBX does not answer yet, within obs.thresholds.startup-grace)
        gauge("ebx.obs.starting", t, "STARTING".equals(s.getHealth().status()) ? 1 : 0);
        // the disks of EBX: kind=repository (ebx.repository.directory) or logs (the EBX log folder)
        for (Snapshot.Disk d : s.getDisks()) {
            Tags k = t.and("kind", d.kind());
            if (d.usedPercent() != null) {
                gauge("ebx.obs.disk.used.percent", k, d.usedPercent());
            }
            if (d.freeMb() != null) {
                gauge("ebx.obs.disk.free.mb", k, d.freeMb());
            }
            if (d.readMs() != null) {
                gauge("ebx.obs.disk.read.ms", k, d.readMs());
            }
            if (d.writeMs() != null) {
                gauge("ebx.obs.disk.write.ms", k, d.writeMs());
            }
        }
        Snapshot.Ebx ebx = s.getEbx();
        if (ebx != null && ebx.license() != null && ebx.license().daysLeft() != null) {
            gauge("ebx.obs.license.days.left", t, ebx.license().daysLeft());
        }
        if (ebx != null && ebx.startups() != null) {
            gaugeIf("ebx.obs.startup.seconds", t, ebx.startups().lastSeconds());
            gaugeIf("ebx.obs.startup.average.seconds", t, ebx.startups().averageSeconds());
        }
        Snapshot.Threads th = s.getThreads();
        if (th != null && th.checked()) {
            gauge("ebx.obs.threads.stuck", t, th.stuck().size());
            gauge("ebx.obs.threads.blocked", t, th.blocked());
        }
        // the database connections per data source (both editions); waiting: threads waiting for a pool connection
        Snapshot.Connections cs = s.getConnections();
        if (cs != null) {
            gauge("ebx.obs.db.connections.waiting", t, cs.waiting());
            for (Snapshot.DataSourceUse d : cs.dataSources()) {
                Tags dt = t.and("datasource", d.name());
                if (d.pool() != null) {
                    gaugeIf("ebx.obs.db.pool.active", dt, d.pool().active() == null ? null : d.pool().active().doubleValue());
                    gaugeIf("ebx.obs.db.pool.max", dt, d.pool().max() == null ? null : d.pool().max().doubleValue());
                }
                Snapshot.Sessions ss = d.sessions();
                if (ss != null && "OK".equals(ss.status()) && d.sharedWith() == null) {
                    gauge("ebx.obs.db.connections.active", dt, ss.active());
                    gauge("ebx.obs.db.connections.idle", dt, ss.idle());
                    gauge("ebx.obs.db.connections.stale", dt, ss.stale());
                    gauge("ebx.obs.db.connections.idle.in.transaction", dt, ss.idleInTransaction());
                }
            }
        }
        Snapshot.HeapForecast hf = s.getHeapForecast();
        if (hf != null && hf.hoursToFull() != null) {
            gauge("ebx.obs.heap.full.hours", t, hf.hoursToFull());
        }
        Snapshot.Reclaim rc = s.getReclaim();
        if (rc != null && rc.reclaimableMb() != null) {
            gauge("ebx.obs.db.reclaimable.mb", t, rc.reclaimableMb());
        }
        gauge("ebx.obs.health.latency.ms", t, s.getHealth().latencyMs());
        if (!"OFF".equals(s.getDatabase().status())) {
            Tags dt = t.and("database", nz(s.getDatabase().product()));
            gauge("ebx.obs.db.up", dt, "UP".equals(s.getDatabase().status()) ? 1 : 0);
            gauge("ebx.obs.db.latency.ms", dt, s.getDatabase().latencyMs());
        }
        if (s.getLogs().heartbeatMs() != null) {
            gauge("ebx.obs.db.heartbeat.ms", t, s.getLogs().heartbeatMs());
        }
        if (s.getLogs().enabled()) {
            gauge("ebx.obs.log.errors", t, s.getLogs().errors());
            gauge("ebx.obs.log.warnings", t, s.getLogs().warnings());
            gauge("ebx.obs.log.ignored", t, s.getLogs().ignored());
        }
        for (Snapshot.TableCheck c : s.getChecks()) {
            Tags ct = t.and("dataspace", c.dataspace(), "dataset", c.dataset(), "table", c.table());
            if (c.rows() != null) {
                gauge("ebx.obs.table.rows", ct, c.rows());
            }
            if (c.ageSeconds() != null) {
                gauge("ebx.obs.table.age.seconds", ct, c.ageSeconds());
            }
            gauge("ebx.obs.table.ok", ct, "OK".equals(c.status()) ? 1 : 0);
        }
        Snapshot.Jvm j = s.getJvm();
        if (j != null && "OK".equals(j.status())) {
            gaugeIf("ebx.obs.jvm.heap.used.mb", t, j.heapUsedMb());
            gaugeIf("ebx.obs.jvm.heap.max.mb", t, j.heapMaxMb());
            gaugeIf("ebx.obs.jvm.heap.percent", t, j.heapPercent());
            gaugeIf("ebx.obs.jvm.oldgen.after.gc.percent", t, j.oldGenAfterGcPercent());
            gaugeIf("ebx.obs.jvm.nonheap.used.mb", t, j.nonHeapUsedMb());
            gaugeIf("ebx.obs.jvm.gc.time.percent", t, j.gcTimePercent());
            gaugeIf("ebx.obs.jvm.cpu.percent", t, j.cpuPercent());
            gaugeIf("ebx.obs.jvm.threads", t, j.threads() == null ? null : j.threads().doubleValue());
            gaugeIf("ebx.obs.jvm.deadlocked.threads", t, j.deadlocked() == null ? null : j.deadlocked().doubleValue());
            gaugeIf("ebx.obs.jvm.uptime.seconds", t, j.uptimeSeconds() == null ? null : j.uptimeSeconds().doubleValue());
            gaugeIf("ebx.obs.tomcat.busy.threads", t, j.tomcatBusyThreads() == null ? null : j.tomcatBusyThreads().doubleValue());
            gaugeIf("ebx.obs.tomcat.max.threads", t, j.tomcatMaxThreads() == null ? null : j.tomcatMaxThreads().doubleValue());
        }
        if (j != null) {
            gauge("ebx.obs.jmx.up", t, "OK".equals(j.status()) ? 1 : 0);
        }
        Snapshot.Tomcat tc = s.getTomcat();
        if (tc != null && tc.enabled()) {
            gauge("ebx.obs.tomcat.log.errors", t, tc.errors());
            gauge("ebx.obs.tomcat.requests", t, tc.requests());
            gauge("ebx.obs.tomcat.http.5xx", t, tc.errors5xx());
            gauge("ebx.obs.tomcat.http.4xx", t, tc.errors4xx());
            gaugeIf("ebx.obs.tomcat.avg.response.ms", t, tc.avgResponseMs());
        }
        Snapshot.DeepDatabase dd = s.getDeepDatabase();
        if (dd != null && "OK".equals(dd.status())) {
            gaugeIf("ebx.obs.db.connections", t, dd.connections() == null ? null : dd.connections().doubleValue());
            gaugeIf("ebx.obs.db.max.connections", t, dd.maxConnections() == null ? null : dd.maxConnections().doubleValue());
            gaugeIf("ebx.obs.db.long.queries", t, dd.longQueries() == null ? null : dd.longQueries().doubleValue());
            gaugeIf("ebx.obs.db.blocked.sessions", t, dd.blockedSessions() == null ? null : dd.blockedSessions().doubleValue());
            gaugeIf("ebx.obs.db.size.mb", t, dd.sizeMb());
        }
        gauge("ebx.obs.alerts.open", t.and("severity", "critical"), s.getOpenCritical());
        gauge("ebx.obs.alerts.open", t.and("severity", "warning"), s.getOpenWarning());
    }

    private void gaugeIf(String name, Tags tags, Double value) {
        if (value != null) {
            gauge(name, tags, value);
        }
    }

    private void gauge(String name, Tags tags, double value) {
        String key = name + tags;
        Holder h = gauges.computeIfAbsent(key, k -> {
            Holder nh = new Holder();
            Gauge.builder(name, nh, x -> x.value).tags(tags).register(registry);
            return nh;
        });
        h.value = value;
    }

    private static String nz(String s) {
        return s == null ? "unknown" : s;
    }
}
