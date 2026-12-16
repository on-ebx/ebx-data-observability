package com.on.ebx.observability.api;

import com.on.ebx.observability.alert.Alert;
import com.on.ebx.observability.alert.AlertEngine;
import com.on.ebx.observability.config.ConfigService;
import com.on.ebx.observability.config.NotifyOptions;
import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.notify.AlertKinds;
import com.on.ebx.observability.notify.Oncall;
import com.on.ebx.observability.notify.People;
import com.on.ebx.observability.notify.NotifyPlan;
import com.on.ebx.observability.notify.Texts;
import com.on.ebx.observability.store.ObsStore;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * My notifications: what the signed-in person gets, and their own choices (language, quiet hours, weekly summary,
 * mutes); and acknowledging an alert (from the dashboard or the link in a message, after sign-in). For every signed-in
 * person: these change only their own choices, or say "I am on it" for an alert.
 */
@RestController
@RequestMapping("/api/v1/me")
public class MyNotifyController {

    /** At most this many mutes per person, each value at most this long (they are read at every sending). */
    static final int MAX_MUTES = 50;
    static final int MAX_VALUE = 100;

    private final ConfigService config;
    private final People people;
    private final AlertEngine alerts;
    private final ObsStore store;

    public MyNotifyController(ConfigService config, People people, AlertEngine alerts, ObsStore store) {
        this.config = config;
        this.people = people;
        this.alerts = alerts;
        this.store = store;
    }

    /** Where my alerts come from: an environment type, its severities, and through which name (me, or a rota I am in). */
    public record Route(String environmentType, boolean critical, boolean warning, String via) { }

    /** A rota I am in, and who is on call now. */
    public record MyRota(String name, String onCallNow, boolean me) { }

    /**
     * What the screen shows: me (null when I am not in the people list), my choices, my routes and rotas.
     *
     * @param person the people-list entry that matches my sign-in, or null
     */
    public record Mine(String login, NotifyForms.PersonForm person, People.Prefs prefs, List<Route> routes, List<MyRota> rotas,
                       List<String> languages) { }

    /** My choices from the screen; blank keeps the people list's value. */
    public record PrefsForm(String language, String quietHours, Boolean quietCritical, Boolean weeklySummary) { }

    /** A mute: env (an environment id), rule (a rule like ebx-slow) or alert (an alert id), for some hours (at most 7 days). */
    public record MuteForm(String what, String value, Integer hours) { }

    @GetMapping("/notifications")
    public Mine mine(Authentication who) {
        String login = login(who);
        ObsConfig c = config.get();
        People.Person me = people.byLogin(login);
        NotifyForms.PersonForm pf = me == null ? null
                : new NotifyForms.PersonForm(me.name(), me.email(), me.login(), me.language(), me.quietHours(), me.manager(), me.weeklySummary());
        return new Mine(login, pf, people.prefs(login), me == null ? List.of() : routes(c, me), me == null ? List.of() : rotas(c, me), Texts.LANGUAGES);
    }

    @PutMapping("/notifications")
    public Mine save(@RequestBody PrefsForm f, Authentication who) {
        String login = login(who);
        if (f == null) {
            throw new IllegalArgumentException("Nothing to save.");
        }
        if (f.language() != null && !f.language().isBlank() && !Texts.LANGUAGES.contains(f.language().trim().toLowerCase(Locale.ROOT))) {
            throw new IllegalArgumentException("Choose English, French or Spanish.");
        }
        if (f.quietHours() != null && !f.quietHours().isBlank() && People.hours(f.quietHours()) == null) {
            throw new IllegalArgumentException("Quiet hours are written like 22:00-07:00.");
        }
        People.Prefs old = people.prefs(login);
        people.save(login, new People.Prefs(blank(f.language()), blank(f.quietHours()), f.quietCritical(), f.weeklySummary(), old.mutes()));
        return mine(who);
    }

    @PostMapping("/mutes")
    public Mine mute(@RequestBody MuteForm f, Authentication who) {
        String login = login(who);
        if (f == null || f.what() == null || !List.of("env", "rule", "alert").contains(f.what()) || f.value() == null || f.value().isBlank()) {
            throw new IllegalArgumentException("Choose an environment, a rule or an alert to mute.");
        }
        int hours = f.hours() == null ? 4 : f.hours();
        if (hours < 1 || hours > 24 * 7) {
            throw new IllegalArgumentException("Mute for 1 hour to 7 days.");
        }
        String value = "rule".equals(f.what()) ? AlertKinds.base(f.value().trim()) : f.value().trim();
        if (value.length() > MAX_VALUE || !value.matches("[A-Za-z0-9_.:|-]+")) {
            throw new IllegalArgumentException("Choose an environment, a rule or an alert from the dashboard.");
        }
        People.Prefs p = people.prefs(login);
        if (p.mutes().size() >= MAX_MUTES) {
            throw new IllegalStateException("You have " + MAX_MUTES + " mutes already: remove one first.");
        }
        List<People.Mute> mutes = new ArrayList<>(p.mutes().stream().filter(m -> !(m.what().equals(f.what()) && value.equalsIgnoreCase(m.value()))).toList());
        mutes.add(new People.Mute(f.what(), value, System.currentTimeMillis() + Duration.ofHours(hours).toMillis()));
        people.save(login, new People.Prefs(p.language(), p.quietHours(), p.quietCritical(), p.weeklySummary(), mutes));
        return mine(who);
    }

    @DeleteMapping("/mutes")
    public Mine unmute(@RequestParam String what, @RequestParam String value, Authentication who) {
        String login = login(who);
        People.Prefs p = people.prefs(login);
        List<People.Mute> mutes = p.mutes().stream().filter(m -> !(m.what().equals(what) && m.value().equalsIgnoreCase(value))).toList();
        people.save(login, new People.Prefs(p.language(), p.quietHours(), p.quietCritical(), p.weeklySummary(), mutes));
        return mine(who);
    }

    /** One alert, for the page a message's link opens (anyone signed in sees the alerts). */
    @GetMapping("/alerts/{id}")
    public Alert alert(@PathVariable String id) {
        Alert a = store.alert(id);
        if (a == null) {
            throw new IllegalStateException("This alert is no longer kept: it may have cleared long ago.");
        }
        return a;
    }

    /** I am on it: the alert is no longer repeated or escalated, and the people who got it are told. */
    @PostMapping("/alerts/{id}/ack")
    public Alert acknowledge(@PathVariable String id, Authentication who) {
        return alerts.acknowledge(config.get(), id, login(who));
    }

    private static String login(Authentication who) {
        if (who == null || who.getName() == null) {
            throw new SecurityException("Sign in first.");
        }
        return who.getName();
    }

    /** The routes that name me, or a rota I am in. */
    private static List<Route> routes(ObsConfig c, People.Person me) {
        List<Route> out = new ArrayList<>();
        NotifyPlan plan = NotifyPlan.inUse(c);
        List<String> mine = new ArrayList<>(List.of(me.name()));
        for (NotifyOptions.Rota r : c.getNotify().inUse().getRotas()) {
            if (r != null && r.getName() != null && r.getPeople() != null
                    && List.of(r.getPeople().split("\\s*,\\s*")).stream().anyMatch(n -> n.equalsIgnoreCase(me.name()) || n.equalsIgnoreCase(me.login()))) {
                mine.add(r.getName().trim());
            }
        }
        for (NotifyPlan.Rule rule : plan.routes()) {
            for (String via : mine) {
                boolean crit = rule.critical().stream().anyMatch(via::equalsIgnoreCase);
                boolean warn = rule.warning().stream().anyMatch(via::equalsIgnoreCase);
                if (crit || warn) {
                    out.add(new Route(rule.environmentType(), crit, warn, via));
                }
            }
        }
        return out;
    }

    private List<MyRota> rotas(ObsConfig c, People.Person me) {
        List<MyRota> out = new ArrayList<>();
        ZonedDateTime now = ZonedDateTime.now(ZoneId.systemDefault());
        for (NotifyOptions.Rota r : c.getNotify().inUse().getRotas()) {
            if (r == null || r.getName() == null) {
                continue;
            }
            boolean in = Oncall.members(c, r, people).stream().anyMatch(p -> p.name().equals(me.name()));
            if (in) {
                People.Person on = Oncall.at(c, r, people, 0, now);
                out.add(new MyRota(r.getName(), on == null ? null : on.name(), on != null && on.name().equals(me.name())));
            }
        }
        return out;
    }

    private static String blank(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
