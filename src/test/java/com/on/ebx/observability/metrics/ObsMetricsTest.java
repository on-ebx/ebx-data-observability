package com.on.ebx.observability.metrics;

import com.on.ebx.observability.collect.Snapshot;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Metrics of renamed or removed environments and tables do not stay in the registry. */
class ObsMetricsTest {

    private static Snapshot snapshot(String id, String environment, String... tables) {
        Snapshot s = new Snapshot();
        s.setId(id);
        s.setEnvironment(environment);
        s.setHealth(new Snapshot.Health("UP", 200, 12, null));
        s.setChecks(Arrays.stream(tables)
                .map(t -> new Snapshot.TableCheck("s", "ds", "d", t, 1L, null, false, null, null, "OK", null)).toList());
        return s;
    }

    private static long tableGauges(SimpleMeterRegistry registry, String table) {
        return registry.find("ebx.obs.table.rows").tag("table", table).gauges().size();
    }

    @Test
    void aTableNoLongerCheckedLosesItsMetrics() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        ObsMetrics metrics = new ObsMetrics(registry);

        metrics.publish(snapshot("prod", "PROD", "/root/A", "/root/B"));
        assertThat(tableGauges(registry, "/root/B")).isEqualTo(1);
        int before = registry.getMeters().size();

        metrics.publish(snapshot("prod", "PROD", "/root/A"));
        assertThat(tableGauges(registry, "/root/A")).isEqualTo(1);
        assertThat(tableGauges(registry, "/root/B")).isZero();
        assertThat(registry.getMeters()).hasSize(before - 2);   // its rows and ok
    }

    @Test
    void aRenamedEnvironmentKeepsOneSetOfMetrics() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        ObsMetrics metrics = new ObsMetrics(registry);

        metrics.publish(snapshot("prod", "PROD", "/root/A"));
        int once = registry.getMeters().size();
        metrics.publish(snapshot("prod", "PRODUCTION", "/root/A"));

        assertThat(registry.getMeters()).hasSize(once);
        assertThat(registry.find("ebx.obs.up").tag("environment", "PROD").gauges()).isEmpty();
        assertThat(registry.get("ebx.obs.up").tag("environment", "PRODUCTION").gauge().value()).isEqualTo(1.0);
    }

    @Test
    void aRemovedEnvironmentIsForgotten() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        ObsMetrics metrics = new ObsMetrics(registry);
        metrics.publish(snapshot("prod", "PROD", "/root/A"));
        metrics.publish(snapshot("dev", "DEV", "/root/A"));

        metrics.forget("prod");

        assertThat(metrics.count("prod")).isZero();
        assertThat(metrics.count("dev")).isPositive();
        assertThat(registry.find("ebx.obs.up").tag("instance", "prod").gauges()).isEmpty();
        assertThat(registry.getMeters()).hasSize(metrics.count("dev"));
        assertThat(List.of(registry.get("ebx.obs.up").tag("instance", "dev").gauge().value())).containsExactly(1.0);
    }
}
