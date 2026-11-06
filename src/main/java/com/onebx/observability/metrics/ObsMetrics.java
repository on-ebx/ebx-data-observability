package com.onebx.observability.metrics;

import com.onebx.observability.collect.Snapshot;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tags;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Publishes the collected state as Micrometer metrics, so Prometheus /
 * Grafana and any OTLP backend see the same numbers as the live report.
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
        gauge("ebx.obs.health.latency.ms", t, s.getHealth().latencyMs());
        if (!"OFF".equals(s.getDatabase().status())) {
            Tags dt = t.and("database", nz(s.getDatabase().product()));
            gauge("ebx.obs.db.up", dt, "UP".equals(s.getDatabase().status()) ? 1 : 0);
            gauge("ebx.obs.db.latency.ms", dt, s.getDatabase().latencyMs());
        }
        if (s.getLogs().heartbeatMs() != null) {
            gauge("ebx.obs.db.heartbeat.ms", t, s.getLogs().heartbeatMs());
        }
        if (!"OFF".equals(s.getScheduler().status())) {
            gauge("ebx.obs.scheduler.started", t, "STARTED".equals(s.getScheduler().state()) ? 1 : 0);
            gauge("ebx.obs.scheduler.failed.executions", t, s.getScheduler().failedExecutions());
        }
        if (!"OFF".equals(s.getWorkflow().status())) {
            gauge("ebx.obs.workflow.latency.ms", t, s.getWorkflow().latencyMs());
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
        gauge("ebx.obs.alerts.open", t.and("severity", "critical"), s.getOpenCritical());
        gauge("ebx.obs.alerts.open", t.and("severity", "warning"), s.getOpenWarning());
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
