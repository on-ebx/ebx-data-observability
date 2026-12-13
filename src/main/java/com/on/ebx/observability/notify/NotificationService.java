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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Sends alerts by email and to a chat webhook (Teams, Slack, or any tool
 * that accepts a JSON post). Warnings can be grouped into a digest.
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
    /** One sender thread, bounded queue: an alert storm never grows memory; the oldest pending message gives way. */
    private final ExecutorService sender = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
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
        ObsConfig.Channels ch = cfg.policyFor(in.getEnvironment()).getAlerts();
        String channels = (a.getSeverity() == Alert.Severity.CRITICAL ? ch.getCritical() : ch.getWarning());
        if (channels == null || channels.isBlank() || channels.trim().equalsIgnoreCase("none")) {
            LOG.info(alertLine(in, a, kind, "not sent: no channel for " + a.getSeverity().name().toLowerCase(Locale.ROOT)
                    + " alerts of environment type " + in.getEnvironment() + (cfg.isFullEdition() ? " (Full edition tools, if set, still get it)" : "")));
            return;
        }
        boolean email = channels.toLowerCase(Locale.ROOT).contains("email");
        boolean webhook = channels.toLowerCase(Locale.ROOT).contains("webhook");

        String to = recipients(cfg, in, a.getSeverity());
        Duration digestEvery = cfg.getAlerts().getWarning().getDigest();
        if (a.getSeverity() == Alert.Severity.WARNING && digestEvery != null && !digestEvery.isZero() && email && to != null) {
            synchronized (digest) {
                List<String> lines = digest.computeIfAbsent(to, k -> new ArrayList<>());
                if (lines.size() < 500) {
                    lines.add(TIME.format(Instant.now()) + "  " + subject);
                } else if (lines.size() == 500) {
                    lines.add("... more warnings not listed; see the Alerts page.");
                }
            }
            email = false;
            LOG.info(alertLine(in, a, kind, "warning digest to " + to + (webhook ? ", webhook" : "")));
        } else {
            boolean mailReady = to != null && !to.isBlank() && cfg.getMail().getHost() != null && !cfg.getMail().getHost().isBlank();
            String mail = !email ? "" : mailReady ? "email to " + to
                    : "email not sent: " + (to == null || to.isBlank() ? "no recipient" : "no mail server") + " (Configuration > Alerts and email)";
            String route = mail + (email && webhook ? ", " : "") + (webhook ? "webhook" : "");
            LOG.info(alertLine(in, a, kind, route.isEmpty() ? "not sent: channel '" + channels.trim() + "' is not email or webhook" : route));
        }
        boolean sendEmail = email;
        sender.submit(() -> {
            if (sendEmail) {
                deliverEmail(cfg, to, subject, body, in.getId());
            }
            if (webhook) {
                deliverWebhook(cfg, a, subject, body, in.getId());
            }
        });
    }

    /** Sends a test message on every configured channel; returns one line per channel. */
    public List<String> test() {
        ObsConfig cfg = config.get();
        List<String> out = new ArrayList<>();
        Set<String> targets = new LinkedHashSet<>();
        String global = recipients(cfg, Alert.Severity.CRITICAL);
        if (global != null && !global.isBlank()) {
            targets.add(global);
        }
        for (ObsConfig.EnvironmentPolicy p : cfg.getEnvironments().values()) {
            for (String t : new String[] {p.getAlerts().getCriticalEmail(), p.getAlerts().getWarningEmail()}) {
                if (t != null && !t.isBlank()) {
                    targets.add(t);
                }
            }
        }
        if (targets.isEmpty() || cfg.getMail().getHost() == null || cfg.getMail().getHost().isBlank()) {
            out.add("email: not configured (needs obs.mail.host and at least one recipient)");
        }
        for (String to : targets) {
            if (cfg.getMail().getHost() != null && !cfg.getMail().getHost().isBlank()) {
                out.add("email to " + to + ": " + deliverEmail(cfg, to, "[" + cfg.appName() + "] Test message",
                        "This is a test message from " + cfg.appName() + ".", "service"));
            }
        }
        if (cfg.getAlerts().getWebhook().getUrl() != null) {
            Alert a = new Alert();
            a.setSeverity(Alert.Severity.WARNING);
            out.add("webhook: " + deliverWebhook(cfg, a, "[" + cfg.appName() + "] Test message",
                    "This is a test message from " + cfg.appName() + ".", "service"));
        } else {
            out.add("webhook: not configured");
        }
        return out;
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

    /** Recipients for one environment: its own addresses when set, otherwise the global ones. */
    static String recipients(ObsConfig cfg, ObsConfig.Instance in, Alert.Severity sev) {
        ObsConfig.Channels ch = cfg.policyFor(in.getEnvironment()).getAlerts();
        String own = sev == Alert.Severity.CRITICAL ? ch.getCriticalEmail() : ch.getWarningEmail();
        if (own != null && !own.isBlank()) {
            return own;
        }
        if (sev == Alert.Severity.WARNING && ch.getCriticalEmail() != null && !ch.getCriticalEmail().isBlank()
                && (cfg.getAlerts().getWarning().getEmail() == null || cfg.getAlerts().getWarning().getEmail().isBlank())) {
            return ch.getCriticalEmail();
        }
        return recipients(cfg, sev);
    }

    private static String recipients(ObsConfig cfg, Alert.Severity sev) {
        String critical = cfg.getAlerts().getCritical().getEmail();
        if (sev == Alert.Severity.CRITICAL) {
            return critical;
        }
        String warning = cfg.getAlerts().getWarning().getEmail();
        return warning != null && !warning.isBlank() ? warning : critical;
    }

    private String deliverEmail(ObsConfig cfg, String to, String subject, String body, String instance) {
        ObsConfig.Mail m = cfg.getMail();
        if (to == null || to.isBlank() || m.getHost() == null || m.getHost().isBlank()) {
            return "skipped (no recipient or SMTP host)";
        }
        try {
            send(m, m.getUser() != null && !m.getUser().isBlank() ? secrets.resolve(m.getPassword()) : null, to, subject, body);
            store.event(instance, "notify", "email", "INFO", "Email sent to " + to + ": " + subject, null, Instant.now());
            LOG.debug("[env={}] email sent to {}: {}", instance, to, subject);
            return "sent";
        } catch (Exception e) {
            LOG.warn("[env={}] email to {} failed: {}", instance, to, e.getMessage());
            store.event(instance, "notify", "email", "ERROR", "Email to " + to + " failed: " + e.getMessage(), null, Instant.now());
            return "failed: " + e.getMessage();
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

    private String deliverWebhook(ObsConfig cfg, Alert a, String subject, String body, String instance) {
        String url = secrets.resolveLenient(cfg.getAlerts().getWebhook().getUrl());
        if (url == null || url.isBlank()) {
            return "skipped (webhook URL cannot be resolved)";
        }
        try {
            Map<String, Object> payload = new LinkedHashMap<>();
            if ("teams".equalsIgnoreCase(cfg.getAlerts().getWebhook().getFormat())) {
                payload.put("@type", "MessageCard");
                payload.put("@context", "http://schema.org/extensions");
                payload.put("summary", subject);
                payload.put("themeColor", a.getSeverity() == Alert.Severity.CRITICAL ? "D7263D" : "F2A900");
                payload.put("title", subject);
                payload.put("text", body.replace("\n", "<br>"));
            } else {
                payload.put("text", "*" + subject + "*\n" + body);
            }
            HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(15))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(payload)))
                    .build();
            HttpResponse<String> rsp = HttpCalls.send(http, req, HttpResponse.BodyHandlers.ofString());
            boolean ok = rsp.statusCode() >= 200 && rsp.statusCode() < 300;
            store.event(instance, "notify", "webhook", ok ? "INFO" : "ERROR",
                    "Webhook " + (ok ? "delivered" : "failed with HTTP " + rsp.statusCode()) + ": " + subject, null, Instant.now());
            if (ok) {
                LOG.debug("[env={}] webhook delivered: {}", instance, subject);
            } else {
                LOG.warn("[env={}] webhook failed with HTTP {}: {}", instance, rsp.statusCode(), subject);
            }
            return ok ? "sent" : "failed: HTTP " + rsp.statusCode();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "interrupted";
        } catch (Exception e) {
            LOG.warn("[env={}] webhook failed: {}", instance, e.getMessage());
            store.event(instance, "notify", "webhook", "ERROR", "Webhook failed: " + e.getMessage(), null, Instant.now());
            return "failed: " + e.getMessage();
        }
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
