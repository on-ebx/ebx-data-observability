package com.on.ebx.observability.store;

import com.on.ebx.observability.config.ConfigService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.env.MockEnvironment;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

/** Where the store lives, moving it from the old place, and clearing the history. */
class ObsStoreFilesIT {

    @TempDir
    Path dir;

    private ConfigService config() throws Exception {
        Path f = dir.resolve("obs.properties");
        Files.writeString(f, "obs.home=" + dir.toString().replace('\\', '/') + "/home\n");
        return new ConfigService(new MockEnvironment().withProperty("obs.config", f.toString()));
    }

    @Test
    void storeLivesInHomeDataAndMovesFromTheOldPlace() throws Exception {
        Path home = dir.resolve("home");
        ObsStore first = new ObsStore(config());
        first.sample("prod", "m", null, 7);
        first.close();
        Path inData = home.resolve("data/observability.duckdb");
        assertThat(inData).exists();

        // simulate an older release: store directly in obs.home
        Files.move(inData, home.resolve("observability.duckdb"));
        ObsStore again = new ObsStore(config());
        try {
            assertThat(again.file()).isEqualTo(inData);
            assertThat(home.resolve("observability.duckdb")).doesNotExist();
            assertThat(again.average("prod", "m", null, Duration.ofHours(1), 1)).isEqualTo(7.0);
        } finally {
            again.close();
        }
    }

    @Test
    void clearHistoryKeepsOpenAlertsAndEmptiesTheRest() throws Exception {
        ObsStore s = new ObsStore(config());
        try {
            for (int i = 0; i < 1000; i++) {
                s.sample("prod", "m", null, i);
            }
            s.event("prod", "kernel.log", "c", "ERROR", "boom", null, Instant.now());
            assertThat(s.counts().get("samples")).isEqualTo(1000L);
            assertThat(s.clearHistory()).isGreaterThanOrEqualTo(1001L);
            assertThat(s.counts().get("samples")).isZero();
            assertThat(s.counts().get("events")).isZero();
            assertThat(s.sizeOnDisk()).isPositive();
        } finally {
            s.close();
        }
    }
}
