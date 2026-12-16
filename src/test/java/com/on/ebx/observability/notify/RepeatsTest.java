package com.on.ebx.observability.notify;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class RepeatsTest {

    @Test
    void repeatsAreSpacedOutThenDaily() {
        Instant t0 = Instant.parse("2026-12-01T00:00:00Z");
        Duration r = Duration.ofMinutes(30);
        assertThat(Repeats.next(r, true, t0, t0)).isEqualTo(Duration.ofMinutes(30));
        assertThat(Repeats.next(r, true, t0, t0.plus(Duration.ofMinutes(30)))).isEqualTo(Duration.ofHours(1));
        assertThat(Repeats.next(r, true, t0, t0.plus(Duration.ofMinutes(90)))).isEqualTo(Duration.ofHours(2));
        assertThat(Repeats.next(r, true, t0, t0.plus(Duration.ofMinutes(210)))).isEqualTo(Duration.ofHours(4));
        assertThat(Repeats.next(r, true, t0, t0.plus(Duration.ofMinutes(450)))).isEqualTo(Duration.ofDays(1));
        assertThat(Repeats.next(r, false, t0, t0.plus(Duration.ofHours(5)))).isEqualTo(r);
    }

    @Test
    void noRepeatWhenSwitchedOff() {
        Instant t0 = Instant.parse("2026-12-01T00:00:00Z");
        assertThat(Repeats.due(Duration.ZERO, true, t0, t0, t0.plus(Duration.ofDays(3)))).isFalse();
        assertThat(Repeats.due(null, true, t0, t0, t0.plus(Duration.ofDays(3)))).isFalse();
        assertThat(Repeats.due(Duration.ofMinutes(30), true, t0, t0, t0.plus(Duration.ofMinutes(31)))).isTrue();
        assertThat(Repeats.due(Duration.ofMinutes(30), true, t0, t0.plus(Duration.ofMinutes(30)), t0.plus(Duration.ofMinutes(61)))).isFalse();
    }
}
