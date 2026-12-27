package com.on.ebx.observability.control;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Speed budget of the Control tab's log panes. Not part of a normal build (results depend on the machine); run with
 * {@code mvn verify -Pperformance}. The budget can be changed for a slower machine with {@code -Dobs.perf.tailMillis=...}.
 * <p>
 * For scale: a busy kernel.log of 20 MB; the first look at it reads only its last 1000 lines (about 170 kB), not the
 * whole 2 MB window.
 */
@Tag("performance")
class LogTailPerformanceIT {

    @TempDir
    Path dir;

    @Test
    void theLast1000LinesOfABusyLogComeFast() throws Exception {
        Path f = dir.resolve("kernel.log");
        try (BufferedWriter w = Files.newBufferedWriter(f)) {
            for (int i = 0; i < 120_000; i++) {
                w.write("2026-12-26T10:00:00.000Z INFO [http-nio-8080-exec-" + (i % 40) + "] com.orchestranetworks.Perf - request "
                        + i + " handled for dataspace BCustomerMaster, dataset Customer, table root/Customer\n");
            }
        }
        long budget = Long.getLong("obs.perf.tailMillis", 20);
        for (int warm = 0; warm < 20; warm++) {
            LogTail.last(f, LogTail.MAX_LINES);
        }
        int rounds = 50;
        long t0 = System.nanoTime();
        List<String> lines = List.of();
        for (int i = 0; i < rounds; i++) {
            lines = LogTail.last(f, LogTail.MAX_LINES);
        }
        long eachMillis = (System.nanoTime() - t0) / rounds / 1_000_000;
        assertThat(lines).hasSize(LogTail.MAX_LINES).last().asString().contains("request 119999 ");
        assertThat(eachMillis).as("milliseconds for the last 1000 lines of a 20 MB log").isLessThanOrEqualTo(budget);
    }
}
