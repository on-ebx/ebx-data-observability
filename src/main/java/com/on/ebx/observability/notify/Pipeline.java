package com.on.ebx.observability.notify;

import com.on.ebx.observability.alert.Alert;
import com.on.ebx.observability.alert.AlertEngine;
import com.on.ebx.observability.config.ObsConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * The messages waiting to be sent, and the rules that keep the noise down before anyone is chosen:
 * <ul>
 *   <li>wait before send (obs.notify.wait.&lt;kind&gt;, at least the group window): an alert that clears before is never sent;</li>
 *   <li>one root cause: while EBX of an environment is down, its database, memory, threads, logs and data alerts are told
 *       inside the "EBX is down" message, and sent on their own only if still open once EBX answers again;</li>
 *   <li>maintenance windows: nothing is sent; alerts still open when the window ends are sent then;</li>
 *   <li>flapping: an alert that keeps opening and clearing gets one message saying so, then is quiet.</li>
 * </ul>
 * The same problem in many environments becomes one message per recipient later, when the notes are routed.
 */
final class Pipeline {

    private static final Logger LOG = LoggerFactory.getLogger(Pipeline.class);

    /** Why an alert's first message is held back. */
    enum Reason { ROOT, MAINTENANCE }

    private record Pending(Note note, Instant due) { }

    private record Held(Note note, Reason reason) { }

    private final List<Pending> pending = new ArrayList<>();
    /** environment id -> its open "EBX is down" alert */
    private final Map<String, Alert> roots = new LinkedHashMap<>();
    /** alert id -> its first message, held back */
    private final Map<String, Held> held = new LinkedHashMap<>();
    /** alerts whose first message was never sent: their clearing is not sent either */
    private final Set<String> silent = new HashSet<>();
    private final FlapTracker flaps = new FlapTracker();

    /** Alerts already open when the service starts: an open "EBX is down" is a root cause again. */
    synchronized void restored(List<Alert> open) {
        for (Alert a : open) {
            if (AlertEngine.EBX_DOWN.equals(a.getRuleKey())) {
                roots.put(a.getInstance(), a);
            }
        }
    }

    /** A new message to send; it waits for its time (wait is the wait-before-send of its kind of alert). */
    synchronized void offer(Note n, Duration wait, Duration window, Instant now) {
        Alert a = n.alert();
        String id = a.getId();
        if (AlertEngine.EBX_DOWN.equals(a.getRuleKey())) {
            if (n.kind() == AlertEngine.Kind.RESOLVED) {
                roots.remove(a.getInstance());
            } else {
                roots.put(a.getInstance(), a);
            }
        }
        switch (n.kind()) {
            case OPENED -> pending.add(new Pending(n, now.plus(max(wait, window))));
            case ESCALATED -> {
                // the first message has not gone yet: it becomes this one, sent now
                boolean waiting = pending.removeIf(p -> p.note().alert().getId().equals(id) && p.note().kind() == AlertEngine.Kind.OPENED);
                Held h = held.get(id);
                if (h != null && h.reason() == Reason.ROOT) {
                    held.put(id, new Held(n, Reason.ROOT));
                    return;
                }
                pending.add(new Pending(waiting ? Note.of(AlertEngine.Kind.ESCALATED, n.in(), a) : n, now));
            }
            case RESOLVED -> resolved(n, now);
            default -> {
                // acknowledged or still open before its first message went: that first message says it all
                boolean firstWaiting = pending.stream().anyMatch(p -> p.note().alert().getId().equals(id));
                if (!silent.contains(id) && !held.containsKey(id) && !firstWaiting) {
                    pending.add(new Pending(n, now));
                }
            }
        }
    }

    /**
     * An alert closed without a message (clearing messages off, alerts switched off, environment removed): whatever
     * still waits for it is dropped, and it is forgotten.
     */
    synchronized void closed(Alert a) {
        String id = a.getId();
        pending.removeIf(p -> p.note().alert().getId().equals(id));
        held.remove(id);
        silent.remove(id);
        if (AlertEngine.EBX_DOWN.equals(a.getRuleKey())) {
            roots.remove(a.getInstance(), a);
        }
    }

    /** An alert cleared: not sent when its first message never went (still waiting, held, or kept quiet). */
    private void resolved(Note n, Instant now) {
        String id = n.alert().getId();
        boolean waiting = pending.removeIf(p -> p.note().alert().getId().equals(id));
        if (waiting) {
            LOG.info("ALERT CLEARED BEFORE ITS MESSAGE {} {}: nothing sent", n.in().logTag(), n.alert().getRuleKey());
            return;
        }
        if (held.remove(id) != null || silent.remove(id)) {
            return;
        }
        if (flaps.flapping(n.in().getId() + "|" + n.alert().getRuleKey(), now)) {
            return;
        }
        pending.add(new Pending(n, now));
    }

    /**
     * The messages to route now: the ones whose time came, and held ones that may go (EBX answers again, the window
     * ended), after the root-cause, maintenance and flapping rules.
     *
     * @param inMaintenance whether an environment is in a maintenance window now
     */
    synchronized List<Note> due(ObsConfig cfg, Instant now, Predicate<ObsConfig.Instance> inMaintenance) {
        List<Note> ready = new ArrayList<>();
        for (Iterator<Pending> it = pending.iterator(); it.hasNext(); ) {
            Pending p = it.next();
            if (!p.due().isAfter(now)) {
                it.remove();
                ready.add(p.note());
            }
        }
        release(ready, now, inMaintenance);
        List<Note> out = new ArrayList<>();
        for (Note n : ready) {
            Note kept = filter(cfg, n, now, inMaintenance);
            if (kept != null) {
                out.add(kept);
            }
        }
        // EBX down: the alerts held behind it are told in its message
        List<Note> withRelated = new ArrayList<>();
        for (Note n : out) {
            withRelated.add(AlertEngine.EBX_DOWN.equals(n.alert().getRuleKey()) && n.kind() != AlertEngine.Kind.RESOLVED
                    ? n.withRelated(heldBehind(n.alert().getInstance())) : n);
        }
        return withRelated;
    }

    /** Held messages that may go now; the ones whose alert cleared are dropped quietly. */
    private void release(List<Note> ready, Instant now, Predicate<ObsConfig.Instance> inMaintenance) {
        for (Iterator<Map.Entry<String, Held>> it = held.entrySet().iterator(); it.hasNext(); ) {
            Held h = it.next().getValue();
            Alert a = h.note().alert();
            if (a.getStatus() != Alert.Status.OPEN && a.getStatus() != Alert.Status.DISMISSED) {
                it.remove();
                continue;
            }
            boolean go = h.reason() == Reason.ROOT ? !rootOpen(a.getInstance(), a) : !inMaintenance.test(h.note().in());
            if (go) {
                it.remove();
                ready.add(h.note());
            }
        }
    }

    /** The note after the rules, or null when it is not sent (held, quiet). */
    private Note filter(ObsConfig cfg, Note n, Instant now, Predicate<ObsConfig.Instance> inMaintenance) {
        Alert a = n.alert();
        boolean first = n.kind() == AlertEngine.Kind.OPENED || n.kind() == AlertEngine.Kind.ESCALATED;
        if (first && a.getStatus() != Alert.Status.OPEN) {
            // dismissed, suppressed or cleared while it waited: not sent, nor its clearing
            silent.add(a.getId());
            return null;
        }
        if (inMaintenance.test(n.in())) {
            if (first) {
                held.put(a.getId(), new Held(n, Reason.MAINTENANCE));
            }
            return null;
        }
        if (first && AlertKinds.FOLLOW_EBX_DOWN.contains(AlertKinds.of(a.getRuleKey())) && rootOpen(a.getInstance(), a)) {
            held.put(a.getId(), new Held(n, Reason.ROOT));
            LOG.info("ALERT TOLD WITH EBX DOWN {} {}: {}", n.in().logTag(), a.getRuleKey(), a.getTitle());
            return null;
        }
        if (n.kind() == AlertEngine.Kind.REPEAT && AlertKinds.FOLLOW_EBX_DOWN.contains(AlertKinds.of(a.getRuleKey())) && rootOpen(a.getInstance(), a)) {
            return null;
        }
        if (n.kind() == AlertEngine.Kind.OPENED) {
            String key = n.in().getId() + "|" + a.getRuleKey();
            switch (flaps.opened(key, cfg.getNotify().inUse().getFlapping(), now)) {
                case QUIET -> {
                    silent.add(a.getId());
                    return null;
                }
                case START -> {
                    return new Note(AlertEngine.Kind.FLAPPING, n.in(), a, List.of(), List.of(), "kind.FLAPPING", List.of(String.valueOf(flaps.count(key))));
                }
                default -> {
                    return n;
                }
            }
        }
        return n;
    }

    private boolean rootOpen(String instance, Alert self) {
        Alert root = roots.get(instance);
        return root != null && root != self && !root.getId().equals(self.getId()) && root.getStatus() == Alert.Status.OPEN;
    }

    private List<Alert> heldBehind(String instance) {
        List<Alert> out = new ArrayList<>();
        for (Held h : held.values()) {
            if (h.reason() == Reason.ROOT && h.note().alert().getInstance().equals(instance)) {
                out.add(h.note().alert());
            }
        }
        return out;
    }

    /** How many messages wait or are held (for the screens and tests). */
    synchronized int waiting() {
        return pending.size() + held.size();
    }

    /** Whether nothing waits: the next tick has nothing to do. */
    synchronized boolean idle() {
        return pending.isEmpty() && held.isEmpty();
    }

    private static Duration max(Duration a, Duration b) {
        Duration x = a == null ? Duration.ZERO : a;
        Duration y = b == null ? Duration.ZERO : b;
        return x.compareTo(y) >= 0 ? x : y;
    }
}
