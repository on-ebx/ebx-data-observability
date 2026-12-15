package com.on.ebx.observability.notify;

import com.on.ebx.observability.alert.Alert;
import com.on.ebx.observability.alert.AlertEngine;
import com.on.ebx.observability.config.ConfigService;
import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.config.SecretResolver;
import com.on.ebx.observability.full.FullNotifier;
import com.on.ebx.observability.store.ObsStore;
import com.on.ebx.observability.config.HttpCalls;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Sends alerts to the destinations of {@link NotifyPlan}: email, Teams, Slack or any tool that accepts a JSON post.
 * Warnings sent by email can be grouped into a digest. Sending never runs on the thread that raised the alert: two
 * sender threads and a bounded queue, a time limit on every call, and one retry when a webhook asks to wait (HTTP 429)
 * or fails on its side (HTTP 5xx). The last result of each destination is kept for the screens.
 */
@Service
public class NotificationService {

    private static final Logger LOG = LoggerFactory.getLogger(NotificationService.class);
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss z").withZone(ZoneId.systemDefault());

    private final ConfigService config;
    private final SecretResolver secrets;
    private final ObsStore store;
    private final ObjectMapper mapper;
    private final FullNotifier full;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    /** Longest wait before the one retry of a webhook (its Retry-After is followed up to this). */
    private static final long MAX_RETRY_WAIT_MS = 10_000;
    /** Two sender threads (a slow webhook does not hold the email back), bounded queue: an alert storm never grows memory; the oldest pending message gives way. */
    private final ExecutorService sender = new ThreadPoolExecutor(2, 2, 0L, TimeUnit.MILLISECONDS,
            new LinkedBlockingQueue<>(2000), r -> {
                Thread t = new Thread(r, "obs-notify");
                t.setDaemon(true);
                return t;
            }, (task, pool) -> {
                LOG.warn("Notification queue full (2000); dropping the oldest pending message.");
                pool.getQueue().poll();
                pool.execute(task);
            });
    private final ScheduledExecutorService digestTimer = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "obs-digest");
        t.setDaemon(true);
        return t;
    });
    /** recipient list -> lines waiting for the next warning digest */
    private final Map<String, List<String>> digest = new LinkedHashMap<>();
    private volatile Instant lastDigest = Instant.now();
    /** destination name (lower case) -> its last delivery, for the screens */
    private final Map<String, Delivery> last = new ConcurrentHashMap<>();

    /** The result of one delivery: whether it worked, what happened in words, and when. */
    public record Delivery(boolean ok, String message, Instant at) { }

    public NotificationService(ConfigService config, SecretResolver secrets, ObsStore store, ObjectMapper mapper, FullNotifier full) {
        this.full = full;
        this.config = config;
        this.secrets = secrets;
        this.store = store;
        this.mapper = mapper;
        digestTimer.scheduleWithFixedDelay(this::flushDigestIfDue, 1, 1, TimeUnit.MINUTES);
    }

    @PreDestroy
    public void stop() {
        flushDigestIfDue();
        digestTimer.shutdown();
        sender.shutdown();
    }

    public void send(ObsConfig cfg, ObsConfig.Instance in, Alert a, AlertEngine.Kind kind) {
        String subject = subject(in, a, kind);
        String body = body(in, a, kind);
        if (cfg.isFullEdition()) {
            sender.submit(() -> full.send(cfg, in, a, kind, subject, body));
        }
        List<NotifyPlan.Target> targets = NotifyPlan.of(cfg).targets(in.getEnvironment(), a.getSeverity());
        if (targets.isEmpty()) {
            LOG.info(alertLine(in, a, kind, "not sent: no destination for " + a.getSeverity().name().toLowerCase(Locale.ROOT)
                    + " alerts of environment type " + in.getEnvironment() + " (shown on the dashboard)"
                    + (cfg.isFullEdition() ? "; Full edition tools, if set, still get it" : "")));
            return;
        }
        Duration digestEvery = cfg.getAlerts().getWarning().getDigest();
        boolean digestIt = a.getSeverity() == Alert.Severity.WARNING && digestEvery != null && !digestEvery.isZero();
        boolean mailReady = cfg.getMail().getHost() != null && !cfg.getMail().getHost().isBlank();
        Payloads.Message msg = message(in, a, kind, subject, body);
        List<String> route = new ArrayList<>();
        for (NotifyPlan.Target t : targets) {
            if (t.email()) {
                String to = t.to();
                if (to == null || to.isBlank()) {
                    route.add(t.name() + " not sent: no recipient");
                } else if (digestIt) {
                    synchronized (digest) {
                        List<String> lines = digest.computeIfAbsent(to, k -> new ArrayList<>());
                        if (lines.size() < 500) {
                            lines.add(TIME.format(Instant.now()) + "  " + subject);
                        } else if (lines.size() == 500) {
                            lines.add("... more warnings not listed; see the Alerts page.");
                        }
                    }
                    route.add("warning digest to " + to);
                } else if (!mailReady) {
                    route.add("email not sent: no mail server (Configuration > Alerts and Notifications)");
                } else {
                    route.add("email to " + to);
                    sender.submit(() -> remember(t, deliverEmail(cfg, to, subject, body, in.getId())));
                }
            } else {
                route.add(t.name());
                sender.submit(() -> remember(t, deliverWebhook(t, msg, in.getId())));
            }
        }
        LOG.info(alertLine(in, a, kind, String.join(", ", route)));
    }

    /** Sends a test message to every destination; returns one line per destination. */
    public List<String> test() {
        NotifyPlan plan = NotifyPlan.of(config.get());
        List<String> out = new ArrayList<>();
        if (plan.destinations().isEmpty()) {
            out.add("No destination: alerts are shown on the dashboard only.");
        }
        for (NotifyPlan.Target t : plan.destinations()) {
            Delivery d = testDestination(t);
            out.add(t.name() + ": " + d.message());
        }
        return out;
    }

    /**
     * Sends a test message to one destination, saved or not (the screen's Test, before saving): an email with the saved
     * mail server, or a test card or message to the webhook. Waits for the answer (at most about 30 s).
     */
    public Delivery testDestination(NotifyPlan.Target t) {
        ObsConfig cfg = config.get();
        String app = cfg.appName();
        String subject = "[" + app + "] Test message";
        String body = "This is a test message from " + app + ". Alerts will be sent here.";
        Delivery d;
        if (t.email()) {
            if (cfg.getMail().getHost() == null || cfg.getMail().getHost().isBlank()) {
                d = new Delivery(false, "Set the mail server first (SMTP host, below).", Instant.now());
            } else if (t.to() == null || t.to().isBlank()) {
                d = new Delivery(false, "Type at least one address.", Instant.now());
            } else {
                d = deliverEmail(cfg, t.to(), subject, body, "service");
            }
        } else {
            d = deliverWebhook(t, new Payloads.Message(subject, body, "WARNING", "TEST", null, null, null), "service");
        }
        remember(t, d);
        return d;
    }

    /** The last delivery of each destination (by name, lower case) since the service started. */
    public Map<String, Delivery> lastResults() {
        return Map.copyOf(last);
    }

    private Delivery remember(NotifyPlan.Target t, Delivery d) {
        last.put(t.name().toLowerCase(Locale.ROOT), d);
        return d;
    }

    private static Payloads.Message message(ObsConfig.Instance in, Alert a, AlertEngine.Kind kind, String subject, String body) {
        return new Payloads.Message(subject, body, a.getSeverity().name(), kind.name(), in.displayName() + " (" + in.getEnvironment() + ")",
                a.getRuleKey(), a.getId());
    }

    private void flushDigestIfDue() {
        ObsConfig cfg = config.get();
        Duration every = cfg.getAlerts().getWarning().getDigest();
        if (every == null || lastDigest.plus(every).isAfter(Instant.now())) {
            return;
        }
        Map<String, List<String>> batches;
        synchronized (digest) {
            if (digest.isEmpty()) {
                lastDigest = Instant.now();
                return;
            }
            batches = new LinkedHashMap<>(digest);
            digest.clear();
        }
        lastDigest = Instant.now();
        batches.forEach((to, lines) -> {
            LOG.info("DIGEST of {} warning update(s) emailed to {}", lines.size(), to);
            String body = "Warnings since the last digest:\n\n" + String.join("\n", lines) + "\n\nOpen the live dashboard for details.";
            sender.submit(() -> deliverEmail(cfg, to, "[" + cfg.appName() + "] " + lines.size() + " warning updates", body, "service"));
        });
    }

    /** The older settings' recipients for one environment: its own addresses when set, otherwise the global ones. */
    static String recipients(ObsConfig cfg, ObsConfig.Instance in, Alert.Severity sev) {
        return NotifyPlan.legacyRecipients(cfg, in.getEnvironment(), sev);
    }

    private Delivery deliverEmail(ObsConfig cfg, String to, String subject, String body, String instance) {
        ObsConfig.Mail m = cfg.getMail();
        if (to == null || to.isBlank() || m.getHost() == null || m.getHost().isBlank()) {
            return new Delivery(false, "Not sent: no recipient or no mail server.", Instant.now());
        }
        try {
            send(m, m.getUser() != null && !m.getUser().isBlank() ? secrets.resolve(m.getPassword()) : null, to, subject, body);
            store.event(instance, "notify", "email", "INFO", "Email sent to " + to + ": " + subject, null, Instant.now());
            LOG.debug("[env={}] email sent to {}: {}", instance, to, subject);
            return new Delivery(true, "Sent to " + to + ". Check the inbox (and the spam folder).", Instant.now());
        } catch (Exception e) {
            LOG.warn("[env={}] email to {} failed: {}", instance, to, e.getMessage());
            store.event(instance, "notify", "email", "ERROR", "Email to " + to + " failed: " + e.getMessage(), null, Instant.now());
            return new Delivery(false, explain(e, m), Instant.now());
        }
    }

    /** Sends one email with these mail server settings (password already resolved); 10 s limits to connect and to answer. */
    private static void send(ObsConfig.Mail m, String password, String to, String subject, String body) {
        JavaMailSenderImpl s = new JavaMailSenderImpl();
        s.setHost(m.getHost().trim());
        s.setPort(m.getPort());
        s.getJavaMailProperties().putAll(smtpProperties(m.getPort(), m.isStarttls()));
        if (m.getUser() != null && !m.getUser().isBlank()) {
            s.setUsername(m.getUser().trim());
            s.setPassword(password);
            s.getJavaMailProperties().put("mail.smtp.auth", "true");
        }
        SimpleMailMessage msg = new SimpleMailMessage();
        msg.setFrom(m.getFrom() != null && !m.getFrom().isBlank() ? m.getFrom().trim() : "ebx-observability@localhost");
        msg.setTo(to.trim().split("\\s*,\\s*"));
        msg.setSubject(subject);
        msg.setText(body);
        s.send(msg);
    }

    /**
     * The mail settings for a port: 465 is SMTP over SSL from the first byte (smtps), the others start in plain text
     * and switch to TLS when the server offers it (STARTTLS, 587 and most relays on 25).
     */
    static Properties smtpProperties(int port, boolean starttls) {
        Properties p = new Properties();
        p.put("mail.smtp.connectiontimeout", "10000");
        p.put("mail.smtp.timeout", "10000");
        p.put("mail.smtp.writetimeout", "10000");
        if (port == 465) {
            p.put("mail.smtp.ssl.enable", "true");
        } else {
            p.put("mail.smtp.starttls.enable", String.valueOf(starttls));
        }
        return p;
    }

    /**
     * A test email with mail server settings that are not saved yet (the first-run setup): the password is given as
     * typed. Returns whether it was sent, and what went wrong in words a person can act on.
     */
    public MailTest testMail(ObsConfig.Mail m, String password, String to) {
        String app = config.get().appName();
        try {
            send(m, password, to, "[" + app + "] Test message",
                    "This is a test message from " + app + ". Alerts will be sent this way.");
            LOG.info("Test email sent to {} through {}:{}", to, m.getHost(), m.getPort());
            return new MailTest(true, "Sent to " + to + ". Check the inbox (and the spam folder).");
        } catch (Exception e) {
            LOG.info("Test email to {} through {}:{} failed: {}", to, m.getHost(), m.getPort(), e.toString());
            return new MailTest(false, explain(e, m));
        }
    }

    /** The result of a test email. */
    public record MailTest(boolean ok, String message) { }

    /** What a mail error means, from the most telling cause. */
    static String explain(Throwable e, ObsConfig.Mail m) {
        String all = "";
        for (Throwable t = e; t != null; t = t.getCause()) {
            all += " " + t.getClass().getSimpleName() + ": " + t.getMessage();
        }
        String a = all.toLowerCase(Locale.ROOT);
        if (a.contains("unknownhost")) {
            return "The mail server " + m.getHost() + " is not known on this network: check its name.";
        }
        if (a.contains("connect timed out") || a.contains("connection refused") || a.contains("couldn't connect")
                || a.contains("sockettimeout") || a.contains("read timed out")) {
            return "The mail server " + m.getHost() + " does not answer on port " + m.getPort()
                    + ": check the server and the port, or ask whether a firewall blocks it.";
        }
        if (a.contains("authenticationfailed") || a.contains("535") || a.contains("authentication")) {
            return "The mail server refused the user or password.";
        }
        if (a.contains("ssl") || a.contains("handshake") || a.contains("starttls") || a.contains("certificate")) {
            return "The secure connection to the mail server failed: try the other port (587 or 465).";
        }
        if (a.contains("550") || a.contains("553") || a.contains("554") || a.contains("relay") || a.contains("sender")) {
            return "The mail server refused the sender or the recipient: check the sender address, or ask whether this machine may send through it.";
        }
        Throwable root = e;
        while (root.getCause() != null) {
            root = root.getCause();
        }
        return "The email was not sent: " + (root.getMessage() != null ? root.getMessage() : root.getClass().getSimpleName());
    }

    /** Posts the message to a webhook destination in its own form; one retry when the tool asks to wait or fails on its side. */
    private Delivery deliverWebhook(NotifyPlan.Target t, Payloads.Message m, String instance) {
        String url = secrets.resolveLenient(t.webhookUrl());
        if (url == null || url.isBlank()) {
            return new Delivery(false, "Not sent: the webhook address of " + t.name() + " is empty or cannot be read.", Instant.now());
        }
        try {
            String json = mapper.writeValueAsString(Payloads.build(t.type(), m));
            HttpResponse<String> rsp = post(url, json);
            if (rsp.statusCode() == 429 || rsp.statusCode() >= 500) {
                Thread.sleep(retryWait(rsp));
                rsp = post(url, json);
            }
            int code = rsp.statusCode();
            boolean ok = code >= 200 && code < 300 && !slackRefused(t, rsp.body());
            store.event(instance, "notify", "webhook", ok ? "INFO" : "ERROR",
                    t.name() + (ok ? " delivered: " : " failed with HTTP " + code + ": ") + m.subject(), null, Instant.now());
            if (ok) {
                LOG.debug("[env={}] {} delivered: {}", instance, t.name(), m.subject());
                return new Delivery(true, "Delivered. Check the channel.", Instant.now());
            }
            LOG.warn("[env={}] {} failed with HTTP {}: {}", instance, t.name(), code, m.subject());
            return new Delivery(false, explainHttp(t, code, rsp.body()), Instant.now());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Delivery(false, "Interrupted.", Instant.now());
        } catch (Exception e) {
            LOG.warn("[env={}] {} failed: {}", instance, t.name(), e.getMessage());
            store.event(instance, "notify", "webhook", "ERROR", t.name() + " failed: " + e.getMessage(), null, Instant.now());
            return new Delivery(false, "Not delivered: " + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage())
                    + ". Check the address, and that this machine can reach it (proxy, firewall).", Instant.now());
        }
    }

    private HttpResponse<String> post(String url, String json) throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(15))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json))
                .build();
        return HttpCalls.send(http, req, HttpResponse.BodyHandlers.ofString());
    }

    /** The wait before the one retry: the tool's Retry-After (seconds) when given, else 2 s; at most 10 s. */
    static long retryWait(HttpResponse<?> rsp) {
        long ms = rsp.headers().firstValue("Retry-After").map(v -> {
            try {
                return Long.parseLong(v.trim()) * 1000;
            } catch (NumberFormatException e) {
                return 2000L;
            }
        }).orElse(2000L);
        return Math.max(0, Math.min(ms, MAX_RETRY_WAIT_MS));
    }

    /** Slack answers 200 with "ok"; anything else in its body is a refusal. */
    private static boolean slackRefused(NotifyPlan.Target t, String body) {
        return NotifyPlan.SLACK.equals(t.type()) && body != null && !body.isBlank() && !"ok".equalsIgnoreCase(body.trim());
    }

    /** What a refused webhook call means, in words a person can act on. */
    static String explainHttp(NotifyPlan.Target t, int code, String body) {
        String said = body == null ? "" : body.trim();
        if (said.length() > 200) {
            said = said.substring(0, 200) + "…";
        }
        String fix = switch (code) {
            case 400 -> NotifyPlan.TEAMS.equals(t.type()) || NotifyPlan.TEAMS_LEGACY.equals(t.type())
                    ? "Teams did not accept the message: check that the type matches the address (Workflows or the older connector)."
                    : "The tool did not accept the message: check the type of this destination.";
            case 401, 403 -> "The address was refused: it may have been removed or its link changed. Create a new one and paste it again.";
            case 404, 410 -> "The address no longer exists: create a new webhook and paste it again.";
            case 429 -> "The tool asks to send less often; it was tried twice.";
            default -> code >= 500 ? "The tool failed on its side; it was tried twice. Try again later." : "Not delivered.";
        };
        return "HTTP " + code + ": " + fix + (said.isEmpty() || said.startsWith("<") ? "" : " (" + said + ")");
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
        };
        String why = a.getDetail() == null || a.getDetail().isBlank() ? "" : " | why: " + oneLine(a.getDetail());
        return what + " " + a.getSeverity() + " " + in.logTag() + " " + a.getRuleKey() + ": " + oneLine(a.getTitle()) + why
                + (a.getOccurrences() > 1 ? " | seen " + a.getOccurrences() + " times since " + TIME.format(a.getFirstSeen()) : "")
                + " | " + route;
    }

    private static String oneLine(String s) {
        return s == null ? "" : s.replaceAll("\\s*[\\r\\n]+\\s*", " / ").trim();
    }

    static String subject(ObsConfig.Instance in, Alert a, AlertEngine.Kind kind) {
        String prefix = switch (kind) {
            case RESOLVED -> "RESOLVED";
            case ESCALATED -> "ESCALATED " + a.getSeverity();
            case REPEAT -> "STILL " + a.getSeverity();
            default -> a.getSeverity().name();
        };
        return "[" + prefix + "] [" + in.getEnvironment().toUpperCase(Locale.ROOT) + "] " + a.getTitle();
    }

    static String body(ObsConfig.Instance in, Alert a, AlertEngine.Kind kind) {
        StringBuilder sb = new StringBuilder();
        sb.append(a.getTitle()).append("\n\n");
        if (a.getDetail() != null) {
            sb.append(a.getDetail()).append("\n\n");
        }
        sb.append("Environment: ").append(in.displayName()).append(" (").append(in.getEnvironment()).append(")\n");
        sb.append("EBX: ").append(in.getBaseUrl()).append('\n');
        sb.append("Alert id: ").append(a.getId()).append("   Rule: ").append(a.getRuleKey()).append('\n');
        sb.append("First seen: ").append(TIME.format(a.getFirstSeen())).append('\n');
        if (kind == AlertEngine.Kind.RESOLVED && a.getResolvedAt() != null) {
            sb.append("Resolved: ").append(TIME.format(a.getResolvedAt())).append('\n');
        }
        sb.append("Occurrences: ").append(a.getOccurrences()).append("\n\n");
        sb.append("If this is a known issue, add an ignore rule on the Known issues screen instead of muting the channel.");
        return sb.toString();
    }
}
