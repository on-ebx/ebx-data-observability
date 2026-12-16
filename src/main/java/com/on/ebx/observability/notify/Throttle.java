package com.on.ebx.observability.notify;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The hourly limit per recipient (obs.notify.hourly-limit, 20): over it, the recipient is in storm mode and its next
 * messages are kept and sent as one summary every 15 minutes, until an hour passes under the limit.
 */
final class Throttle {

    static final Duration STORM_EVERY = Duration.ofMinutes(15);
    private static final Duration HOUR = Duration.ofHours(1);
    private static final int MAX_LINES = 200;

    /** What was kept for one recipient in storm mode. */
    static final class Storm {
        final Audience.Recipient recipient;
        final List<String> lines = new ArrayList<>();
        int count;
        Instant since;

        Storm(Audience.Recipient recipient, Instant since) {
            this.recipient = recipient;
            this.since = since;
        }
    }

    private final Map<String, Deque<Instant>> sent = new HashMap<>();
    private final Map<String, Storm> storms = new LinkedHashMap<>();

    /** Whether one more message may go to this recipient now (and counts it when it may). */
    synchronized boolean allow(String key, int limit, Instant now) {
        Deque<Instant> d = sent.computeIfAbsent(key, k -> new ArrayDeque<>());
        while (!d.isEmpty() && d.peekFirst().plus(HOUR).isBefore(now)) {
            d.pollFirst();
        }
        if (limit > 0 && (d.size() >= limit || storms.containsKey(key))) {
            return false;
        }
        d.addLast(now);
        return true;
    }

    /** Keeps a message line for the next storm summary of this recipient. */
    synchronized void keep(Audience.Recipient r, String line, Instant now) {
        Storm s = storms.computeIfAbsent(r.key(), k -> new Storm(r, now));
        s.count++;
        if (s.lines.size() < MAX_LINES) {
            s.lines.add(line);
        }
    }

    /** The storm summaries due now (every 15 minutes); a recipient leaves storm mode when its summary is empty. */
    synchronized List<Storm> due(Instant now) {
        List<Storm> out = new ArrayList<>();
        for (Storm s : new ArrayList<>(storms.values())) {
            if (s.since.plus(STORM_EVERY).isAfter(now)) {
                continue;
            }
            storms.remove(s.recipient.key());
            if (s.count > 0) {
                out.add(s);
            }
        }
        return out;
    }

    /** Whether this recipient is in storm mode now. */
    synchronized boolean storming(String key) {
        return storms.containsKey(key);
    }
}
