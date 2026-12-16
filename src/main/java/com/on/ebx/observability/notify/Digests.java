package com.on.ebx.observability.notify;

import com.on.ebx.observability.alert.Alert;
import com.on.ebx.observability.alert.AlertEngine;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * Warnings waiting for the next digest, per recipient: one line per alert (its latest state), grouped by environment
 * when sent. Recipients in their quiet hours keep theirs until the hours end.
 */
final class Digests {

    private static final int MAX_LINES = 500;

    /** One alert in a digest: where, what, and whether it is still open. */
    record Line(String environment, String subject, String alertId, boolean cleared, Instant at) { }

    /** The digest of one recipient. */
    static final class Batch {
        final Audience.Recipient recipient;
        /** alert id -> its line (an alert updated twice is one line, its latest state) */
        final Map<String, Line> lines = new LinkedHashMap<>();
        int more;

        Batch(Audience.Recipient recipient) {
            this.recipient = recipient;
        }
    }

    private final Map<String, Batch> waiting = new LinkedHashMap<>();
    private Instant last = Instant.now();

    synchronized void add(Audience.Recipient r, Note n, String subject, Instant now) {
        Batch b = waiting.computeIfAbsent(r.key(), k -> new Batch(r));
        Alert a = n.alert();
        if (b.lines.size() >= MAX_LINES && !b.lines.containsKey(a.getId())) {
            b.more++;
            return;
        }
        b.lines.put(a.getId(), new Line(MessageText.envName(n.in()), subject, a.getId(),
                n.kind() == AlertEngine.Kind.RESOLVED || a.getStatus() == Alert.Status.RESOLVED, now));
    }

    /**
     * The digests due now: every interval since the last one; recipients in quiet hours (by the given check) wait.
     */
    synchronized List<Batch> due(Duration every, Instant now, Predicate<Audience.Recipient> quiet) {
        if (last.plus(every).isAfter(now)) {
            return List.of();
        }
        last = now;
        List<Batch> out = new ArrayList<>();
        for (Batch b : new ArrayList<>(waiting.values())) {
            if (!quiet.test(b.recipient)) {
                waiting.remove(b.recipient.key());
                out.add(b);
            }
        }
        return out;
    }

    /** Everything waiting, at once (when the service stops). */
    synchronized List<Batch> all() {
        List<Batch> out = new ArrayList<>(waiting.values());
        waiting.clear();
        return out;
    }

    synchronized int size() {
        return waiting.values().stream().mapToInt(b -> b.lines.size()).sum();
    }
}
