package com.on.ebx.observability.api;

import com.on.ebx.observability.config.NotifyOptions;
import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.notify.AlertKinds;
import com.on.ebx.observability.notify.Maintenance;
import com.on.ebx.observability.notify.Oncall;
import com.on.ebx.observability.notify.People;
import com.on.ebx.observability.notify.Texts;

import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The parts of the Alerts and Notifications screen about people and time: the people list, on-call rotas, maintenance
 * windows and the delivery options. Reads the settings into views and checks the forms into setting values (a null
 * value removes the setting), so {@link NotifyController} stays thin.
 */
final class NotifyForms {

    static final String EMAIL_PATTERN = "[^@\\s]+@[^@\\s]+\\.[^@\\s]+";

    private NotifyForms() {
    }

    /** A person as the screen shows and saves it. */
    public record PersonForm(String name, String email, String login, String language, String quietHours, String manager, Boolean weeklySummary) { }

    /** An on-call rota; onCallNow is shown, not saved. */
    public record RotaForm(String name, String people, String rotate, String start, String escalateAfter, String manager, String onCallNow) { }

    /** A maintenance window; activeNow is shown, not saved. */
    public record WindowForm(String environments, String start, String end, String weekly, String reason, Boolean activeNow) { }

    /** The delivery options (the wait per kind of alert as 5m, 1h...). */
    public record OptionsForm(Map<String, String> waits, String groupWindow, Boolean repeatBackoff, Integer hourlyLimit, Integer flapping,
                              Boolean aiSummary, String weeklySummary, String language, String publicUrl) { }

    // ------------------------------------------------------------------ reading

    static List<PersonForm> people(ObsConfig c) {
        List<PersonForm> out = new ArrayList<>();
        for (NotifyOptions.Person p : c.getPeople()) {
            if (p != null) {
                out.add(new PersonForm(p.getName(), p.getEmail(), p.getLogin(), p.getLanguage(), p.getQuietHours(), p.getManager(), p.isWeeklySummary()));
            }
        }
        return out;
    }

    static List<RotaForm> rotas(ObsConfig c, People people) {
        List<RotaForm> out = new ArrayList<>();
        ZonedDateTime now = ZonedDateTime.now(ZoneId.systemDefault());
        for (NotifyOptions.Rota r : c.getNotify().getRotas()) {
            if (r != null) {
                People.Person p = Oncall.at(c, r, people, 0, now);
                out.add(new RotaForm(r.getName(), r.getPeople(), r.getRotate(), r.getStart(), Durations.text(r.getEscalateAfter()), r.getManager(),
                        p == null ? null : p.name()));
            }
        }
        return out;
    }

    static List<WindowForm> windows(ObsConfig c) {
        List<WindowForm> out = new ArrayList<>();
        ZonedDateTime now = ZonedDateTime.now(ZoneId.systemDefault());
        for (NotifyOptions.Maintenance m : c.getNotify().getMaintenance()) {
            if (m != null) {
                boolean active = c.getInstances().stream().anyMatch(in -> Maintenance.active(single(m), in, now) != null);
                out.add(new WindowForm(m.getEnvironments(), m.getStart(), m.getEnd(), m.getWeekly(), m.getReason(), active));
            }
        }
        return out;
    }

    /** Settings with only this window, to ask whether it covers an environment now. */
    private static ObsConfig single(NotifyOptions.Maintenance m) {
        ObsConfig one = new ObsConfig();
        one.getNotify().getMaintenance().add(m);
        return one;
    }

    static OptionsForm options(ObsConfig c) {
        Map<String, String> wait = new LinkedHashMap<>();
        c.getNotify().getWait().forEach((k, v) -> wait.put(k, Durations.text(v)));
        ObsConfig.Notify n = c.getNotify();
        return new OptionsForm(wait, Durations.text(n.getGroupWindow()), n.isRepeatBackoff(), n.getHourlyLimit(), n.getFlapping(), n.isAiSummary(),
                "off".equalsIgnoreCase(n.getWeeklySummary()) ? "" : n.getWeeklySummary(), n.getLanguage(), c.getServer().getPublicUrl());
    }

    // ------------------------------------------------------------------ checking and writing

    /** The people settings; returns their names, lower case (usable in routes and rotas). */
    static Set<String> people(Map<String, String> v, List<PersonForm> list, ObsConfig c) {
        Set<String> names = new HashSet<>();
        for (int i = 0; i < list.size(); i++) {
            PersonForm p = list.get(i);
            String name = trim(p.name());
            if (name == null || name.contains(",") || name.length() > 60) {
                throw new IllegalArgumentException("Give each person a short name without commas.");
            }
            if (!names.add(name.toLowerCase(Locale.ROOT))) {
                throw new IllegalArgumentException("Two people are named '" + name + "': give each their own name.");
            }
            if (trim(p.email()) == null || !p.email().trim().matches(EMAIL_PATTERN)) {
                throw new IllegalArgumentException("Type the email address of " + name + ".");
            }
            language(p.language(), name);
            if (trim(p.quietHours()) != null && People.hours(p.quietHours()) == null) {
                throw new IllegalArgumentException("Quiet hours of " + name + " are written like 22:00-07:00.");
            }
            String k = "obs.people[" + i + "].";
            v.put(k + "name", name);
            v.put(k + "email", p.email().trim());
            v.put(k + "login", trim(p.login()));
            v.put(k + "language", trim(p.language()));
            v.put(k + "quiet-hours", trim(p.quietHours()));
            v.put(k + "manager", trim(p.manager()));
            v.put(k + "weekly-summary", Boolean.TRUE.equals(p.weeklySummary()) ? "true" : null);
        }
        clear(v, "obs.people[", list.size(), c.getPeople().size(), "name", "email", "login", "language", "quiet-hours", "manager", "weekly-summary");
        return names;
    }

    /** The rota settings; returns their names, lower case. Each person in a rota is in the people list. */
    static Set<String> rotas(Map<String, String> v, List<RotaForm> list, Set<String> people, ObsConfig c) {
        Set<String> names = new HashSet<>();
        for (int i = 0; i < list.size(); i++) {
            RotaForm r = list.get(i);
            String name = trim(r.name());
            if (name == null || name.contains(",") || name.length() > 60 || !names.add(name.toLowerCase(Locale.ROOT))) {
                throw new IllegalArgumentException("Give each on-call rota its own short name without commas.");
            }
            List<String> members = new ArrayList<>();
            for (String m : (r.people() == null ? "" : r.people()).split(",")) {
                if (!m.isBlank()) {
                    if (!people.contains(m.trim().toLowerCase(Locale.ROOT))) {
                        throw new IllegalArgumentException("'" + m.trim() + "' in rota " + name + " is not in the people list.");
                    }
                    members.add(m.trim());
                }
            }
            if (members.isEmpty()) {
                throw new IllegalArgumentException("Choose the people of rota " + name + ".");
            }
            String rotate = trim(r.rotate()) == null ? "weekly" : r.rotate().trim().toLowerCase(Locale.ROOT);
            if (!rotate.equals("daily") && !rotate.equals("weekly")) {
                throw new IllegalArgumentException("Rota " + name + " changes daily or weekly.");
            }
            if (trim(r.start()) != null && Maintenance.time(r.start()) == null) {
                throw new IllegalArgumentException("The start of rota " + name + " is a date and time, like 2026-01-05T09:00.");
            }
            String k = "obs.notify.rotas[" + i + "].";
            v.put(k + "name", name);
            v.put(k + "people", String.join(", ", members));
            v.put(k + "rotate", rotate.equals("weekly") ? null : rotate);
            v.put(k + "start", trim(r.start()));
            v.put(k + "escalate-after", duration(r.escalateAfter()));
            v.put(k + "manager", trim(r.manager()));
        }
        clear(v, "obs.notify.rotas[", list.size(), c.getNotify().getRotas().size(), "name", "people", "rotate", "start", "escalate-after", "manager");
        return names;
    }

    /** The maintenance windows: each weekly ("SAT,SUN 01:00-05:00") or once (a start before its end). */
    static void windows(Map<String, String> v, List<WindowForm> list, ObsConfig c) {
        for (int i = 0; i < list.size(); i++) {
            WindowForm w = list.get(i);
            String weekly = trim(w.weekly());
            if (weekly != null && Maintenance.weekly(weekly) == null) {
                throw new IllegalArgumentException("A weekly window is written like SUN 02:00-04:00 or SAT,SUN 01:00-05:00.");
            }
            if (weekly == null && (Maintenance.time(w.start()) == null || Maintenance.time(w.end()) == null
                    || !Maintenance.time(w.start()).isBefore(Maintenance.time(w.end())))) {
                throw new IllegalArgumentException("A maintenance window has a start before its end (2026-12-20T22:00), or a weekly time.");
            }
            String k = "obs.notify.maintenance[" + i + "].";
            String envs = trim(w.environments());
            if (envs != null && !envs.matches("[A-Za-z0-9_*,\\s-]+")) {
                throw new IllegalArgumentException("'" + envs + "' is not a list of environments.");
            }
            v.put(k + "environments", envs == null || envs.equals("*") ? null : envs);
            v.put(k + "start", weekly == null ? w.start().trim() : null);
            v.put(k + "end", weekly == null ? w.end().trim() : null);
            v.put(k + "weekly", weekly);
            v.put(k + "reason", trim(w.reason()));
        }
        clear(v, "obs.notify.maintenance[", list.size(), c.getNotify().getMaintenance().size(), "environments", "start", "end", "weekly", "reason");
    }

    /** The delivery options. */
    static void options(Map<String, String> v, OptionsForm o) {
        for (String kind : AlertKinds.ALL) {
            String w = o.waits() == null ? null : o.waits().get(kind);
            v.put("obs.notify.wait." + kind, duration(w));
        }
        v.put("obs.notify.group-window", duration(o.groupWindow()));
        v.put("obs.notify.repeat-backoff", o.repeatBackoff() == null || o.repeatBackoff() ? null : "false");
        v.put("obs.notify.hourly-limit", number(o.hourlyLimit(), 20, "The hourly limit"));
        v.put("obs.notify.flapping", number(o.flapping(), 4, "The flapping limit"));
        v.put("obs.notify.ai-summary", Boolean.TRUE.equals(o.aiSummary()) ? "true" : null);
        String weekly = trim(o.weeklySummary());
        if (weekly != null && !weekly.toUpperCase(Locale.ROOT).matches("(MON|TUE|WED|THU|FRI|SAT|SUN)[A-Z]*\\s+\\d{1,2}:\\d{2}")) {
            throw new IllegalArgumentException("The weekly summary time is written like MON 08:00.");
        }
        v.put("obs.notify.weekly-summary", weekly == null ? "off" : weekly.equalsIgnoreCase("MON 08:00") ? null : weekly);
        language(o.language(), "messages");
        v.put("obs.notify.language", trim(o.language()) == null || "en".equals(o.language().trim()) ? null : o.language().trim());
        String url = trim(o.publicUrl());
        if (url != null && !url.toLowerCase(Locale.ROOT).matches("https?://[^\\s]+")) {
            throw new IllegalArgumentException("The address of this service starts with https:// (or http://).");
        }
        v.put("obs.server.public-url", url);
    }

    private static void language(String l, String who) {
        if (trim(l) != null && !Texts.LANGUAGES.contains(l.trim().toLowerCase(Locale.ROOT))) {
            throw new IllegalArgumentException("The language of " + who + " is en, fr or es.");
        }
    }

    private static String number(Integer n, int def, String what) {
        if (n == null) {
            return null;
        }
        if (n < 0 || n > 10000) {
            throw new IllegalArgumentException(what + " is a number from 0 (off) to 10000.");
        }
        return n == def ? null : String.valueOf(n);
    }

    /** Removes the keys of the list entries from {@code from} to {@code to} (entries no longer there). */
    static void clear(Map<String, String> v, String prefix, int from, int to, String... keys) {
        for (int i = from; i < to; i++) {
            for (String k : keys) {
                v.put(prefix + i + "]." + k, null);
            }
        }
    }

    /** A duration as written (15m, 1h, 0), or null when blank. */
    static String duration(String s) {
        if (s == null || s.isBlank()) {
            return null;
        }
        String t = s.trim();
        if (!t.matches("\\d+\\s*(ms|s|m|h|d)?")) {
            throw new IllegalArgumentException("'" + t + "' is not a duration; examples: 15m, 1h, 0 (off).");
        }
        return t;
    }

    static String trim(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
