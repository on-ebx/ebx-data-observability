package com.on.ebx.observability.notify;

import java.time.Duration;
import java.time.Instant;

/**
 * When an open critical alert is sent again. With back-off (obs.notify.repeat-backoff, on by default) the waits grow:
 * the repeat time (30 min), then twice it, four times, eight times, then once a day: 30 min, 1 h, 2 h, 4 h, daily.
 * Worked out from the first and last messages, so it needs nothing stored and survives a restart.
 */
public final class Repeats {

    private static final Duration DAILY = Duration.ofDays(1);

    private Repeats() {
    }

    /** Whether a repeat is due now; never when the repeat time is not set or is zero. */
    public static boolean due(Duration every, boolean backoff, Instant firstSeen, Instant lastNotified, Instant now) {
        if (every == null || every.isZero() || every.isNegative() || lastNotified == null) {
            return false;
        }
        return !lastNotified.plus(next(every, backoff, firstSeen, lastNotified)).isAfter(now);
    }

    /** The wait after the message sent at lastNotified. */
    static Duration next(Duration every, boolean backoff, Instant firstSeen, Instant lastNotified) {
        if (!backoff || firstSeen == null) {
            return every;
        }
        Duration open = Duration.between(firstSeen, lastNotified);
        Duration step = every;
        Duration reached = Duration.ZERO;
        // the messages are at r, 3r, 7r, 15r after the first one: the step after each is twice the one before
        for (int i = 0; i < 4; i++) {
            if (open.compareTo(reached.plus(step)) < 0) {
                return step;
            }
            reached = reached.plus(step);
            step = step.multipliedBy(2);
        }
        return step.compareTo(DAILY) > 0 ? step : DAILY;
    }
}
