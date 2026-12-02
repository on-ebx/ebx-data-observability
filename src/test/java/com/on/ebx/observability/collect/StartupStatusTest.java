package com.on.ebx.observability.collect;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

/** STARTING: EBX does not answer yet while its JVM started a short time ago. */
class StartupStatusTest {

    private static final Duration GRACE = Duration.ofMinutes(10);

    private static Snapshot.Jvm jvm(Long uptimeSeconds) {
        return new Snapshot.Jvm("OK", 100d, 1000d, 10d, null, null, null, null, 50, 0, null, uptimeSeconds, null, null, false, null);
    }

    private static Snapshot.Health unreachable() {
        return new Snapshot.Health("UNREACHABLE", 0, 10_000, "Read timed out");
    }

    @Test
    void aJvmStartedAMinuteAgoIsStarting() {
        Snapshot.Health h = CollectorService.startup(unreachable(), jvm(75L), GRACE);
        assertThat(h.status()).isEqualTo(Probes.STARTING);
        assertThat(h.error()).contains("1 min 15 s ago").contains("obs.thresholds.startup-grace");
        // web applications still deploying answer 503 or 404
        assertThat(CollectorService.startup(new Snapshot.Health("DOWN", 503, 5, "HTTP 503"), jvm(30L), GRACE).status()).isEqualTo(Probes.STARTING);
        assertThat(CollectorService.startup(new Snapshot.Health("DOWN", 404, 5, "HTTP 404"), jvm(30L), GRACE).status()).isEqualTo(Probes.STARTING);
    }

    @Test
    void afterTheGraceTimeItIsDownAndSaysWhy() {
        Snapshot.Health h = CollectorService.startup(unreachable(), jvm(15 * 60L), GRACE);
        assertThat(h.status()).isEqualTo("UNREACHABLE");
        assertThat(h.error()).startsWith("EBX did not finish starting: its JVM started 15 min ago").endsWith("Read timed out");
        // long after, the plain reason only
        assertThat(CollectorService.startup(unreachable(), jvm(5 * 3600L), GRACE).error()).isEqualTo("Read timed out");
    }

    @Test
    void notStartingWithoutJmxOrWhenEbxAnsweredOrWhenTurnedOff() {
        Snapshot.Jvm noJmx = new Snapshot.Jvm("ERROR", null, null, null, null, null, null, null, null, null, null, null, null, null, null, "refused");
        assertThat(CollectorService.startup(unreachable(), noJmx, GRACE).status()).isEqualTo("UNREACHABLE");
        assertThat(CollectorService.startup(unreachable(), null, GRACE).status()).isEqualTo("UNREACHABLE");
        assertThat(CollectorService.startup(unreachable(), jvm(30L), Duration.ZERO).status()).isEqualTo("UNREACHABLE");
        // EBX answered: stopped (D) or another HTTP error is not a start
        Snapshot.Health stopped = new Snapshot.Health("DOWN", 200, 5, "EBX is stopped (D)");
        assertThat(CollectorService.startup(stopped, jvm(30L), GRACE)).isSameAs(stopped);
        Snapshot.Health up = new Snapshot.Health("UP", 200, 5, null);
        assertThat(CollectorService.startup(up, jvm(30L), GRACE)).isSameAs(up);
    }

    @Test
    void lengthsOfTimeReadEasily() {
        assertThat(CollectorService.human(45)).isEqualTo("45 s");
        assertThat(CollectorService.human(600)).isEqualTo("10 min");
        assertThat(CollectorService.human(7500)).isEqualTo("2 h 5 min");
    }
}
