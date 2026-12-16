package com.on.ebx.observability.store;

import com.on.ebx.observability.harness.TestEnv;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** Several charts read in one query give exactly what each chart read alone gives. */
class ObsStoreSeriesTest {

    @TempDir
    Path dir;

    @Test
    void severalChartsInOneQueryMatchEachChartAlone() throws Exception {
        try (TestEnv env = new TestEnv(dir, "")) {
            long now = System.currentTimeMillis();
            for (int i = 0; i < 600; i++) {
                env.store.sampleAt(now - i * 5_000L, "prod", "jvm_heap_percent", null, 40 + i % 7);
                env.store.sampleAt(now - i * 5_000L, "prod", "health_latency_ms", null, 100 + i % 11);
                env.store.sampleAt(now - i * 5_000L, "test", "jvm_heap_percent", null, 90);
                env.store.sampleAt(now - i * 5_000L, "prod", "jvm_heap_percent", "pool", 1);
            }
            for (int minutes : new int[] {5, 60, 1440}) {
                Map<String, List<double[]>> both = env.store.seriesOf("prod", List.of("jvm_heap_percent", "health_latency_ms", "no_such"), minutes);
                for (String metric : new String[] {"jvm_heap_percent", "health_latency_ms"}) {
                    List<double[]> alone = env.store.series("prod", metric, null, minutes);
                    assertThat(alone).isNotEmpty();
                    assertThat(both.get(metric)).as(metric + " " + minutes).hasSameSizeAs(alone);
                    for (int k = 0; k < alone.size(); k++) {
                        assertThat(both.get(metric).get(k)).containsExactly(alone.get(k));
                    }
                }
                assertThat(both).doesNotContainKey("no_such");
            }
            assertThat(env.store.seriesOf("prod", List.of(), 5)).isEmpty();
        }
    }

    /** The record counts of every checked table in one query give exactly what each table's chart read alone gives. */
    @Test
    void everyTableInOneQueryMatchesEachTableAlone() throws Exception {
        try (TestEnv env = new TestEnv(dir, "")) {
            long now = System.currentTimeMillis();
            for (int i = 0; i < 400; i++) {
                env.store.sampleAt(now - i * 60_000L, "prod", "table_rows", "Master|Customer|/root/Customer", 1000 + (400 - i));
                env.store.sampleAt(now - i * 60_000L, "prod", "table_rows", "Master|Product|/root/Product", 50);
                env.store.sampleAt(now - i * 60_000L, "test", "table_rows", "Master|Customer|/root/Customer", 7);
                env.store.sampleAt(now - i * 60_000L, "prod", "table_age_seconds", "Master|Customer|/root/Customer", 30);
            }
            for (int minutes : new int[] {60, 1440}) {
                Map<String, List<double[]>> all = env.store.subjectSeries("prod", "table_rows", minutes);
                assertThat(all).containsOnlyKeys("Master|Customer|/root/Customer", "Master|Product|/root/Product");
                for (String subject : all.keySet()) {
                    List<double[]> alone = env.store.series("prod", "table_rows", subject, minutes);
                    assertThat(all.get(subject)).as(subject + " " + minutes).hasSameSizeAs(alone);
                    for (int k = 0; k < alone.size(); k++) {
                        assertThat(all.get(subject).get(k)).containsExactly(alone.get(k));
                    }
                }
            }
            assertThat(env.store.subjectSeries("nobody", "table_rows", 60)).isEmpty();
        }
    }
}
