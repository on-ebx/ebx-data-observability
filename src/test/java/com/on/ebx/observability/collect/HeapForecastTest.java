package com.on.ebx.observability.collect;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

/** The memory forecast: only what is left after each clean-up of the old generation counts, never the climb in between. */
class HeapForecastTest {

    private static final long T0 = 1_800_000_000_000L;
    private static final long MIN = 60_000L;

    /**
     * Feeds a sawtooth, one figure a minute: from each low the old generation climbs by climbPerMin until a clean-up
     * every period minutes brings it back to the next low (low + lowRisePerCycle each time). Returns the last forecast.
     */
    private static Snapshot.HeapForecast saw(HeapForecast f, double low, double lowRisePerCycle, double climbPerMin, int period, int minutes) {
        Snapshot.HeapForecast last = null;
        for (int m = 0; m <= minutes; m++) {
            int cycle = m / period;
            double v = low + cycle * lowRisePerCycle + (m % period) * climbPerMin;
            last = f.update("prod", v, T0 + m * MIN, false);
        }
        return last;
    }

    @Test
    void aQuietG1HeapThatClimbsForHoursAndIsCleanedIsNotRising() {
        // garbage piles up for 2 hours (30 % to 66 %), then the old generation is cleaned back to 30 %: no leak
        Snapshot.HeapForecast f = saw(new HeapForecast(), 30, 0, 0.3, 120, 359);
        assertThat(f.status()).isEqualTo("LEARNING");   // only 2 clean-ups in six hours: not enough to say
        Snapshot.HeapForecast g = saw(new HeapForecast(), 55, 0, 0.3, 40, 359);
        assertThat(g.status()).isEqualTo("STEADY");     // many clean-ups, always back to 55 %
        assertThat(g.hoursToFull()).isNull();
    }

    @Test
    void whatIsLeftAfterEachCleanUpRisingIsALeak() {
        // cleaned every 30 minutes, but each time 2 points higher: 4 points an hour
        Snapshot.HeapForecast f = saw(new HeapForecast(), 52, 2, 0.4, 30, 240);
        assertThat(f.status()).isEqualTo("RISING");
        assertThat(f.percentPerHour()).isCloseTo(4.0, within(0.2));
        // last low 52 + 8 * 2 = 68 % at minute 240: (100 - 68) / 4 = 8 h
        assertThat(f.hoursToFull()).isCloseTo(8.0, within(0.5));
    }

    @Test
    void lowLevelsTheFirstHourAndFlatFiguresAreNotRising() {
        // the lows rise but stay low (caches filling): not a concern
        assertThat(saw(new HeapForecast(), 20, 2, 0.4, 30, 240).status()).isEqualTo("STEADY");
        // the first hour after a start: caches fill, nothing is said
        HeapForecast h = new HeapForecast();
        saw(h, 52, 2, 0.4, 30, 240);
        assertThat(h.update("prod", 40d, T0 + 241 * MIN, true).status()).isEqualTo("LEARNING");
        // figures that barely move
        HeapForecast flat = new HeapForecast();
        Snapshot.HeapForecast f = null;
        for (int m = 0; m <= 90; m++) {
            f = flat.update("prod", 60 + (m % 3) * 0.5, T0 + m * MIN, false);
        }
        assertThat(f.status()).isEqualTo("STEADY");
        assertThat(new HeapForecast().update("prod", null, T0, false)).isNull();
    }
}
