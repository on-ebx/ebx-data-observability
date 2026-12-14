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
}
