package com.on.ebx.observability.notify;

import com.on.ebx.observability.alert.Alert;
import com.on.ebx.observability.alert.AlertEngine;
import com.on.ebx.observability.config.NotifyOptions;
import com.on.ebx.observability.config.ObsConfig;

import java.time.Duration;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Who gets a message, and how: at once, in the next digest, or not at all (and why). The same answer serves the
 * sending and the screen's "Who would get this?", so the screen never says something the sending does not do.
 *
 * <p>Names in a route are destinations, on-call rotas (the person on call now) or people. Email addresses are taken one
 * by one, so an address in two destinations gets one message; an address that belongs to a person follows that
 * person's choices (mutes, quiet hours, language).
 */
final class Audience {

    /** How a recipient gets the message. */
    enum Mode { NOW, DIGEST, SKIP }

    /**
     * One recipient.
     *
     * @param key      unique: mail:address, or dest:name for a webhook
     * @param label    shown on the screen and in the delivery log (the address, or the destination's name)
     * @param channel  email or the webhook type
     * @param target   the webhook destination (null for email)
     * @param email    the address (null for a webhook)
     * @param language the language of its messages
     * @param person   the person this address belongs to, or null
     * @param via      the name in the route that brought it (a destination, rota or person)
     */
    record Recipient(String key, String label, String channel, NotifyPlan.Target target, String email, String language,
                     People.Person person, String via) {

        boolean byEmail() {
            return email != null;
        }
    }

    /** A recipient, how it gets the message, and why (for the screen and the log). */
    record Planned(Recipient recipient, Mode mode, String reason) { }

    private final ObsConfig cfg;
    private final NotifyPlan plan;
    private final People people;
    private final ZonedDateTime now;
    /** the people of the settings with their choices, read once for this audience */
    private List<People.Person> everyone;

    Audience(ObsConfig cfg, People people, ZonedDateTime now) {
        this.cfg = cfg;
        this.plan = NotifyPlan.inUse(cfg);
        this.people = people;
        this.now = now;
    }

    NotifyPlan plan() {
        return plan;
    }

    /** Who gets this message about this alert; empty when nobody (dashboard only). */
    List<Planned> of(ObsConfig.Instance in, Alert a, AlertEngine.Kind kind) {
        NotifyPlan.Rule rule = plan.rule(in.getEnvironment());
        String alertKind = AlertKinds.of(a.getRuleKey());
        NotifyOptions.Maintenance window = Maintenance.active(cfg, in, now);
        Map<String, Planned> out = new LinkedHashMap<>();
        for (String name : plan.names(in.getEnvironment(), a.getSeverity())) {
            for (Recipient r : resolve(name)) {
                Planned p;
                if (window != null) {
                    p = new Planned(r, Mode.SKIP, "maintenance" + (window.getReason() == null || window.getReason().isBlank() ? "" : ": " + window.getReason()));
                } else {
                    p = personal(r, a, mode(rule, alertKind, a.getSeverity(), r, kind));
                }
                out.merge(r.key(), p, Audience::stronger);
            }
        }
        return new ArrayList<>(out.values());
    }

    /** The recipients of one name in a route: a destination (each address apart), a rota (who is on call), a person. */
    List<Recipient> resolve(String name) {
        List<Recipient> out = new ArrayList<>();
        NotifyPlan.Target t = plan.find(name);
        if (t != null) {
            if (t.email()) {
                for (String addr : t.to() == null ? new String[0] : t.to().split("\\s*[,;]\\s*")) {
                    if (!addr.isBlank()) {
                        out.add(address(addr.trim(), lang(t.language()), t.name()));
                    }
                }
            } else {
                out.add(new Recipient("dest:" + t.name().toLowerCase(Locale.ROOT), t.name(), t.type(), t, null, lang(t.language()), null, t.name()));
            }
            return out;
        }
        NotifyOptions.Rota rota = Oncall.find(cfg, name);
        if (rota != null) {
            People.Person p = Oncall.at(cfg, rota, people, 0, now);
            if (p != null) {
                out.add(person(p, rota.getName().trim()));
            }
            return out;
        }
        People.Person p = people.find(cfg, name);
        if (p != null) {
            out.add(person(p, p.name()));
        }
        return out;
    }

    Recipient person(People.Person p, String via) {
        return new Recipient("mail:" + p.email().toLowerCase(Locale.ROOT), p.email(), NotifyPlan.EMAIL, null, p.email(), p.language(), p, via);
    }

    /** An address: the person it belongs to when there is one (their language and choices), else as the destination says. */
    private Recipient address(String addr, String language, String via) {
        if (everyone == null) {
            everyone = people.all(cfg);
        }
        for (People.Person p : everyone) {
            if (p.email().equalsIgnoreCase(addr)) {
                return person(p, via);
            }
        }
        return new Recipient("mail:" + addr.toLowerCase(Locale.ROOT), addr, NotifyPlan.EMAIL, null, addr, language, null, via);
    }

    /**
     * The delivery of the route for this kind of alert: dashboard (nothing sent), digest (warnings wait for it), now;
     * not chosen: critical now, warnings by email in the digest when there is one.
     */
    private Mode mode(NotifyPlan.Rule rule, String alertKind, Alert.Severity sev, Recipient r, AlertEngine.Kind kind) {
        String m = rule == null ? null : rule.mode(alertKind);
        boolean digestOn = digestEvery(cfg) != null;
        if ("dashboard".equals(m)) {
            return Mode.SKIP;
        }
        boolean warning = sev == Alert.Severity.WARNING && kind != AlertEngine.Kind.ESCALATED;
        if ("now".equals(m) || !warning || !digestOn) {
            return Mode.NOW;
        }
        return "digest".equals(m) || r.byEmail() ? Mode.DIGEST : Mode.NOW;
    }

    /** A person's own choices: muted (nothing), quiet hours (warnings, and critical alerts if they chose so, wait for the digest). */
    private Planned personal(Recipient r, Alert a, Mode mode) {
        if (mode == Mode.SKIP) {
            return new Planned(r, mode, "dashboard only for " + AlertKinds.of(a.getRuleKey()) + " alerts");
        }
        People.Person p = r.person();
        if (p != null && People.muted(p, a, now.toInstant().toEpochMilli())) {
            return new Planned(r, Mode.SKIP, "muted by " + p.name());
        }
        if (p != null && People.quiet(p.quietHours(), now) && (a.getSeverity() == Alert.Severity.WARNING || p.quietCritical())) {
            return new Planned(r, Mode.DIGEST, "quiet hours of " + p.name());
        }
        return new Planned(r, mode, mode == Mode.DIGEST ? "warning digest" : "now");
    }

    /** Of two plans for the same address, the one that sends soonest. */
    private static Planned stronger(Planned a, Planned b) {
        return b.mode().ordinal() < a.mode().ordinal() ? b : a;
    }

    private String lang(String own) {
        return Texts.lang(own == null || own.isBlank() ? cfg.getNotify().inUse().getLanguage() : own);
    }

    /** The digest interval, or null when warnings are not grouped. */
    static Duration digestEvery(ObsConfig cfg) {
        Duration d = cfg.getAlerts().getWarning().getDigest();
        return d == null || d.isZero() || d.isNegative() ? null : d;
    }
}
