package com.on.ebx.observability.config;

import java.time.Duration;

/**
 * The parts of the notification settings that are about people and time rather than destinations: the people list
 * (obs.people), on-call rotas (obs.notify.rotas) and scheduled maintenance windows (obs.notify.maintenance). Kept out of
 * {@link ObsConfig} so that file does not grow; bound the same way.
 */
public final class NotifyOptions {

    private NotifyOptions() {
    }

    /** One person who can get alerts (obs.people[n]): by email, with their own language, quiet hours and manager. */
    public static class Person {
        /** shown on the screens, and usable in the routes like a destination name */
        private String name;
        private String email;
        /** the sign-in name, so the person sees and changes their own notifications (My notifications) */
        private String login;
        /** en | fr | es; blank = obs.notify.language */
        private String language;
        /** quiet hours, HH:mm-HH:mm in the time zone of this service (22:00-07:00); warnings wait until they end */
        private String quietHours;
        /** the name or sign-in of the person to escalate to when an on-call alert is not acknowledged */
        private String manager;
        /** gets the weekly health summary */
        private boolean weeklySummary;

        public String getName() { return name; }
        public void setName(String name) { this.name = name; }
        public String getEmail() { return email; }
        public void setEmail(String email) { this.email = email; }
        public String getLogin() { return login; }
        public void setLogin(String login) { this.login = login; }
        public String getLanguage() { return language; }
        public void setLanguage(String language) { this.language = language; }
        public String getQuietHours() { return quietHours; }
        public void setQuietHours(String quietHours) { this.quietHours = quietHours; }
        public String getManager() { return manager; }
        public void setManager(String manager) { this.manager = manager; }
        public boolean isWeeklySummary() { return weeklySummary; }
        public void setWeeklySummary(boolean weeklySummary) { this.weeklySummary = weeklySummary; }
    }

    /**
     * An on-call rota (obs.notify.rotas[n]): the people take turns (daily or weekly from the start date). A critical
     * alert goes to the person on call; not acknowledged within escalate-after, it goes to the next person, then to the
     * manager. Usable in the routes like a destination name.
     */
    public static class Rota {
        private String name;
        /** people names or sign-ins, comma separated, in turn order */
        private String people;
        /** daily | weekly */
        private String rotate = "weekly";
        /** when the first person's turn starts, yyyy-MM-ddTHH:mm in the time zone of this service; blank = 2026-01-05T09:00 (a Monday) */
        private String start;
        private Duration escalateAfter = Duration.ofMinutes(15);
        /** the name or sign-in of the last person to call; blank = the manager of the person on call */
        private String manager;

        public String getName() { return name; }
        public void setName(String name) { this.name = name; }
        public String getPeople() { return people; }
        public void setPeople(String people) { this.people = people; }
        public String getRotate() { return rotate; }
        public void setRotate(String rotate) { this.rotate = rotate; }
        public String getStart() { return start; }
        public void setStart(String start) { this.start = start; }
        public Duration getEscalateAfter() { return escalateAfter; }
        public void setEscalateAfter(Duration escalateAfter) { this.escalateAfter = escalateAfter; }
        public String getManager() { return manager; }
        public void setManager(String manager) { this.manager = manager; }
    }

    /**
     * A scheduled maintenance window (obs.notify.maintenance[n]): no message is sent for these environments while it
     * lasts; alerts still open when it ends are sent then. Either once (start and end) or every week (weekly).
     */
    public static class Maintenance {
        /** environment ids or environment types, comma separated, or * */
        private String environments = "*";
        /** once: yyyy-MM-ddTHH:mm in the time zone of this service */
        private String start;
        private String end;
        /** every week: days and hours, "SUN 02:00-04:00" or "SAT,SUN 01:00-05:00" */
        private String weekly;
        private String reason;

        public String getEnvironments() { return environments; }
        public void setEnvironments(String environments) { this.environments = environments; }
        public String getStart() { return start; }
        public void setStart(String start) { this.start = start; }
        public String getEnd() { return end; }
        public void setEnd(String end) { this.end = end; }
        public String getWeekly() { return weekly; }
        public void setWeekly(String weekly) { this.weekly = weekly; }
        public String getReason() { return reason; }
        public void setReason(String reason) { this.reason = reason; }
    }
}
