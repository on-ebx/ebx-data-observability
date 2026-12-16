package com.on.ebx.observability.notify;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Finds alerts that keep opening and clearing (flapping): an alert that opens obs.notify.flapping times (4) within an
 * hour is flapping until it stays quiet for an hour. One message says so; its next openings and clearings are not sent.
 */
final class FlapTracker {

    private static final Duration WINDOW = Duration.ofHours(1);

    /** alert key (environment|rule) -> when it opened in the last hour */
    private final Map<String, Deque<Instant>> opens = new HashMap<>();
    private final Set<String> flapping = new HashSet<>();

    /** What happens with this opening: a normal message, the one "flapping" message, or nothing (already flapping). */
    enum Verdict { SEND, START, QUIET }

    synchronized Verdict opened(String key, int limit, Instant now) {
        Deque<Instant> d = opens.computeIfAbsent(key, k -> new ArrayDeque<>());
        prune(d, now);
        d.addLast(now);
        if (limit <= 0) {
            flapping.remove(key);
            return Verdict.SEND;
        }
        if (flapping.contains(key)) {
            return Verdict.QUIET;
        }
        if (d.size() >= limit) {
            flapping.add(key);
            return Verdict.START;
        }
        return Verdict.SEND;
    }

    /** Whether this alert is flapping now (its clearing is not sent either); forgets it after a quiet hour. */
    synchronized boolean flapping(String key, Instant now) {
        Deque<Instant> d = opens.get(key);
        if (d != null) {
            prune(d, now);
            if (d.isEmpty()) {
                opens.remove(key);
                flapping.remove(key);
            }
        }
        return flapping.contains(key);
    }

    /** How many times it opened in the last hour. */
    synchronized int count(String key) {
        Deque<Instant> d = opens.get(key);
        return d == null ? 0 : d.size();
    }

    private static void prune(Deque<Instant> d, Instant now) {
        while (!d.isEmpty() && d.peekFirst().plus(WINDOW).isBefore(now)) {
            d.pollFirst();
        }
    }
}
