package com.on.ebx.observability.notify;

import com.on.ebx.observability.alert.Alert;
import com.on.ebx.observability.config.ConfigService;
import com.on.ebx.observability.config.NotifyOptions;
import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.store.ObsStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;

/**
 * The people who get alerts (obs.people) and what each chose for themselves (My notifications): language, quiet
 * hours, the weekly summary, and mutes (an environment, a rule or one alert, for some hours). The choices are kept per
 * sign-in in the store, so a person changes them without an administrator and without touching the settings file.
 */
@Service
public class People {

    private static final Logger LOG = LoggerFactory.getLogger(People.class);
    private static final String PREF = "notify";

    private final ConfigService config;
    private final ObsStore store;
    private final ObjectMapper mapper;

    /** One mute: what (env, rule or alert), which one, and until when (epoch ms). */
    public record Mute(String what, String value, long until) { }

    /**
     * What a person chose; null fields keep the settings of obs.people.
     *
     * @param quietCritical critical alerts wait for the end of the quiet hours too (off: critical alerts always reach the person)
     */
    public record Prefs(String language, String quietHours, Boolean quietCritical, Boolean weeklySummary, List<Mute> mutes) {

        public static Prefs none() {
            return new Prefs(null, null, null, null, List.of());
        }

        public List<Mute> mutes() {
            return mutes == null ? List.of() : mutes;
        }
    }

    /** A person with their own choices applied. */
    public record Person(String name, String email, String login, String language, String quietHours, boolean quietCritical,
                         boolean weeklySummary, String manager, List<Mute> mutes) {

        /** The key of the person in the delivery log and the hourly limit. */
        public String key() {
            return "person:" + name;
        }
    }

    public People(ConfigService config, ObsStore store, ObjectMapper mapper) {
        this.config = config;
        this.store = store;
        this.mapper = mapper;
    }

    /** Everyone in obs.people (the ones without a name or an email are left out). */
    public List<Person> all(ObsConfig cfg) {
        List<Person> out = new ArrayList<>();
        for (NotifyOptions.Person p : cfg.peopleInUse()) {
            if (p != null && p.getName() != null && !p.getName().isBlank() && p.getEmail() != null && !p.getEmail().isBlank()) {
                out.add(effective(cfg, p));
            }
        }
        return out;
    }

    /** The person of this name or sign-in (not case sensitive), or null. */
    public Person find(ObsConfig cfg, String nameOrLogin) {
        if (nameOrLogin == null || nameOrLogin.isBlank()) {
            return null;
        }
        String k = nameOrLogin.trim();
        for (Person p : all(cfg)) {
            if (p.name().equalsIgnoreCase(k) || p.login() != null && p.login().equalsIgnoreCase(k)) {
                return p;
            }
        }
        return null;
    }

    /** The person signed in with this login, or null. */
    public Person byLogin(String login) {
        if (login == null) {
            return null;
        }
        for (Person p : all(config.get())) {
            if (p.login() != null && p.login().equalsIgnoreCase(login)) {
                return p;
            }
        }
        return null;
    }

    /** What this sign-in chose (none yet: all null). */
    public Prefs prefs(String login) {
        String v = login == null ? null : store.pref(login, PREF);
        if (v == null) {
            return Prefs.none();
        }
        try {
            return mapper.readValue(v, Prefs.class);
        } catch (RuntimeException e) {
            LOG.warn("The notification choices of {} cannot be read; they are ignored: {}", login, e.getMessage());
            return Prefs.none();
        }
    }

    /** Saves what this sign-in chose; mutes that ended are dropped. */
    public void save(String login, Prefs p) {
        long now = System.currentTimeMillis();
        List<Mute> live = p.mutes().stream().filter(m -> m.until() > now).toList();
        store.savePref(login, PREF, mapper.writeValueAsString(new Prefs(p.language(), p.quietHours(), p.quietCritical(), p.weeklySummary(), live)));
    }

    private Person effective(ObsConfig cfg, NotifyOptions.Person p) {
        Prefs mine = p.getLogin() == null || p.getLogin().isBlank() ? Prefs.none() : prefs(p.getLogin());
        String lang = Texts.lang(first(mine.language(), p.getLanguage(), cfg.getNotify().inUse().getLanguage()));
        return new Person(p.getName().trim(), p.getEmail().trim(), blankToNull(p.getLogin()), lang, first(mine.quietHours(), p.getQuietHours(), null),
                Boolean.TRUE.equals(mine.quietCritical()), mine.weeklySummary() != null ? mine.weeklySummary() : p.isWeeklySummary(),
                blankToNull(p.getManager()), mine.mutes());
    }

    /** Whether this person muted this alert (its environment, its rule, or the alert itself) at this time. */
    public static boolean muted(Person p, Alert a, long now) {
        for (Mute m : p.mutes()) {
            if (m.until() <= now || m.value() == null) {
                continue;
            }
            boolean hit = switch (m.what() == null ? "" : m.what()) {
                case "env" -> m.value().equalsIgnoreCase(a.getInstance());
                case "rule" -> m.value().equalsIgnoreCase(AlertKinds.base(a.getRuleKey()));
                case "alert" -> m.value().equals(a.getId());
                default -> false;
            };
            if (hit) {
                return true;
            }
        }
        return false;
    }

    /** Whether this time is within these quiet hours (HH:mm-HH:mm, may run past midnight); false when blank or unreadable. */
    public static boolean quiet(String quietHours, ZonedDateTime now) {
        LocalTime[] q = hours(quietHours);
        if (q == null) {
            return false;
        }
        LocalTime t = now.withZoneSameInstant(ZoneId.systemDefault()).toLocalTime();
        return q[0].isBefore(q[1]) ? !t.isBefore(q[0]) && t.isBefore(q[1]) : !t.isBefore(q[0]) || t.isBefore(q[1]);
    }

    /** The start and end of quiet hours, or null when not set or not readable. */
    public static LocalTime[] hours(String quietHours) {
        if (quietHours == null || !quietHours.trim().matches("\\d{1,2}:\\d{2}\\s*-\\s*\\d{1,2}:\\d{2}")) {
            return null;
        }
        String[] h = quietHours.replace(" ", "").split("-");
        try {
            LocalTime a = LocalTime.parse(h[0].length() == 4 ? "0" + h[0] : h[0]);
            LocalTime b = LocalTime.parse(h[1].length() == 4 ? "0" + h[1] : h[1]);
            return a.equals(b) ? null : new LocalTime[] {a, b};
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    /** Now, for the checks above. */
    static ZonedDateTime now() {
        return ZonedDateTime.ofInstant(Instant.now(), ZoneId.systemDefault());
    }

    private static String first(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) {
                return v.trim();
            }
        }
        return null;
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
