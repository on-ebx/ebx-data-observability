package com.on.ebx.observability.notify;

import com.on.ebx.observability.alert.Alert;
import com.on.ebx.observability.alert.AlertEngine;
import com.on.ebx.observability.config.ObsConfig;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The words of one message in one language: the subject ("[CRITICAL] PROD Sales: EBX Sales is down"), the plain text,
 * the HTML of the email, and the message posted to webhooks. Each message says what happened, what to do, why it
 * matters, and links to the dashboard when obs.server.public-url is set.
 */
final class MessageText {

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm z").withZone(ZoneId.systemDefault());

    /** One rendered message. */
    record Rendered(String subject, String text, String html, Payloads.Message message) { }

    private final Texts t;
    private final Links links;

    MessageText(Texts t, Links links) {
        this.t = t;
        this.links = links;
    }

    /**
     * The message of this note.
     *
     * @param ai     a short AI summary to add, or null
     * @param sample true for a sample sent from the screen (marked as such)
     */
    Rendered render(Note n, String ai, boolean sample) {
        String subject = (sample ? "[" + t.t("sample.tag") + "] " : "") + subject(n);
        List<String[]> sections = sections(n, ai);
        StringBuilder text = new StringBuilder();
        if (sample) {
            text.append(t.t("sample.note")).append("\n\n");
        }
        text.append(lead(n)).append("\n\n").append(n.alert().getTitle()).append('\n');
        if (n.alert().getDetail() != null && !n.alert().getDetail().isBlank()) {
            text.append(n.alert().getDetail()).append('\n');
        }
        for (String[] s : sections) {
            text.append('\n').append(s[0]).append(":\n").append(s[1]).append('\n');
        }
        text.append('\n').append(facts(n, false));
        String actions = actionsText();
        if (!actions.isEmpty()) {
            text.append('\n').append(actions);
        }
        text.append('\n').append(t.t("footer.known"));
        Alert a = n.alert();
        Payloads.Actions buttons = links.on() ? new Payloads.Actions(links.alert(a.getId()), t.t("label.open"),
                ackable(n) ? links.acknowledge(a.getId()) : null, t.t("label.ack")) : null;
        Payloads.Message msg = new Payloads.Message(subject, text.toString().trim(), a.getSeverity().name(), n.kind().name(),
                envName(n.in()), a.getRuleKey(), a.getId(), buttons);
        return new Rendered(subject, text.toString().trim(), html(n, subject, sections, sample), msg);
    }

    /** [CRITICAL] PROD Sales: title; with +2 when the same problem is in two more environments. */
    String subject(Note n) {
        Alert a = n.alert();
        String tag = t.t("tag." + n.kind().name(), a.getSeverity().name());
        String env = (n.in().getEnvironment() == null ? "" : n.in().getEnvironment().toUpperCase(Locale.ROOT) + " ") + n.in().displayName()
                + (n.fleet().isEmpty() ? "" : " +" + n.fleet().size());
        return "[" + tag + "] " + env + ": " + oneLine(a.getTitle());
    }

    /** The first sentence: what happened, and the one more sentence of the note. */
    String lead(Note n) {
        Alert a = n.alert();
        Instant now = Instant.now();
        String s = switch (n.kind()) {
            case REPEAT -> t.t("kind.REPEAT", since(a.getFirstSeen(), now));
            case RESOLVED -> t.t("kind.RESOLVED", since(a.getFirstSeen(), a.getResolvedAt() == null ? now : a.getResolvedAt()));
            case ACKNOWLEDGED -> t.t("kind.ACKNOWLEDGED", a.getAckBy() == null ? "-" : a.getAckBy());
            case FLAPPING, ESCALATION -> n.extraKey() == null ? "" : t.t(n.extraKey(), n.extraArgs().toArray());
            default -> t.t("kind." + n.kind().name());
        };
        if (n.extraKey() != null && n.kind() != AlertEngine.Kind.FLAPPING && n.kind() != AlertEngine.Kind.ESCALATION) {
            s = s + " " + t.t(n.extraKey(), n.extraArgs().toArray());
        }
        return s;
    }

    /** What to do, why it matters, the alerts told inside, the AI summary: label and text. */
    private List<String[]> sections(Note n, String ai) {
        List<String[]> out = new ArrayList<>();
        if (n.kind() != AlertEngine.Kind.RESOLVED && n.kind() != AlertEngine.Kind.ACKNOWLEDGED) {
            out.add(new String[] {t.t("label.what_to_do"), t.whatToDo(n.alert().getRuleKey())});
            out.add(new String[] {t.t("label.why"), t.whyItMatters(n.alert().getRuleKey())});
        }
        if (!n.related().isEmpty()) {
            List<String> lines = new ArrayList<>();
            for (Alert r : n.related()) {
                lines.add("- " + oneLine(r.getTitle()) + " (" + r.getSeverity().name().toLowerCase(Locale.ROOT) + ")");
            }
            out.add(new String[] {t.t("label.also"), String.join("\n", lines)});
        }
        if (!n.fleet().isEmpty()) {
            List<String> lines = new ArrayList<>();
            for (Note.Fleet f : n.fleet()) {
                lines.add("- " + envName(f.in()) + ": " + oneLine(f.alert().getTitle()));
            }
            out.add(new String[] {t.t("label.fleet"), String.join("\n", lines)});
        }
        if (ai != null && !ai.isBlank()) {
            out.add(new String[] {t.t("label.ai"), ai.trim() + "\n(" + t.t("label.ai_note") + ")"});
        }
        return out;
    }

    /** Environment, EBX address, rule and alert id, times: one per line. */
    private String facts(Note n, boolean html) {
        Alert a = n.alert();
        List<String[]> f = new ArrayList<>();
        f.add(new String[] {t.t("label.environment"), envName(n.in())});
        if (n.in().getBaseUrl() != null) {
            f.add(new String[] {t.t("label.ebx"), n.in().getBaseUrl()});
        }
        f.add(new String[] {t.t("label.rule"), a.getRuleKey() + "   " + t.t("label.alert_id") + ": " + a.getId()});
        if (a.getFirstSeen() != null) {
            f.add(new String[] {t.t("label.first_seen"), TIME.format(a.getFirstSeen()) + (a.getOccurrences() > 1 ? "   " + t.t("label.occurrences") + ": " + a.getOccurrences() + "x" : "")});
        }
        if (n.kind() == AlertEngine.Kind.RESOLVED && a.getResolvedAt() != null) {
            f.add(new String[] {t.t("label.resolved"), TIME.format(a.getResolvedAt())});
        }
        if (a.getAckBy() != null && n.kind() != AlertEngine.Kind.ACKNOWLEDGED) {
            f.add(new String[] {t.t("label.acknowledged"), a.getAckBy()});
        }
        StringBuilder sb = new StringBuilder();
        for (String[] r : f) {
            sb.append(html ? "<tr><td style=\"color:#667;padding:2px 12px 2px 0\">" + Html.esc(r[0]) + "</td><td>" + Html.esc(r[1]) + "</td></tr>"
                    : r[0] + ": " + r[1] + "\n");
        }
        return sb.toString();
    }

    private String actionsText() {
        if (!links.on()) {
            return "";
        }
        return t.t("label.open") + ": " + links.home() + "\n";
    }

    private static boolean ackable(Note n) {
        return n.alert().getStatus() == Alert.Status.OPEN && n.alert().getAckBy() == null && n.kind() != AlertEngine.Kind.RESOLVED;
    }

    private String html(Note n, String subject, List<String[]> sections, boolean sample) {
        Alert a = n.alert();
        String color = n.kind() == AlertEngine.Kind.RESOLVED ? "#2E9E5B" : a.getSeverity() == Alert.Severity.CRITICAL ? "#D7263D" : "#F2A900";
        StringBuilder h = new StringBuilder("<!DOCTYPE html><html><body style=\"font-family:Segoe UI,Arial,sans-serif;font-size:14px;color:#222\">");
        h.append("<div style=\"border-left:6px solid ").append(color).append(";padding:4px 16px;max-width:720px\">");
        if (sample) {
            h.append("<p style=\"background:#eef;padding:6px\">").append(Html.esc(t.t("sample.note"))).append("</p>");
        }
        h.append("<p style=\"color:#667;margin:8px 0\">").append(Html.esc(lead(n))).append("</p>");
        h.append("<h2 style=\"font-size:18px;margin:4px 0 8px\">").append(Html.esc(a.getTitle())).append("</h2>");
        if (a.getDetail() != null && !a.getDetail().isBlank()) {
            h.append("<p style=\"white-space:pre-wrap\">").append(Html.esc(a.getDetail())).append("</p>");
        }
        for (String[] s : sections) {
            h.append("<h3 style=\"font-size:14px;margin:14px 0 4px\">").append(Html.esc(s[0])).append("</h3><p style=\"white-space:pre-wrap;margin:0\">")
                    .append(Html.esc(s[1])).append("</p>");
        }
        h.append("<table style=\"margin-top:14px;font-size:13px\">").append(facts(n, true)).append("</table>");
        if (links.on()) {
            h.append("<p style=\"margin-top:16px\">").append(Html.button(links.alert(a.getId()), t.t("label.open"), "#1F5FAD"));
            if (ackable(n)) {
                h.append(' ').append(Html.button(links.acknowledge(a.getId()), t.t("label.ack"), "#444"));
            }
            h.append(' ').append(Html.button(links.mute(a.getId()), t.t("label.mute"), "#888")).append("</p>");
        }
        h.append("<p style=\"color:#889;font-size:12px;margin-top:16px\">").append(Html.esc(t.t("footer.known"))).append("</p>");
        h.append("</div></body></html>");
        return h.toString();
    }

    /** Name (type) of an environment. */
    static String envName(ObsConfig.Instance in) {
        return in.displayName() + (in.getEnvironment() == null ? "" : " (" + in.getEnvironment() + ")");
    }

    /** 45 min, 3 h, 2 days. */
    static String since(Instant from, Instant to) {
        if (from == null || to == null) {
            return "-";
        }
        return AlertEngine.human(Math.max(0, Duration.between(from, to).getSeconds()));
    }

    static String oneLine(String s) {
        return s == null ? "" : s.replaceAll("\\s*[\\r\\n]+\\s*", " / ").trim();
    }
}
