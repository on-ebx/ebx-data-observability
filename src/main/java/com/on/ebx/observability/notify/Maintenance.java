package com.on.ebx.observability.notify;

import com.on.ebx.observability.config.NotifyOptions;
import com.on.ebx.observability.config.ObsConfig;

import java.time.DayOfWeek;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeParseException;
import java.util.EnumSet;
import java.util.Locale;
import java.util.Set;

/**
 * Scheduled maintenance windows (obs.notify.maintenance): while one covers an environment, no message is sent for it.
 * A window is once (start and end, yyyy-MM-ddTHH:mm) or every week ("SAT,SUN 01:00-05:00"; an end before the start runs
 * past midnight), in the time zone of this service.
 */
public final class Maintenance {

    private Maintenance() {
    }

    /** The window covering this environment now, or null. */
    public static NotifyOptions.Maintenance active(ObsConfig cfg, ObsConfig.Instance in, ZonedDateTime now) {
        for (NotifyOptions.Maintenance m : cfg.getNotify().inUse().getMaintenance()) {
            if (m != null && covers(m, in) && inWindow(m, now)) {
                return m;
            }
        }
        return null;
    }

    /** The window covering this environment now (the clock of this machine), or null. */
    public static NotifyOptions.Maintenance active(ObsConfig cfg, ObsConfig.Instance in) {
        return active(cfg, in, ZonedDateTime.now(ZoneId.systemDefault()));
    }

    /** Whether the window names this environment, its type, or all (*). */
    static boolean covers(NotifyOptions.Maintenance m, ObsConfig.Instance in) {
        String list = m.getEnvironments() == null || m.getEnvironments().isBlank() ? "*" : m.getEnvironments();
        for (String e : list.split(",")) {
            String v = e.trim();
            if (v.equals("*") || v.equalsIgnoreCase(in.getId()) || in.getEnvironment() != null && v.equalsIgnoreCase(in.getEnvironment())) {
                return true;
            }
        }
        return false;
    }

    static boolean inWindow(NotifyOptions.Maintenance m, ZonedDateTime now) {
        if (m.getWeekly() != null && !m.getWeekly().isBlank()) {
            Weekly w = weekly(m.getWeekly());
            return w != null && w.covers(now.toLocalDateTime());
        }
        LocalDateTime start = time(m.getStart());
        LocalDateTime end = time(m.getEnd());
        LocalDateTime t = now.toLocalDateTime();
        return start != null && end != null && !t.isBefore(start) && t.isBefore(end);
    }

    /** A date and time (yyyy-MM-ddTHH:mm or with a space), or null when it cannot be read. */
    public static LocalDateTime time(String s) {
        if (s == null || s.isBlank()) {
            return null;
        }
        try {
            return LocalDateTime.parse(s.trim().replace(' ', 'T'));
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    /** A weekly window: its days and hours. */
    record Weekly(Set<DayOfWeek> days, LocalTime from, LocalTime to) {

        boolean covers(LocalDateTime t) {
            LocalTime now = t.toLocalTime();
            if (!to.isBefore(from)) {
                return days.contains(t.getDayOfWeek()) && !now.isBefore(from) && now.isBefore(to);
            }
            // past midnight: the evening of a listed day, or the early hours of the day after
            return days.contains(t.getDayOfWeek()) && !now.isBefore(from) || days.contains(t.getDayOfWeek().minus(1)) && now.isBefore(to);
        }
    }

    /** "SAT,SUN 01:00-05:00" (or MON-FRI 22:00-23:00), or null when it cannot be read. */
    public static Weekly weekly(String s) {
        String[] parts = s.trim().toUpperCase(Locale.ROOT).split("\\s+");
        if (parts.length != 2 || !parts[1].matches("\\d{1,2}:\\d{2}-\\d{1,2}:\\d{2}")) {
            return null;
        }
        Set<DayOfWeek> days = EnumSet.noneOf(DayOfWeek.class);
        for (String d : parts[0].split(",")) {
            String[] range = d.split("-");
            DayOfWeek a = day(range[0]);
            DayOfWeek b = range.length > 1 ? day(range[1]) : a;
            if (a == null || b == null) {
                return null;
            }
            for (DayOfWeek x = a; ; x = x.plus(1)) {
                days.add(x);
                if (x == b) {
                    break;
                }
            }
        }
        String[] h = parts[1].split("-");
        try {
            return new Weekly(days, LocalTime.parse(pad(h[0])), LocalTime.parse(pad(h[1])));
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    private static DayOfWeek day(String s) {
        for (DayOfWeek d : DayOfWeek.values()) {
            if (s.length() >= 3 && d.name().startsWith(s.substring(0, 3))) {
                return d;
            }
        }
        return null;
    }

    private static String pad(String hhmm) {
        return hhmm.length() == 4 ? "0" + hhmm : hhmm;
    }
}
