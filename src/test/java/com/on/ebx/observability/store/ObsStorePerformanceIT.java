package com.on.ebx.observability.store;

import com.on.ebx.observability.config.ConfigService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.env.MockEnvironment;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Speed budgets of the store. Not part of a normal build (results depend on the machine);
 * run with {@code mvn verify -Pperformance}. Budgets can be changed for a slower machine with
 * {@code -Dobs.perf.rowsPerSecond=...}.
 * <p>
 * For scale: 64 environments with about 20 readings each every 5 seconds is about 260 rows per second.
 */
@Tag("performance")
class ObsStorePerformanceIT {

    @TempDir
    Path dir;
    private ObsStore store;

    @AfterEach
    void close() {
        if (store != null) {
            store.close();
        }
    }

    @Test
    void writesFarFasterThanSixtyFourEnvironmentsProduce() throws Exception {
        Path f = dir.resolve("obs.properties");
        Files.writeString(f, "obs.home=" + dir.toString().replace('\\', '/') + "/home\nobs.store.max-buffered=1000000\n");
        store = new ObsStore(new ConfigService(new MockEnvironment().withProperty("obs.config", f.toString())));
        long minRowsPerSecond = Long.getLong("obs.perf.rowsPerSecond", 10_000);

        int writers = 64;
        int perWriter = 5_000;
        ExecutorService pool = Executors.newFixedThreadPool(writers);
        long t0 = System.nanoTime();
        List<Future<?>> fs = new ArrayList<>();
        for (int w = 0; w < writers; w++) {
            String inst = "env-" + w;
            fs.add(pool.submit(() -> {
                for (int i = 0; i < perWriter; i++) {
                    store.sample(inst, "health_latency_ms", null, i % 100);
                    if (i % 50 == 0) {
                        store.event(inst, "kernel.log", "log.kernel", "ERROR", "message " + i, null, Instant.now());
                    }
                }
            }));
        }
        for (Future<?> fu : fs) {
            fu.get(10, TimeUnit.MINUTES);
        }
        pool.shutdown();
        store.flush();
        double seconds = (System.nanoTime() - t0) / 1e9;
        long rows = (long) writers * perWriter + (long) writers * (perWriter / 50);
        double rate = rows / seconds;
        System.out.printf("store: %,d rows in %.1f s = %,.0f rows/s%n", rows, seconds, rate);

        assertThat(store.droppedRows()).isZero();
        assertThat(rate).as("rows written per second (budget -Dobs.perf.rowsPerSecond=%d)", minRowsPerSecond)
                .isGreaterThan(minRowsPerSecond);
    }
}
