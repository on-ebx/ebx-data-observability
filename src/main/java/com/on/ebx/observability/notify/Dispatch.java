package com.on.ebx.observability.notify;

import com.on.ebx.observability.alert.Alert;
import com.on.ebx.observability.alert.AlertEngine;
import com.on.ebx.observability.config.ObsConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Turns the notes of one tick into messages: who gets each (Audience), the same problem in many environments as one
 * message per recipient, the hourly limit (storm mode), and one email to all the addresses that get the same message.
 * The sending itself runs on the sender threads.
 */
final class Dispatch {

    private static final Logger LOG = LoggerFactory.getLogger(Dispatch.class);

    /** One message for some recipients: the note, and everyone who gets it in this language. */
    private record Outgoing(Note note, String language, List<Audience.Recipient> to) { }

    private final Senders senders;
    private final DeliveryLog log;
    private final Throttle throttle;
    private final Digests digests;
    private final Escalator escalator;
    private final Consumer<Runnable> sender;
    private final Function<Note, String> ai;

    Dispatch(Senders senders, DeliveryLog log, Throttle throttle, Digests digests, Escalator escalator, Consumer<Runnable> sender, Function<Note, String> ai) {
        this.senders = senders;
        this.log = log;
        this.throttle = throttle;
        this.digests = digests;
        this.escalator = escalator;
        this.sender = sender;
        this.ai = ai;
    }

    /** Routes and sends the notes of one tick. */
    void route(ObsConfig cfg, People people, List<Note> notes, Instant now) {
        Audience audience = new Audience(cfg, people, ZonedDateTime.ofInstant(now, ZoneId.systemDefault()));
        Map<String, List<Note>> byRecipient = new LinkedHashMap<>();
        Map<String, Audience.Recipient> recipients = new LinkedHashMap<>();
        for (Note n : notes) {
            List<Audience.Planned> planned = audience.of(n.in(), n.alert(), n.kind());
            List<String> route = new ArrayList<>();
            for (Audience.Planned p : planned) {
                Audience.Recipient r = p.recipient();
                if (p.mode() != Audience.Mode.SKIP) {
                    escalate(cfg, n, r, now);
                }
                switch (p.mode()) {
                    case NOW -> {
                        recipients.putIfAbsent(r.key(), r);
                        byRecipient.computeIfAbsent(r.key(), k -> new ArrayList<>()).add(n);
                        route.add(r.label());
                    }
                    case DIGEST -> {
                        digests.add(r, n, new MessageText(Texts.of(r.language()), Links.of(cfg)).subject(n), now);
                        route.add(r.label() + " (" + p.reason() + ")");
                    }
                    default -> route.add(r.label() + " not sent: " + p.reason());
                }
            }
            LOG.info(NotificationService.alertLine(n.in(), n.alert(), n.kind(), planned.isEmpty()
                    ? "not sent: no destination for " + n.alert().getSeverity().name().toLowerCase(Locale.ROOT) + " alerts of environment type "
                    + n.in().getEnvironment() + " (shown on the dashboard)" : String.join(", ", route)));
        }
        List<Outgoing> out = new ArrayList<>();
        byRecipient.forEach((key, list) -> {
            Audience.Recipient r = recipients.get(key);
            for (Note n : fleet(list)) {
                if (throttle.allow(key, cfg.getNotify().inUse().getHourlyLimit(), now)) {
                    add(out, n, r);
                } else {
                    throttle.keep(r, new MessageText(Texts.of(r.language()), Links.of(cfg)).subject(n), now);
                    LOG.info("STORM MODE {}: over {} messages in an hour; kept for the next summary: {}", r.label(),
                            cfg.getNotify().inUse().getHourlyLimit(), n.alert().getTitle());
                }
            }
        });
        out.forEach(o -> send(cfg, o));
    }

    /**
     * A critical alert that reached the person on call (at once, in the digest or in a storm summary) is followed:
     * not acknowledged in time, it goes to the next person.
     */
    private void escalate(ObsConfig cfg, Note n, Audience.Recipient r, Instant now) {
        if (n.alert().getSeverity() == Alert.Severity.CRITICAL && Oncall.find(cfg, r.via()) != null
                && (n.kind() == AlertEngine.Kind.OPENED || n.kind() == AlertEngine.Kind.ESCALATED)) {
            escalator.track(n.alert(), n.in(), r.via(), now);
        }
    }

    /** Sends one note to one person now (escalation of an on-call alert), whatever the routes say. */
    void call(ObsConfig cfg, Escalator.Call c, Audience audience) {
        Audience.Recipient r = audience.person(c.person(), c.rota());
        LOG.info(NotificationService.alertLine(c.note().in(), c.note().alert(), c.note().kind(), "on call: " + c.person().name()));
        send(cfg, new Outgoing(c.note(), r.language(), List.of(r)));
    }

    /** The same problem (rule) opening in several environments: one note with the others listed in it. */
    static List<Note> fleet(List<Note> notes) {
        Map<String, List<Note>> groups = new LinkedHashMap<>();
        List<Note> out = new ArrayList<>();
        for (Note n : notes) {
            if (n.kind() == AlertEngine.Kind.OPENED) {
                groups.computeIfAbsent(AlertKinds.base(n.alert().getRuleKey()) + "|" + n.alert().getSeverity(), k -> new ArrayList<>()).add(n);
            } else {
                out.add(n);
            }
        }
        for (List<Note> g : groups.values()) {
            Note first = g.get(0);
            List<Note.Fleet> others = new ArrayList<>();
            List<Note> sameEnv = new ArrayList<>();
            for (Note n : g.subList(1, g.size())) {
                if (n.in().getId().equals(first.in().getId())) {
                    sameEnv.add(n);
                } else {
                    others.add(new Note.Fleet(n.in(), n.alert()));
                }
            }
            out.add(others.isEmpty() ? first : first.withFleet(others));
            out.addAll(sameEnv);
        }
        return out;
    }

    /** Adds a recipient to the message it gets: emails with the same note and language go out as one. */
    private static void add(List<Outgoing> out, Note n, Audience.Recipient r) {
        if (r.byEmail()) {
            for (Outgoing o : out) {
                if (o.note() == n && o.language().equals(r.language()) && o.to().get(0).byEmail()) {
                    o.to().add(r);
                    return;
                }
            }
        }
        List<Audience.Recipient> to = new ArrayList<>();
        to.add(r);
        out.add(new Outgoing(n, r.language(), to));
    }

    private void send(ObsConfig cfg, Outgoing o) {
        sender.accept(() -> {
            Note n = o.note();
            MessageText.Rendered m = new MessageText(Texts.of(o.language()), Links.of(cfg)).render(n, ai.apply(n), false);
            Audience.Recipient first = o.to().get(0);
            if (first.byEmail()) {
                List<String> addresses = o.to().stream().map(Audience.Recipient::email).distinct().toList();
                NotificationService.Delivery d = senders.email(cfg, email(cfg, n, m, addresses), n.in().getId());
                for (Audience.Recipient r : o.to()) {
                    log.record(n, r.label(), NotifyPlan.EMAIL, r.via(), d);
                }
            } else {
                log.record(n, first.label(), first.channel(), first.via(), senders.webhook(first.target(), m.message(), n.in().getId()));
            }
        });
    }

    /** The email of a message: HTML and text, threaded on the alert's first message, with X-EBX-* headers. */
    static Senders.Email email(ObsConfig cfg, Note n, MessageText.Rendered m, List<String> to) {
        Alert a = n.alert();
        String host = Links.of(cfg).host();
        String root = "alert-" + a.getId() + "." + n.in().getId().replaceAll("[^A-Za-z0-9-]", "") + "@" + host;
        boolean first = n.kind() == AlertEngine.Kind.OPENED || n.kind() == AlertEngine.Kind.FLAPPING
                || n.kind() == AlertEngine.Kind.ESCALATED && a.getOccurrences() <= 1;
        String id = first ? root : "alert-" + a.getId() + "." + n.kind().name().toLowerCase(Locale.ROOT) + "." + System.currentTimeMillis() + "@" + host;
        Map<String, String> h = new LinkedHashMap<>();
        h.put("X-EBX-Severity", a.getSeverity().name());
        h.put("X-EBX-Event", n.kind().name());
        h.put("X-EBX-Environment", n.in().getId());
        h.put("X-EBX-Environment-Type", n.in().getEnvironment());
        h.put("X-EBX-Rule", a.getRuleKey());
        h.put("X-EBX-Kind", AlertKinds.of(a.getRuleKey()));
        h.put("X-EBX-Alert-Id", a.getId());
        return new Senders.Email(to, m.subject(), m.text(), m.html(), id, first ? null : root, h);
    }
}
