package com.on.ebx.observability.notify;

import com.on.ebx.observability.alert.Alert;
import com.on.ebx.observability.alert.AlertEngine;
import com.on.ebx.observability.config.NotifyOptions;
import com.on.ebx.observability.config.ObsConfig;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Escalation of critical alerts sent to an on-call rota: when nobody acknowledges within the rota's escalate-after
 * (15 min), the next person in the rota gets it, then, after the same wait, the manager. Acknowledging, or the alert
 * clearing, stops it.
 */
final class Escalator {

    /** One critical alert being followed: where it went and how far it got. */
    private record Watch(Alert alert, ObsConfig.Instance in, String rota, int level, Instant since) { }

    /** One message to send: the note, and the person to send it to. */
    record Call(Note note, People.Person person, String rota) { }

    private final Map<String, Watch> watching = new LinkedHashMap<>();

    /** Starts following a critical alert sent to a rota (once per alert and rota). */
    synchronized void track(Alert a, ObsConfig.Instance in, String rota, Instant now) {
        if (a.getSeverity() == Alert.Severity.CRITICAL) {
            watching.putIfAbsent(a.getId() + "|" + rota.toLowerCase(), new Watch(a, in, rota, 0, now));
        }
    }

    /** The calls due now; alerts acknowledged, cleared, or with nobody left to call are no longer followed. */
    synchronized List<Call> due(ObsConfig cfg, People people, Instant now) {
        List<Call> out = new ArrayList<>();
        ZonedDateTime zoned = ZonedDateTime.ofInstant(now, ZoneId.systemDefault());
        for (Iterator<Map.Entry<String, Watch>> it = watching.entrySet().iterator(); it.hasNext(); ) {
            Watch w = it.next().getValue();
            NotifyOptions.Rota r = Oncall.find(cfg, w.rota());
            if (r == null || w.alert().getStatus() != Alert.Status.OPEN || w.alert().getAckBy() != null) {
                it.remove();
                continue;
            }
            Duration after = r.getEscalateAfter() == null || r.getEscalateAfter().isZero() ? Duration.ofMinutes(15) : r.getEscalateAfter();
            if (w.since().plus(after).isAfter(now)) {
                continue;
            }
            int level = w.level() + 1;
            People.Person p = Oncall.at(cfg, r, people, level, zoned);
            if (p == null && level == 1) {
                level = 2;
                p = Oncall.at(cfg, r, people, level, zoned);
            }
            if (p == null) {
                it.remove();
                continue;
            }
            Note n = Note.of(AlertEngine.Kind.ESCALATION, w.in(), w.alert()).withExtra("kind.ESCALATION", AlertEngine.human(after.getSeconds()));
            out.add(new Call(n, p, w.rota()));
            if (level >= 2) {
                it.remove();
            } else {
                watching.put(w.alert().getId() + "|" + w.rota().toLowerCase(), new Watch(w.alert(), w.in(), w.rota(), level, now));
            }
        }
        return out;
    }

    /** How many alerts are being followed (for the screens and tests). */
    synchronized int size() {
        return watching.size();
    }
}
