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

    @Test
    void eventsComeInPagesAndCanBeDeletedWithSimilarOnes() throws Exception {
        ObsStore s = new ObsStore(config());
        try {
            for (int i = 0; i < 23; i++) {
                s.event("prod", "kernel.log", "c", "ERROR", "Timeout after " + (100 + i) + " ms on request " + i, null, Instant.now());
            }
            s.event("prod", "kernel.log", "c", "WARN", "Timeout after 5 ms on request 1", null, Instant.now());   // other level
            s.event("uat", "kernel.log", "c", "ERROR", "Timeout after 5 ms on request 1", null, Instant.now());   // other environment
            s.event("prod", "kernel.log", "c", "ERROR", "Disk full", null, Instant.now());

            ObsStore.EventPage p1 = s.pageEvents(null, null, null, 24, false, 1, 10);
            assertThat(p1.total()).isEqualTo(26);
            assertThat(p1.rows()).hasSize(10);
            assertThat(s.pageEvents(null, null, null, 24, false, 3, 10).rows()).hasSize(6);
            assertThat(s.pageEvents(null, null, null, 24, false, 99, 10).page()).isEqualTo(3);   // past the end: the last page
            assertThat(s.pageEvents(null, null, null, 24, false, 1, 37).size()).isEqualTo(50);   // only 10, 50 or 100

            long timeoutId = s.pageEvents("on request 0", "prod", "ERROR", 24, false, 1, 10).rows().get(0).id();
            assertThat(s.deleteEvents(java.util.List.of(timeoutId), true, true)).isEqualTo(23);   // dry run: counts only
            assertThat(s.pageEvents(null, null, null, 24, false, 1, 10).total()).isEqualTo(26);
            assertThat(s.deleteEvents(java.util.List.of(timeoutId), true, false)).isEqualTo(23);
            assertThat(s.pageEvents(null, null, null, 24, false, 1, 10).total()).isEqualTo(3);   // WARN, uat and Disk full stay

            assertThat(s.deleteMatchingEvents("Disk", null, null, 24, false, false)).isEqualTo(1);
            assertThat(s.pageEvents(null, null, null, 24, false, 1, 10).total()).isEqualTo(2);
        } finally {
            s.close();
        }
    }

    @Test
    void eachUserKeepsTheirOwnLayout() throws Exception {
        ObsStore s = new ObsStore(config());
        try {
            assertThat(s.pref("admin", "overview-layout")).isNull();
            s.savePref("admin", "overview-layout", "{\"v\":1,\"preset\":\"compact\"}");
            s.savePref("viewer", "overview-layout", "{\"v\":1,\"preset\":\"wall\"}");
            s.savePref("admin", "overview-layout", "{\"v\":1,\"preset\":\"charts\"}");   // replaces
            assertThat(s.pref("admin", "overview-layout")).contains("charts");
            assertThat(s.pref("viewer", "overview-layout")).contains("wall");
            s.deletePref("admin", "overview-layout");
            assertThat(s.pref("admin", "overview-layout")).isNull();
            assertThat(s.pref("viewer", "overview-layout")).isNotNull();
        } finally {
            s.close();
        }
    }
}
