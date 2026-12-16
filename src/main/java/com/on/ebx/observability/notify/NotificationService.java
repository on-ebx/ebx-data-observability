package com.on.ebx.observability.notify;

import com.on.ebx.observability.ai.SummaryService;
import com.on.ebx.observability.alert.Alert;
import com.on.ebx.observability.alert.AlertEngine;
import com.on.ebx.observability.config.ConfigService;
import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.config.SecretResolver;
import com.on.ebx.observability.full.FullNotifier;
import com.on.ebx.observability.store.ObsStore;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.Future;

/**
 * Sends alerts to people and tools, without flooding them. An alert's message first waits in the {@link Pipeline}
 * (wait before send, one root cause, maintenance, flapping); every few seconds the messages due are routed by
 * {@link Dispatch} (who, now or in the digest, the same problem in many environments as one message, the hourly limit).
 * Sending never runs on the thread that raised the alert: two sender threads and a bounded queue, a time limit on every
 * call. Also: the digest, storm summaries, on-call escalation, the weekly summary, and the screen's tests and previews.
 */
@Service
public class NotificationService {

    private static final Logger LOG = LoggerFactory.getLogger(NotificationService.class);
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss z").withZone(ZoneId.systemDefault());

    private final ConfigService config;
    private final ObjectMapper mapper;
    private final FullNotifier full;
    private final People people;
    private final ObjectProvider<SummaryService> summaries;
    private final Senders senders;
    private final DeliveryLog log;
    private final Throttle throttle = new Throttle();
    private final Digests digests = new Digests();
    private final Escalator escalator = new Escalator();
    private final Pipeline pipeline = new Pipeline();
    private final Dispatch dispatch;
    private final WeeklySummary weekly;
    /** alert id -> its AI summary (one call per alert, whatever the number of recipients); the last 200 */
    private final Map<String, String> aiNotes = new LinkedHashMap<>(16, 0.75f, false) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, String> e) {
            return size() > 200;
        }
    };
    /** Two sender threads (a slow webhook does not hold the email back), bounded queue: an alert storm never grows memory; the oldest pending message gives way. */
    private final ExecutorService sender = new ThreadPoolExecutor(2, 2, 0L, TimeUnit.MILLISECONDS,
            new LinkedBlockingQueue<>(2000), r -> {
                Thread t = new Thread(r, "obs-notify");
                t.setDaemon(true);
                return t;
            }, (task, pool) -> {
                if (pool.isShutdown()) {
                    return;
                }
                LOG.warn("Notification queue full (2000); dropping the oldest pending message.");
                pool.getQueue().poll();
                pool.execute(task);
            });
    /** One thread for AI summaries, so a slow AI provider never holds the email and webhooks back. */
    private final ExecutorService aiThread = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>(20), r -> {
        Thread t = new Thread(r, "obs-notify-ai");
        t.setDaemon(true);
        return t;
    }, new ThreadPoolExecutor.DiscardPolicy());
    /** Longest wait for an AI summary before the message goes without it. */
    private static final long AI_WAIT_SECONDS = 10;
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "obs-notify-timer");
        t.setDaemon(true);
        return t;
    });

    /** The result of one delivery: whether it worked, what happened in words, and when. */
    public record Delivery(boolean ok, String message, Instant at) { }

    /** One row of "Who would get this?": the recipient, how it is reached, and why. */
    public record WhoRow(String recipient, String channel, String via, String mode, String reason) { }

    /** A message as it would be sent: subject, text, HTML (emails) and the JSON posted to webhooks. */
    public record Preview(String subject, String text, String html, String json) { }

    @Autowired
    public NotificationService(ConfigService config, SecretResolver secrets, ObsStore store, ObjectMapper mapper, FullNotifier full,
                               People people, ObjectProvider<SummaryService> summaries) {
        this.config = config;
        this.mapper = mapper;
        this.full = full;
        this.people = people;
        this.summaries = summaries;
        this.senders = new Senders(secrets, store, mapper);
        this.log = new DeliveryLog(store);
        this.dispatch = new Dispatch(senders, log, throttle, digests, escalator, this::run, this::aiNote);
        this.weekly = new WeeklySummary(store, people, senders, log);
        timer.scheduleWithFixedDelay(this::tick, 5, 5, TimeUnit.SECONDS);
    }

    /** Without AI summaries (tests and tools that build the services by hand). */
    public NotificationService(ConfigService config, SecretResolver secrets, ObsStore store, ObjectMapper mapper, FullNotifier full) {
        this(config, secrets, store, mapper, full, new People(config, store, mapper), null);
    }

    @PreDestroy
    public void stop() {
        try {
            flushDigests(config.get(), Instant.now(), true);
        } catch (RuntimeException e) {
            LOG.warn("The last warning digest was not sent: {}", e.getMessage());
        }
        timer.shutdown();
        sender.shutdown();
        aiThread.shutdownNow();
    }

    /** An alert closed without a message: whatever still waits for it is dropped (see AlertEngine). */
    public void closed(Alert a) {
        pipeline.closed(a);
    }

    /** Runs a sending task on the sender threads; a failure is logged, never lost silently. */
    void run(Runnable task) {
        if (sender.isShutdown()) {
            return;
        }
        sender.execute(() -> {
            try {
                task.run();
            } catch (Exception | LinkageError e) {
                LOG.warn("A notification was not sent: {}", e.toString());
            }
        });
    }

    /** Alerts open when the service starts (AlertEngine): an open "EBX is down" groups the others again. */
    public void restored(List<Alert> open) {
        pipeline.restored(open);
    }

    /** A message about an alert: it waits for its time, then goes to its recipients (see the class comment). */
    public void send(ObsConfig cfg, ObsConfig.Instance in, Alert a, AlertEngine.Kind kind) {
        if (cfg.isFullEdition() && kind.ordinal() <= AlertEngine.Kind.RESOLVED.ordinal()) {
            String subject = new MessageText(Texts.of("en"), Links.of(cfg)).subject(Note.of(kind, in, a));
            String body = new MessageText(Texts.of("en"), Links.of(cfg)).render(Note.of(kind, in, a), null, false).text();
            run(() -> full.send(cfg, in, a, kind, subject, body));
        }
        Duration wait = kind == AlertEngine.Kind.OPENED ? cfg.getNotify().inUse().getWait().get(AlertKinds.of(a.getRuleKey())) : Duration.ZERO;
        Duration window = kind == AlertEngine.Kind.OPENED ? cfg.getNotify().inUse().getGroupWindow() : Duration.ZERO;
        pipeline.offer(Note.of(kind, in, a), wait, window, Instant.now());
        if ((wait == null || wait.isZero()) && (window == null || window.isZero()) && !timer.isShutdown()) {
            // at once, but on the timer thread: the caller (the alert engine, a screen) never waits for the routing
            timer.execute(this::tick);
        }
    }

    /** Every 5 seconds: the messages due, escalations, digests, storm summaries, the weekly summary. */
    synchronized void tick() {
        try {
            ObsConfig cfg = config.get();
            Instant now = Instant.now();
            List<Note> due = pipeline.due(cfg, now, in -> Maintenance.active(cfg, in) != null);
            if (!due.isEmpty()) {
                dispatch.route(cfg, people, due, now);
            }
            List<Escalator.Call> calls = escalator.due(cfg, people, now);
            if (!calls.isEmpty()) {
                Audience audience = new Audience(cfg, people, ZonedDateTime.ofInstant(now, ZoneId.systemDefault()));
                calls.forEach(c -> dispatch.call(cfg, c, audience));
            }
            flushDigests(cfg, now, false);
            flushStorms(cfg, now);
            weekly.maybeSend(cfg, now, this::run);
        } catch (Exception | LinkageError e) {
            LOG.warn("Sending notifications failed this time: {}", e.toString());
        }
    }

    private void flushDigests(ObsConfig cfg, Instant now, boolean all) {
        Duration every = Audience.digestEvery(cfg);
        ZonedDateTime zoned = ZonedDateTime.ofInstant(now, ZoneId.systemDefault());
        List<Digests.Batch> batches = all ? digests.all() : digests.due(every == null ? Duration.ofMinutes(15) : every, now,
                r -> r.person() != null && People.quiet(r.person().quietHours(), zoned));
        for (Digests.Batch b : batches) {
            Summaries.Text t = Summaries.digest(Texts.of(b.recipient.language()), Links.of(cfg), b);
            LOG.info("DIGEST of {} warning update(s) to {}", b.lines.size(), b.recipient.label());
            deliverOther(cfg, b.recipient, "DIGEST", t);
        }
    }

    private void flushStorms(ObsConfig cfg, Instant now) {
        for (Throttle.Storm s : throttle.due(now)) {
            Summaries.Text t = Summaries.storm(Texts.of(s.recipient.language()), Links.of(cfg), s);
            LOG.info("STORM SUMMARY of {} message(s) to {}", s.count, s.recipient.label());
            deliverOther(cfg, s.recipient, "STORM", t);
        }
    }

    /** Sends a message that is not about one alert (digest, storm summary) to one recipient. */
    void deliverOther(ObsConfig cfg, Audience.Recipient r, String kind, Summaries.Text t) {
        run(() -> {
            if (r.byEmail()) {
                log.recordOther(kind, r.label(), NotifyPlan.EMAIL, r.via(),
                        senders.email(cfg, new Senders.Email(List.of(r.email()), t.subject(), t.text(), t.html(), null, null, Map.of("X-EBX-Event", kind)), "service"));
            } else {
                log.recordOther(kind, r.label(), r.channel(), r.via(), senders.webhook(r.target(),
                        new Payloads.Message(t.subject(), t.text(), "WARNING", kind, null, null, null), "service"));
            }
        });
    }

    /** The AI summary of a critical alert's message, when switched on (obs.notify.ai-summary); null otherwise. */
    private String aiNote(Note n) {
        ObsConfig cfg = config.get();
        if (!cfg.getNotify().inUse().isAiSummary() || summaries == null || n.alert().getSeverity() != Alert.Severity.CRITICAL
                || !(n.kind() == AlertEngine.Kind.OPENED || n.kind() == AlertEngine.Kind.ESCALATED)) {
            return null;
        }
        synchronized (aiNotes) {
            if (aiNotes.containsKey(n.alert().getId())) {
                return aiNotes.get(n.alert().getId());
            }
        }
        String text = null;
        SummaryService s = summaries.getIfAvailable();
        Future<Map<String, Object>> f = s == null || aiThread.isShutdown() ? null : aiThread.submit(() -> s.explain(n.alert().getId()));
        try {
            Map<String, Object> r = f == null ? Map.of() : f.get(AI_WAIT_SECONDS, TimeUnit.SECONDS);
            text = "built-in".equals(r.get("source")) || r.get("summary") == null ? null : String.valueOf(r.get("summary"));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException | TimeoutException | CancellationException e) {
            f.cancel(true);
            LOG.info("No AI summary for alert {}: {}", n.alert().getId(), e instanceof TimeoutException ? "no answer within " + AI_WAIT_SECONDS + " s" : e.toString());
        }
        synchronized (aiNotes) {
            aiNotes.put(n.alert().getId(), text);
        }
        return text;
    }

    // ------------------------------------------------------------------ the screen: tests, previews, who gets what

    /** Sends a test message to every destination; returns one line per destination. */
    public List<String> test() {
        NotifyPlan plan = NotifyPlan.inUse(config.get());
        List<String> out = new ArrayList<>();
        if (plan.destinations().isEmpty()) {
            out.add("No destination: alerts are shown on the dashboard only.");
        }
        for (NotifyPlan.Target t : plan.destinations()) {
            out.add(t.name() + ": " + testDestination(t).message());
        }
        return out;
    }

    /**
     * Sends a test message to one destination, saved or not (the screen's Test, before saving): an email with the saved
     * mail server, or a test card or message to the webhook. Waits for the answer (at most about 30 s).
     */
    public Delivery testDestination(NotifyPlan.Target t) {
        ObsConfig cfg = config.get();
        Texts x = Texts.of(t.language() == null ? cfg.getNotify().inUse().getLanguage() : t.language());
        String subject = x.t("test.subject", cfg.appName());
        String body = x.t("test.body", cfg.appName());
        Delivery d;
        if (t.email()) {
            if (cfg.getMail().getHost() == null || cfg.getMail().getHost().isBlank()) {
                d = new Delivery(false, "Set the mail server first (SMTP host, below).", Instant.now());
            } else if (t.to() == null || t.to().isBlank()) {
                d = new Delivery(false, "Type at least one address.", Instant.now());
            } else {
                d = senders.email(cfg, Senders.Email.plain(t.to(), subject, body), "service");
            }
        } else {
            d = senders.webhook(t, new Payloads.Message(subject, body, "WARNING", "TEST", null, null, null), "service");
        }
        return log.remember(t.name(), d);
    }

    /**
     * A test email with mail server settings that are not saved yet (the first-run setup): the password is given as
     * typed. Returns whether it was sent, and what went wrong in words a person can act on.
     */
    public MailTest testMail(ObsConfig.Mail m, String password, String to) {
        String app = config.get().appName();
        try {
            Senders.send(m, password, Senders.Email.plain(to, "[" + app + "] Test message", "This is a test message from " + app + ". Alerts will be sent this way."));
            LOG.info("Test email sent to {} through {}:{}", to, m.getHost(), m.getPort());
            return new MailTest(true, "Sent to " + to + ". Check the inbox (and the spam folder).");
        } catch (Exception e) {
            LOG.info("Test email to {} through {}:{} failed: {}", to, m.getHost(), m.getPort(), e.toString());
            return new MailTest(false, Senders.explain(e, m));
        }
    }

    /** The result of a test email. */
    public record MailTest(boolean ok, String message) { }

    /** Who would get a message about this alert now, and how (the screen's "Who would get this?"). */
    public List<WhoRow> who(ObsConfig.Instance in, Alert a) {
        ObsConfig cfg = config.get();
        List<WhoRow> out = new ArrayList<>();
        for (Audience.Planned p : new Audience(cfg, people, ZonedDateTime.now(ZoneId.systemDefault())).of(in, a, AlertEngine.Kind.OPENED)) {
            Audience.Recipient r = p.recipient();
            out.add(new WhoRow(r.label(), r.channel(), r.via(), p.mode().name(), p.reason()));
        }
        return out;
    }

    /** A message as it would look, in this language, for this type of destination (email or a webhook type). */
    public Preview preview(ObsConfig.Instance in, Alert a, AlertEngine.Kind kind, String language, String type) {
        ObsConfig cfg = config.get();
        MessageText.Rendered m = new MessageText(Texts.of(language), Links.of(cfg)).render(Note.of(kind, in, a), null, false);
        String json = NotifyPlan.EMAIL.equals(type) ? null : mapper.writerWithDefaultPrettyPrinter().writeValueAsString(Payloads.build(type, m.message()));
        return new Preview(m.subject(), m.text(), m.html(), json);
    }

    /** Sends a sample alert, marked as a sample, to one destination, rota or person, as a real message would look. */
    public Delivery sample(String name, ObsConfig.Instance in, Alert a) {
        ObsConfig cfg = config.get();
        Audience audience = new Audience(cfg, people, ZonedDateTime.now(ZoneId.systemDefault()));
        List<Audience.Recipient> to = audience.resolve(name);
        if (to.isEmpty()) {
            throw new IllegalArgumentException("Nothing is named '" + name + "', or nobody is on call in it now.");
        }
        Note n = Note.of(AlertEngine.Kind.OPENED, in, a);
        Audience.Recipient first = to.get(0);
        MessageText.Rendered m = new MessageText(Texts.of(first.language()), Links.of(cfg)).render(n, null, true);
        Delivery d = first.byEmail()
                ? senders.email(cfg, Dispatch.email(cfg, n, m, to.stream().map(Audience.Recipient::email).distinct().toList()), "service")
                : senders.webhook(first.target(), m.message(), "service");
        return log.remember(name, d);
    }

    /** The last delivery of each destination, rota or person (by name, lower case) since the service started. */
    public Map<String, Delivery> lastResults() {
        return log.last();
    }

    /** Failed deliveries in a row of this destination (the screen warns from {@link DeliveryLog#BROKEN_AFTER}). */
    public int failures(String name) {
        return log.failures(name);
    }

    /** The people service (My notifications, the people list). */
    public People people() {
        return people;
    }

    // ------------------------------------------------------------------ helpers kept for callers and tests

    /** The older settings' recipients for one environment: its own addresses when set, otherwise the global ones. */
    static String recipients(ObsConfig cfg, ObsConfig.Instance in, Alert.Severity sev) {
        return NotifyPlan.legacyRecipients(cfg, in.getEnvironment(), sev);
    }

    /**
     * The service-log line of an alert message: what happened (kind, severity, rule, title), why (the detail the
     * alert carries), and where it went. One line, so the log stays searchable by environment.
     */
    static String alertLine(ObsConfig.Instance in, Alert a, AlertEngine.Kind kind, String route) {
        String what = switch (kind) {
            case OPENED -> "ALERT";
            case ESCALATED -> "ALERT ESCALATED";
            case REPEAT -> "ALERT STILL OPEN";
            case RESOLVED -> "ALERT RESOLVED";
            case ACKNOWLEDGED -> "ALERT ACKNOWLEDGED";
            case FLAPPING -> "ALERT FLAPPING";
            case ESCALATION -> "ALERT ESCALATED TO THE NEXT PERSON";
        };
        String why = a.getDetail() == null || a.getDetail().isBlank() ? "" : " | why: " + MessageText.oneLine(a.getDetail());
        return what + " " + a.getSeverity() + " " + in.logTag() + " " + a.getRuleKey() + ": " + MessageText.oneLine(a.getTitle()) + why
                + (a.getOccurrences() > 1 ? " | seen " + a.getOccurrences() + " times since " + TIME.format(a.getFirstSeen()) : "")
                + " | " + route;
    }
}
