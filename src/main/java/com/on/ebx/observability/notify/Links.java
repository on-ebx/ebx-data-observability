package com.on.ebx.observability.notify;

import com.on.ebx.observability.config.ObsConfig;

import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * The links in alert messages, from obs.server.public-url: open the environment, open the alert, acknowledge it or
 * mute it. The acknowledge and mute links open a page that asks to confirm after sign-in (the change itself is a POST
 * there), so a mail scanner opening links changes nothing. No public address: no links.
 */
public record Links(String base) {

    /** The links of these settings (blank public-url: none). */
    public static Links of(ObsConfig cfg) {
        String u = cfg.getServer().getPublicUrl();
        if (u == null || u.isBlank()) {
            return new Links(null);
        }
        String t = u.trim();
        return new Links(t.endsWith("/") ? t : t + "/");
    }

    public boolean on() {
        return base != null;
    }

    /** The dashboard. */
    public String home() {
        return base;
    }

    public String environment(String id) {
        return on() ? base + "?env=" + enc(id) : null;
    }

    public String alert(String id) {
        return on() ? base + "?alert=" + enc(id) : null;
    }

    public String acknowledge(String id) {
        return on() ? base + "?alert=" + enc(id) + "&action=ack" : null;
    }

    public String mute(String id) {
        return on() ? base + "?alert=" + enc(id) + "&action=mute" : null;
    }

    /** My notifications (quiet hours, mutes, language). */
    public String mine() {
        return on() ? base + "?action=mine" : null;
    }

    /** The host for Message-ID headers: the public address's host, else a fixed name. */
    public String host() {
        try {
            String h = on() ? URI.create(base).getHost() : null;
            return h == null || h.isBlank() ? "ebx-observability.local" : h.toLowerCase(Locale.ROOT);
        } catch (IllegalArgumentException e) {
            return "ebx-observability.local";
        }
    }

    private static String enc(String s) {
        return URLEncoder.encode(s == null ? "" : s, StandardCharsets.UTF_8);
    }
}
