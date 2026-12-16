package com.on.ebx.observability.config;

import com.on.ebx.observability.config.ConfigValidator.Level;
import com.on.ebx.observability.config.ConfigValidator.Warning;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * The checks of the notification settings about people and time (for {@link ConfigValidator}): the people list,
 * on-call rotas, maintenance windows, waits per kind of alert, languages and the public address. A warning only for a
 * value that cannot work, with the fix in its text.
 */
final class NotifyChecks {

    private static final Set<String> KINDS = Set.of("ebx", "database", "memory", "threads", "disk", "license", "logs", "data", "failover", "other");
    private static final Set<String> LANGUAGES = Set.of("en", "fr", "es");
    private static final Set<String> MODES = Set.of("now", "digest", "dashboard");

    private NotifyChecks() {
    }

    /** Checks these settings; returns the names of people and rotas (lower case), which the routes may use. */
    static Set<String> check(ObsConfig c, List<Warning> w) {
        Set<String> people = people(c, w);
        Set<String> names = new HashSet<>(people);
        List<NotifyOptions.Rota> rotas = c.getNotify().getRotas();
        for (int i = 0; i < rotas.size(); i++) {
            NotifyOptions.Rota r = rotas.get(i);
            String p = "obs.notify.rotas[" + i + "]";
            if (r == null || blank(r.getName())) {
                w.add(new Warning(Level.ERROR, p + ".name", "Give this on-call rota a name; the routes use it."));
                continue;
            }
            names.add(r.getName().trim().toLowerCase(Locale.ROOT));
            for (String n : (r.getPeople() == null ? "" : r.getPeople()).split(",")) {
                if (!n.isBlank() && !people.contains(n.trim().toLowerCase(Locale.ROOT)) && !logins(c).contains(n.trim().toLowerCase(Locale.ROOT))) {
                    w.add(new Warning(Level.ERROR, p + ".people", "'" + n.trim() + "' in rota " + r.getName() + " is not in the people list (obs.people)."));
                }
            }
            if (!blank(r.getStart()) && time(r.getStart()) == null) {
                w.add(new Warning(Level.ERROR, p + ".start", "Write the start of rota " + r.getName() + " like 2026-01-05T09:00."));
            }
        }
        windows(c, w);
        options(c, w);
        standardNames(c, names, w);
        return names;
    }

    /** Standard mode sends to destinations only: a route that names a person or a rota sends them nothing until Advanced. */
    private static void standardNames(ObsConfig c, Set<String> peopleAndRotas, List<Warning> w) {
        if (c.getNotify().advanced()) {
            return;
        }
        List<ObsConfig.Route> rs = c.getNotify().getRoutes();
        for (int i = 0; i < rs.size(); i++) {
            ObsConfig.Route r = rs.get(i);
            for (String list : new String[] {r == null ? null : r.getCritical(), r == null ? null : r.getWarning()}) {
                for (String n : list == null ? new String[0] : list.split(",")) {
                    if (peopleAndRotas.contains(n.trim().toLowerCase(Locale.ROOT))) {
                        w.add(new Warning(Level.WARNING, "obs.notify.routes[" + i + "]", "'" + n.trim()
                                + "' is a person or an on-call rota: they get alerts in Advanced mode only (Configuration > Alerts and Notifications)."));
                    }
                }
            }
        }
    }

    private static Set<String> people(ObsConfig c, List<Warning> w) {
        Set<String> names = new HashSet<>();
        for (int i = 0; i < c.getPeople().size(); i++) {
            NotifyOptions.Person p = c.getPeople().get(i);
            String k = "obs.people[" + i + "]";
            if (p == null || blank(p.getName())) {
                w.add(new Warning(Level.ERROR, k + ".name", "Give this person a name; the routes and rotas use it."));
                continue;
            }
            if (!names.add(p.getName().trim().toLowerCase(Locale.ROOT))) {
                w.add(new Warning(Level.ERROR, k + ".name", "Two people are named '" + p.getName().trim() + "': give each their own name."));
            }
            if (blank(p.getEmail()) || !p.getEmail().trim().matches("[^@\\s]+@[^@\\s]+\\.[^@\\s]+")) {
                w.add(new Warning(Level.ERROR, k + ".email", p.getName() + " has no valid email address, so nothing is sent to them."));
            }
            if (!blank(p.getLanguage()) && !LANGUAGES.contains(p.getLanguage().trim().toLowerCase(Locale.ROOT))) {
                w.add(new Warning(Level.WARNING, k + ".language", "The language of " + p.getName() + " is en, fr or es; English is used."));
            }
            if (!blank(p.getQuietHours()) && !p.getQuietHours().trim().matches("\\d{1,2}:\\d{2}\\s*-\\s*\\d{1,2}:\\d{2}")) {
                w.add(new Warning(Level.WARNING, k + ".quiet-hours", "Write the quiet hours of " + p.getName() + " like 22:00-07:00; they are not used now."));
            }
        }
        return names;
    }

    private static Set<String> logins(ObsConfig c) {
        Set<String> out = new HashSet<>();
        c.getPeople().stream().filter(p -> p != null && !blank(p.getLogin())).forEach(p -> out.add(p.getLogin().trim().toLowerCase(Locale.ROOT)));
        return out;
    }

    private static void windows(ObsConfig c, List<Warning> w) {
        List<NotifyOptions.Maintenance> ms = c.getNotify().getMaintenance();
        for (int i = 0; i < ms.size(); i++) {
            NotifyOptions.Maintenance m = ms.get(i);
            String k = "obs.notify.maintenance[" + i + "]";
            if (m == null) {
                continue;
            }
            if (!blank(m.getWeekly())) {
                if (!m.getWeekly().trim().toUpperCase(Locale.ROOT).matches("[A-Z,-]+\\s+\\d{1,2}:\\d{2}-\\d{1,2}:\\d{2}")) {
                    w.add(new Warning(Level.ERROR, k + ".weekly", "Write the weekly window like SUN 02:00-04:00 or SAT,SUN 01:00-05:00."));
                }
            } else if (time(m.getStart()) == null || time(m.getEnd()) == null) {
                w.add(new Warning(Level.ERROR, k + ".start", "A maintenance window needs a start and an end (2026-12-20T22:00), or a weekly time."));
            }
        }
    }

    private static void options(ObsConfig c, List<Warning> w) {
        ObsConfig.Notify n = c.getNotify();
        if (!blank(n.getMode()) && !Set.of("standard", "advanced").contains(n.getMode().trim().toLowerCase(Locale.ROOT))) {
            w.add(new Warning(Level.WARNING, "obs.notify.mode", "Use standard or advanced; standard is used."));
        }
        n.getWait().forEach((kind, d) -> {
            if (!KINDS.contains(kind)) {
                w.add(new Warning(Level.WARNING, "obs.notify.wait." + kind, "'" + kind + "' is not a kind of alert; use " + String.join(", ", KINDS.stream().sorted().toList()) + "."));
            } else if (d != null && d.compareTo(Duration.ofHours(1)) > 0) {
                w.add(new Warning(Level.WARNING, "obs.notify.wait." + kind, "Waiting more than an hour before sending " + kind + " alerts may tell people too late."));
            }
        });
        for (int i = 0; i < n.getRoutes().size(); i++) {
            ObsConfig.Route r = n.getRoutes().get(i);
            if (r == null) {
                continue;
            }
            for (var e : r.getDelivery().entrySet()) {
                if (!KINDS.contains(e.getKey()) || e.getValue() == null || !MODES.contains(e.getValue().trim().toLowerCase(Locale.ROOT))) {
                    w.add(new Warning(Level.WARNING, "obs.notify.routes[" + i + "].delivery." + e.getKey(),
                            "Use a kind of alert and now, digest or dashboard; this line is not used."));
                }
            }
        }
        if (!blank(n.getLanguage()) && !LANGUAGES.contains(n.getLanguage().trim().toLowerCase(Locale.ROOT))) {
            w.add(new Warning(Level.WARNING, "obs.notify.language", "The language of messages is en, fr or es; English is used."));
        }
        String url = c.getServer().getPublicUrl();
        if (!blank(url) && !url.trim().toLowerCase(Locale.ROOT).matches("https?://\\S+")) {
            w.add(new Warning(Level.ERROR, "obs.server.public-url", "The address of this service starts with https:// (for the links in messages)."));
        }
    }

    private static LocalDateTime time(String s) {
        if (blank(s)) {
            return null;
        }
        try {
            return LocalDateTime.parse(s.trim().replace(' ', 'T'));
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
