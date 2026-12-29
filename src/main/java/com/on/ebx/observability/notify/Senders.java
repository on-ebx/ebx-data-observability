package com.on.ebx.observability.notify;

import com.on.ebx.observability.config.HttpCalls;
import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.config.SecretResolver;
import com.on.ebx.observability.store.ObsStore;
import jakarta.mail.MessagingException;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.mail.javamail.MimeMessageHelper;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;

/**
 * The actual sending: an email (HTML and plain text, threaded per alert, with X-EBX-* headers mail rules can use) or a
 * post to a webhook in its own form. Every call has a time limit; a webhook that asks to wait (429) or fails on its
 * side (5xx) is tried once more. Results are written as events and returned in words a person can act on.
 */
final class Senders {

    private static final Logger LOG = LoggerFactory.getLogger(Senders.class);
    /** Longest wait before the one retry of a webhook (its Retry-After is followed up to this). */
    private static final long MAX_RETRY_WAIT_MS = 10_000;

    private final SecretResolver secrets;
    private final ObsStore store;
    private final ObjectMapper mapper;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    /**
     * One email.
     *
     * @param to        the addresses
     * @param html      the HTML part, or null for plain text only
     * @param messageId this message's id (without brackets), or null
     * @param replyTo   the id of the first message of the alert (threading), or null
     * @param headers   X-EBX-* headers
     */
    record Email(List<String> to, String subject, String text, String html, String messageId, String replyTo, Map<String, String> headers) {

        static Email plain(String to, String subject, String text) {
            return new Email(List.of(to.trim().split("\\s*,\\s*")), subject, text, null, null, null, Map.of());
        }
    }

    Senders(SecretResolver secrets, ObsStore store, ObjectMapper mapper) {
        this.secrets = secrets;
        this.store = store;
        this.mapper = mapper;
    }

    NotificationService.Delivery email(ObsConfig cfg, Email e, String instance) {
        ObsConfig.Mail m = cfg.getMail();
        String to = String.join(", ", e.to());
        if (e.to().isEmpty() || m.getHost() == null || m.getHost().isBlank()) {
            return new NotificationService.Delivery(false, "Not sent: no recipient or no mail server.", Instant.now());
        }
        try {
            send(m, m.getUser() != null && !m.getUser().isBlank() ? secrets.resolve(m.getPassword()) : null, e);
            store.event(instance, "notify", "email", "INFO", "Email sent to " + recipients(e.to().size()) + ": " + e.subject(), null, Instant.now());
            LOG.debug("[env={}] email sent to {}: {}", instance, to, e.subject());
            return new NotificationService.Delivery(true, "Sent to " + to + ". Check the inbox (and the spam folder).", Instant.now());
        } catch (Exception x) {
            LOG.warn("[env={}] email to {} failed: {}", instance, to, hideAddresses(x.getMessage()));
            store.event(instance, "notify", "email", "ERROR", "Email to " + recipients(e.to().size()) + " failed: " + explain(x, m), null, Instant.now());
            return new NotificationService.Delivery(false, explain(x, m), Instant.now());
        }
    }

    /** Sends one email with these mail server settings (password already resolved); 10 s limits to connect and to answer. */
    static void send(ObsConfig.Mail m, String password, Email e) throws MessagingException {
        JavaMailSenderImpl s = new JavaMailSenderImpl();
        s.setHost(m.getHost().trim());
        s.setPort(m.getPort());
        boolean auth = m.getUser() != null && !m.getUser().isBlank();
        s.getJavaMailProperties().putAll(smtpProperties(m.getPort(), m.isStarttls(), auth));
        if (auth) {
            s.setUsername(m.getUser().trim());
            s.setPassword(password);
            s.getJavaMailProperties().put("mail.smtp.auth", "true");
        }
        MimeMessage msg = new Threaded(s.getSession(), e.messageId());
        MimeMessageHelper h = new MimeMessageHelper(msg, e.html() != null, "UTF-8");
        h.setFrom(m.getFrom() != null && !m.getFrom().isBlank() ? m.getFrom().trim() : "ebx-observability@localhost");
        h.setTo(e.to().toArray(new String[0]));
        h.setSubject(e.subject());
        if (e.html() != null) {
            h.setText(e.text(), e.html());
        } else {
            h.setText(e.text());
        }
        if (e.replyTo() != null) {
            msg.setHeader("In-Reply-To", "<" + e.replyTo() + ">");
            msg.setHeader("References", "<" + e.replyTo() + ">");
        }
        for (Map.Entry<String, String> x : e.headers().entrySet()) {
            if (x.getValue() != null) {
                msg.setHeader(x.getKey(), x.getValue().replaceAll("[\\r\\n]+", " "));
            }
        }
        s.send(msg);
    }

    /** A message that keeps the Message-ID it was given (mail tools thread on it), instead of a new random one. */
    private static final class Threaded extends MimeMessage {
        private final String id;

        Threaded(Session session, String id) {
            super(session);
            this.id = id;
        }

        @Override
        protected void updateMessageID() throws MessagingException {
            if (id == null) {
                super.updateMessageID();
            } else {
                setHeader("Message-ID", "<" + id + ">");
            }
        }
    }

    /**
     * The mail settings for a port: 465 is SMTP over SSL from the first byte (smtps), the others start in plain text
     * and switch to TLS (STARTTLS, 587 and most relays on 25). When a password is sent (auth) and STARTTLS is on, the
     * switch is required, so a server (or someone in between) that does not offer it gets no password, and the
     * server's certificate must name the mail server. A relay without a password keeps working as before: TLS when
     * offered. obs.mail.starttls=false for a relay that only speaks plain text.
     */
    static Properties smtpProperties(int port, boolean starttls, boolean auth) {
        Properties p = new Properties();
        p.put("mail.smtp.connectiontimeout", "10000");
        p.put("mail.smtp.timeout", "10000");
        p.put("mail.smtp.writetimeout", "10000");
        if (port == 465) {
            p.put("mail.smtp.ssl.enable", "true");
            if (auth) {
                p.put("mail.smtp.ssl.checkserveridentity", "true");
            }
        } else {
            p.put("mail.smtp.starttls.enable", String.valueOf(starttls));
            if (starttls && auth) {
                p.put("mail.smtp.starttls.required", "true");
                p.put("mail.smtp.ssl.checkserveridentity", "true");
            }
        }
        return p;
    }

    /** What a mail error means, from the most telling cause. */
    static String explain(Throwable e, ObsConfig.Mail m) {
        StringBuilder all = new StringBuilder();
        for (Throwable t = e; t != null; t = t.getCause()) {
            all.append(' ').append(t.getClass().getSimpleName()).append(": ").append(t.getMessage());
        }
        String a = all.toString().toLowerCase(Locale.ROOT);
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
        if (a.contains("starttls is required")) {
            return "The mail server " + m.getHost() + " does not offer an encrypted connection (STARTTLS): use port 465, "
                    + "or set obs.mail.starttls=false for a relay that only speaks plain text.";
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
    NotificationService.Delivery webhook(NotifyPlan.Target t, Payloads.Message m, String instance) {
        String url = secrets.resolveLenient(t.webhookUrl());
        if (url == null || url.isBlank()) {
            return new NotificationService.Delivery(false, "Not sent: the webhook address of " + t.name() + " is empty or cannot be read.", Instant.now());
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
                return new NotificationService.Delivery(true, "Delivered. Check the channel.", Instant.now());
            }
            LOG.warn("[env={}] {} failed with HTTP {}: {}", instance, t.name(), code, m.subject());
            return new NotificationService.Delivery(false, explainHttp(t, code, rsp.body()), Instant.now());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new NotificationService.Delivery(false, "Interrupted.", Instant.now());
        } catch (Exception e) {
            String why = e.getMessage() == null ? e.getClass().getSimpleName() : hideAddresses(e.getMessage());
            LOG.warn("[env={}] {} failed: {}", instance, t.name(), why);
            store.event(instance, "notify", "webhook", "ERROR", t.name() + " failed: " + why, null, Instant.now());
            return new NotificationService.Delivery(false, "Not delivered: " + why + ". Check the address, and that this machine can reach it (proxy, firewall).", Instant.now());
        }
    }

    /** "1 recipient", "3 recipients": events are read by viewers, who do not see addresses. */
    static String recipients(int n) {
        return n == 1 ? "1 recipient" : n + " recipients";
    }

    /** A message without web addresses (a webhook's address holds its secret) or email addresses. */
    static String hideAddresses(String s) {
        return s == null ? null : s.replaceAll("(?i)https?://\\S+", "<address>").replaceAll("[\\w.+-]+@[\\w-]+(\\.[\\w-]+)+", "<email>");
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
}
