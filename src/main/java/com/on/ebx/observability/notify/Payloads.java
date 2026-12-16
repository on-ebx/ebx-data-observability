package com.on.ebx.observability.notify;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The message posted to a webhook, in the form each tool expects: an Adaptive Card for Teams Workflows, a MessageCard
 * for the older Teams connectors, a Block Kit message for Slack, and plain JSON (with a text field most chat tools
 * show) for any other webhook. Kept apart from the sending so each form can be checked on its own.
 */
final class Payloads {

    /** Slack shows at most 3000 characters in a section; Teams cards stay readable when kept short too. */
    static final int MAX_TEXT = 2900;

    private Payloads() {
    }

    /**
     * What one message says.
     *
     * @param subject     the one-line summary ([CRITICAL] [PROD] EBX is down)
     * @param body        the full text, several lines
     * @param severity    CRITICAL or WARNING
     * @param kind        OPENED, ESCALATED, REPEAT, RESOLVED or TEST
     * @param environment the environment's name and type, or null
     * @param rule        the alert rule, or null
     * @param alertId     the alert id, or null
     * @param actions     the links shown as buttons (open, acknowledge), or null
     */
    record Message(String subject, String body, String severity, String kind, String environment, String rule, String alertId, Actions actions) {

        Message(String subject, String body, String severity, String kind, String environment, String rule, String alertId) {
            this(subject, body, severity, kind, environment, rule, alertId, null);
        }

        boolean resolved() {
            return "RESOLVED".equals(kind);
        }

        boolean critical() {
            return "CRITICAL".equals(severity);
        }
    }

    /** The buttons of a message, with their words in the message's language; a null address leaves its button out. */
    record Actions(String openUrl, String openLabel, String ackUrl, String ackLabel) { }

    /** The JSON body for a webhook of this type (see {@link NotifyPlan#TYPES}). */
    static Map<String, Object> build(String type, Message m) {
        return switch (type == null ? NotifyPlan.WEBHOOK : type) {
            case NotifyPlan.TEAMS -> teams(m);
            case NotifyPlan.TEAMS_LEGACY -> teamsLegacy(m);
            case NotifyPlan.SLACK -> slack(m);
            default -> plain(m);
        };
    }

    /** Red for critical, amber for warnings, green once resolved. */
    static String color(Message m) {
        return m.resolved() ? "2E9E5B" : m.critical() ? "D7263D" : "F2A900";
    }

    /** Teams Workflows ("Post to a channel when a webhook request is received"): an Adaptive Card in a message. */
    static Map<String, Object> teams(Message m) {
        List<Object> body = new ArrayList<>();
        body.add(map("type", "TextBlock", "text", m.subject(), "weight", "Bolder", "size", "Medium", "wrap", true,
                "color", m.resolved() ? "Good" : m.critical() ? "Attention" : "Warning"));
        body.add(map("type", "TextBlock", "text", shorten(m.body()), "wrap", true));
        List<Object> facts = facts(m);
        if (!facts.isEmpty()) {
            body.add(map("type", "FactSet", "facts", facts));
        }
        Map<String, Object> card = map("$schema", "http://adaptivecards.io/schemas/adaptive-card.json", "type", "AdaptiveCard",
                "version", "1.4", "msteams", map("width", "Full"), "body", body);
        List<Object> actions = new ArrayList<>();
        if (m.actions() != null && m.actions().openUrl() != null) {
            actions.add(map("type", "Action.OpenUrl", "title", m.actions().openLabel(), "url", m.actions().openUrl()));
        }
        if (m.actions() != null && m.actions().ackUrl() != null) {
            actions.add(map("type", "Action.OpenUrl", "title", m.actions().ackLabel(), "url", m.actions().ackUrl()));
        }
        if (!actions.isEmpty()) {
            card.put("actions", actions);
        }
        return map("type", "message", "attachments", List.of(map("contentType", "application/vnd.microsoft.card.adaptive", "content", card)));
    }

    /** The older Office 365 connectors of Teams: a MessageCard. */
    static Map<String, Object> teamsLegacy(Message m) {
        Map<String, Object> card = map("@type", "MessageCard", "@context", "http://schema.org/extensions", "summary", m.subject(), "themeColor", color(m),
                "title", m.subject(), "text", shorten(m.body()).replace("\n", "<br>"));
        if (m.actions() != null && m.actions().openUrl() != null) {
            card.put("potentialAction", List.of(map("@type", "OpenUri", "name", m.actions().openLabel(),
                    "targets", List.of(map("os", "default", "uri", m.actions().openUrl())))));
        }
        return card;
    }

    /** Slack incoming webhooks: the summary as text (notifications), the message in a coloured attachment. */
    static Map<String, Object> slack(Message m) {
        List<Object> blocks = new ArrayList<>();
        blocks.add(map("type", "section", "text", map("type", "mrkdwn", "text", "*" + slackEscape(m.subject()) + "*\n" + slackEscape(shorten(m.body())))));
        String context = slackEscape(context(m));
        Actions a = m.actions();
        if (a != null && a.openUrl() != null) {
            context = (context.isEmpty() ? "" : context + " · ") + "<" + a.openUrl() + "|" + slackEscape(a.openLabel()) + ">"
                    + (a.ackUrl() == null ? "" : " · <" + a.ackUrl() + "|" + slackEscape(a.ackLabel()) + ">");
        }
        if (!context.isEmpty()) {
            blocks.add(map("type", "context", "elements", List.of(map("type", "mrkdwn", "text", context))));
        }
        return map("text", m.subject(), "attachments", List.of(map("color", "#" + color(m), "blocks", blocks)));
    }

    /** Any other webhook: a text field (Google Chat, Mattermost, Rocket.Chat and most tools show it) and the fields apart. */
    static Map<String, Object> plain(Message m) {
        Map<String, Object> out = map("text", "*" + m.subject() + "*\n" + m.body(), "subject", m.subject(), "severity", m.severity(), "kind", m.kind());
        putIf(out, "environment", m.environment());
        putIf(out, "rule", m.rule());
        putIf(out, "alertId", m.alertId());
        if (m.actions() != null) {
            putIf(out, "url", m.actions().openUrl());
            putIf(out, "ackUrl", m.actions().ackUrl());
        }
        return out;
    }

    private static List<Object> facts(Message m) {
        List<Object> facts = new ArrayList<>();
        if (m.environment() != null) {
            facts.add(map("title", "Environment", "value", m.environment()));
        }
        if (m.rule() != null) {
            facts.add(map("title", "Rule", "value", m.rule()));
        }
        if (m.alertId() != null) {
            facts.add(map("title", "Alert id", "value", m.alertId()));
        }
        return facts;
    }

    private static String context(Message m) {
        List<String> parts = new ArrayList<>();
        if (m.environment() != null) {
            parts.add("Environment: " + m.environment());
        }
        if (m.rule() != null) {
            parts.add("Rule: " + m.rule());
        }
        if (m.alertId() != null) {
            parts.add("Alert id: " + m.alertId());
        }
        return String.join(" · ", parts);
    }

    static String shorten(String s) {
        if (s == null) {
            return "";
        }
        return s.length() <= MAX_TEXT ? s : s.substring(0, MAX_TEXT) + "…";
    }

    /** Slack's own escaping: &, < and > (they start links and mentions). */
    static String slackEscape(String s) {
        return s == null ? "" : s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private static void putIf(Map<String, Object> m, String k, String v) {
        if (v != null) {
            m.put(k, v);
        }
    }

    private static Map<String, Object> map(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }
}
