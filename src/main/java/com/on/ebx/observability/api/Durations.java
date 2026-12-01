package com.on.ebx.observability.api;

import java.time.Duration;

/** Durations written the way the properties file writes them: 30s, 5m, 2h, 1d. */
public final class Durations {

    private Durations() {
    }

    public static String text(Duration d) {
        if (d == null) {
            return null;
        }
        long s = d.getSeconds();
        if (s % 86400 == 0) {
            return (s / 86400) + "d";
        }
        if (s % 3600 == 0) {
            return (s / 3600) + "h";
        }
        if (s % 60 == 0) {
            return (s / 60) + "m";
        }
        return s + "s";
    }
}
