package com.on.ebx.observability.store;

import com.on.ebx.observability.config.ConfigService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.env.MockEnvironment;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The store under sustained load: many writer threads (one per monitored environment),
 * readers at the same time, nothing lost, and readers never wait for the whole backlog.
 */
class ObsStoreLoadIT {

    @TempDir
    Path dir;
    private ObsStore store;

    private ObsStore open(String extra) throws Exception {
        Path f = dir.resolve("obs.properties");
        Files.writeString(f, "obs.home=" + dir.toString().replace('\\', '/') + "/home\n" + extra);
        store = new ObsStore(new ConfigService(new MockEnvironment().withProperty("obs.config", f.toString())));
        return store;
    }

    @AfterEach
    void close() {
        if (store != null) {
            store.close();
        }
    }

    @Test
    void sixtyFourEnvironmentsWritingWhileTheReportReads() throws Exception {
        ObsStore s = open("obs.store.max-buffered=1000000\n");
        int writers = 64;
        int perWriter = 5_000;
        ExecutorService pool = Executors.newFixedThreadPool(writers + 4);
        long t0 = System.nanoTime();
        List<Future<?>> fs = new ArrayList<>();
        for (int w = 0; w < writers; w++) {
            String inst = "env-" + w;
            fs.add(pool.submit(() -> {
                for (int i = 0; i < perWriter; i++) {
                    s.sample(inst, "health_latency_ms", null, i % 100);
                    if (i % 50 == 0) {
                        s.event(inst, "kernel.log", "log.kernel", "ERROR", "message " + i, null, Instant.now());
                    }
                }
            }));
        }
        for (int r = 0; r < 4; r++) {
            fs.add(pool.submit(() -> {
                for (int i = 0; i < 50; i++) {
                    s.series("env-1", "health_latency_ms", null, 5);
                    s.searchEvents("message", null, null, 1, 50, false);
                }
            }));
        }
        for (Future<?> f : fs) {
            f.get(5, TimeUnit.MINUTES);
        }
        pool.shutdown();
        s.flush();
        long ms = (System.nanoTime() - t0) / 1_000_000;

        assertThat(s.droppedRows()).isZero();
        assertThat(s.buffered()).isZero();
        assertThat(s.average("env-63", "health_latency_ms", null, Duration.ofHours(1), 1)).isEqualTo(49.5);
        assertThat(s.searchEvents("message", "env-0", null, 1, 1000, false)).hasSize(perWriter / 50);
        assertThat(ms).as("320,000 samples + 6,400 events from 64 threads, with readers").isLessThan(120_000);
    }

    @Test
    void aFullBufferDropsTheOldestRowsInsteadOfBlocking() throws Exception {
        ObsStore s = open("obs.store.max-buffered=1000\nobs.store.flush-interval=1h\n");
        long t0 = System.nanoTime();
        for (int i = 0; i < 50_000; i++) {
            s.sample("prod", "m", null, i);
        }
        assertThat((System.nanoTime() - t0) / 1_000_000).isLessThan(5_000);
        assertThat(s.droppedRows()).isEqualTo(49_000);
        s.flush();
        assertThat(s.average("prod", "m", null, Duration.ofHours(1), 1)).isGreaterThan(49_000);
    }

    @Test
    void oldRawSamplesAreRolledUpAndStillCharted() throws Exception {
        ObsStore s = open("obs.store.raw-retention=1h\n");
        long now = System.currentTimeMillis();
        for (int i = 0; i < 3 * 60 * 12; i++) {
            s.sampleAt(now - Duration.ofHours(4).toMillis() + i * 5_000L, "prod", "m", null, 10);
        }
        s.sample("prod", "m", null, 10);
        s.purge(Duration.ofDays(30));
        List<double[]> pts = s.series("prod", "m", null, 300);
        assertThat(pts).isNotEmpty();
        assertThat(pts.get(0)[0]).isLessThan(now - Duration.ofHours(3).toMillis());
        assertThat(s.rowsSince("samples", 0, 10_000)).hasSizeLessThan(800);
        assertThat(pts).allSatisfy(p -> assertThat(p[1]).isEqualTo(10.0));
    }
}
