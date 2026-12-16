package com.on.ebx.observability.notify;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The messages that are not about one alert: the warning digest (grouped by environment) and the storm-mode summary.
 * Each as a subject, a plain text and an HTML email.
 */
final class Summaries {

    /** A message: subject, text and HTML. */
    record Text(String subject, String text, String html) { }

    private Summaries() {
    }

    /** The warning digest of one recipient: per environment, each alert once with its latest state. */
    static Text digest(Texts t, Links links, Digests.Batch b) {
        Map<String, List<Digests.Line>> byEnv = new LinkedHashMap<>();
        for (Digests.Line l : b.lines.values()) {
            byEnv.computeIfAbsent(l.environment(), k -> new ArrayList<>()).add(l);
        }
        StringBuilder text = new StringBuilder(t.t("digest.intro")).append("\n");
        StringBuilder html = new StringBuilder(start()).append("<p>").append(Html.esc(t.t("digest.intro"))).append("</p>");
        byEnv.forEach((env, lines) -> {
            text.append('\n').append(env).append('\n');
            html.append("<h3 style=\"font-size:14px;margin:14px 0 4px\">").append(Html.esc(env)).append("</h3><ul style=\"margin:0\">");
            for (Digests.Line l : lines) {
                String state = t.t(l.cleared() ? "digest.cleared" : "digest.open");
                text.append("- ").append(l.subject()).append(" (").append(state).append(")\n");
                html.append("<li>").append(Html.esc(l.subject())).append(" <span style=\"color:").append(l.cleared() ? "#2E9E5B" : "#B07800")
                        .append("\">(").append(Html.esc(state)).append(")</span></li>");
            }
            html.append("</ul>");
        });
        if (b.more > 0) {
            text.append("\n+").append(b.more).append('\n');
            html.append("<p>+").append(b.more).append("</p>");
        }
        return finish(t, links, t.t("digest.subject", b.lines.size() + b.more), text, html);
    }

    /** The storm-mode summary of one recipient: the messages kept in the last 15 minutes. */
    static Text storm(Texts t, Links links, Throttle.Storm s) {
        StringBuilder text = new StringBuilder(t.t("storm.intro")).append("\n\n");
        StringBuilder html = new StringBuilder(start()).append("<p>").append(Html.esc(t.t("storm.intro"))).append("</p><ul>");
        for (String l : s.lines) {
            text.append("- ").append(l).append('\n');
            html.append("<li>").append(Html.esc(l)).append("</li>");
        }
        if (s.count > s.lines.size()) {
            text.append("+").append(s.count - s.lines.size()).append('\n');
        }
        html.append("</ul>");
        return finish(t, links, t.t("storm.subject", s.count, "15 min"), text, html);
    }

    static String start() {
        return "<!DOCTYPE html><html><body style=\"font-family:Segoe UI,Arial,sans-serif;font-size:14px;color:#222\"><div style=\"max-width:720px\">";
    }

    static Text finish(Texts t, Links links, String subject, StringBuilder text, StringBuilder html) {
        if (links.on()) {
            text.append('\n').append(t.t("label.open")).append(": ").append(links.home()).append('\n');
            html.append("<p style=\"margin-top:16px\">").append(Html.button(links.home(), t.t("label.open"), "#1F5FAD")).append("</p>");
        }
        html.append("</div></body></html>");
        return new Text(subject, text.toString().trim(), html.toString());
    }
}
