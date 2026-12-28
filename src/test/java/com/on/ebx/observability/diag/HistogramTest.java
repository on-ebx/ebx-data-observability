package com.on.ebx.observability.diag;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** The class histogram read for the screen: top classes and growth, with no false growth for classes not kept. */
class HistogramTest {

    @Test
    void rowsAreReadLargestFirstWithoutTheirModule() {
        List<Histogram.Row> rows = Histogram.parse("""
                 num     #instances         #bytes  class name (module)
                -------------------------------------------------------
                   1:          2000         160000  java.lang.String (java.base@21.0.5)
                   2:           100        1200000  [B (java.base@21.0.5)
                   3:             5            400  com.acme.Small
                Total          2105        1360400
                """);
        assertThat(rows).extracting(Histogram.Row::cls).containsExactly("[B", "java.lang.String", "com.acme.Small");
        assertThat(rows.get(1).instances()).isEqualTo(2000);
    }

    @Test
    void aClassTooSmallToBeKeptLastTimeIsNotCountedAsGrown() {
        Map<String, Long> full = new java.util.LinkedHashMap<>();
        for (int i = 0; i < Histogram.KEPT; i++) {
            full.put("c" + i, 1000L);
        }
        Histogram.Kept before = new Histogram.Kept(Instant.parse("2026-12-27T10:00:00Z"), full);
        Histogram.Summary s = Histogram.summary(List.of(new Histogram.Row("c1", 1, 3_000_000), new Histogram.Row("c2", 1, 2000),
                new Histogram.Row("new.Unknown", 1, 9_000_000)), before);
        assertThat(s.growth()).extracting(Histogram.Growth::cls).containsExactly("c1");
        assertThat(s.previousAt()).isEqualTo(Instant.parse("2026-12-27T10:00:00Z"));
    }
}
