package com.on.ebx.observability.notify;

import com.on.ebx.observability.config.NotifyOptions;
import com.on.ebx.observability.config.ObsConfig;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * On-call rotas (obs.notify.rotas): who is on call now (turns of a day or a week from the rota's start), who is next,
 * and who comes after (the rota's manager, else the manager of the person on call).
 */
public final class Oncall {

    /** The start of the turns when a rota has none: a Monday, 09:00. */
    static final LocalDateTime DEFAULT_START = LocalDateTime.of(2026, 1, 5, 9, 0);

    private Oncall() {
    }

    /** The rota of this name (not case sensitive), or null. */
    public static NotifyOptions.Rota find(ObsConfig cfg, String name) {
        if (name == null) {
            return null;
        }
        for (NotifyOptions.Rota r : cfg.getNotify().inUse().getRotas()) {
            if (r != null && r.getName() != null && r.getName().trim().equalsIgnoreCase(name.trim())) {
                return r;
            }
        }
        return null;
    }

    /** The people of a rota in turn order (names not in obs.people are left out). */
    public static List<People.Person> members(ObsConfig cfg, NotifyOptions.Rota r, People people) {
        List<People.Person> out = new ArrayList<>();
        if (r.getPeople() != null) {
            for (String n : r.getPeople().split(",")) {
                People.Person p = people.find(cfg, n);
                if (p != null) {
                    out.add(p);
                }
            }
        }
        return out;
    }

    /** The turn of the rota at this time: 0 for the first person; turns repeat. */
    static int turn(NotifyOptions.Rota r, int size, ZonedDateTime now) {
        if (size == 0) {
            return -1;
        }
        LocalDateTime start = Maintenance.time(r.getStart());
        if (start == null) {
            start = DEFAULT_START;
        }
        Duration period = "daily".equalsIgnoreCase(r.getRotate() == null ? "" : r.getRotate().trim().toLowerCase(Locale.ROOT))
                ? Duration.ofDays(1) : Duration.ofDays(7);
        long passed = Duration.between(start, now.withZoneSameInstant(ZoneId.systemDefault()).toLocalDateTime()).toMinutes();
        long turns = Math.floorDiv(passed, period.toMinutes());
        return (int) Math.floorMod(turns, (long) size);
    }

    /**
     * Who to call at this escalation level: 0 the person on call, 1 the next one, 2 the manager; null when there is
     * nobody (more).
     */
    public static People.Person at(ObsConfig cfg, NotifyOptions.Rota r, People people, int level, ZonedDateTime now) {
        List<People.Person> m = members(cfg, r, people);
        int t = turn(r, m.size(), now);
        if (t < 0) {
            return null;
        }
        if (level == 0) {
            return m.get(t);
        }
        if (level == 1) {
            return m.size() > 1 ? m.get((t + 1) % m.size()) : null;
        }
        if (level == 2) {
            String manager = r.getManager() != null && !r.getManager().isBlank() ? r.getManager() : m.get(t).manager();
            return people.find(cfg, manager);
        }
        return null;
    }
}
