package com.on.ebx.observability.access;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The parts of the screens that have their own permission (read-write, read-only or hidden per role), each with the
 * API paths that serve it and the settings it changes, so the server can enforce what the screen shows.
 * <p>
 * Paths are under {@code /api/v1} and match whole path segments; the longest match wins (so {@code /admin/alerts}
 * belongs to Alerts even though {@code /admin} is not an area). A path in no area is checked by its role only
 * ({@code /me}, {@code /about}, {@code /theme}, the first-run setup).
 * <p>
 * {@link Kind#ADMIN_ONLY} areas show secrets, folders or accounts: only administrators can ever see them.
 * {@link Kind#OPERATOR_ONLY} is the control plane. {@link Kind#LOCKED} is Users and permissions, always read-write for
 * administrators so that nobody can lock everyone out. {@link Kind#LOGS} is the EBX logs of the Control tab, and
 * {@link Kind#FEATURE} a feature switched on or off per role (downloading logs), with no screen or path of its own.
 */
public enum Area {
    OVERVIEW("overview", "Overview", Kind.SHARED, List.of("/fleet", "/instances", "/series", "/ai/summary", "/ai/explain", "/collect", "/me/layout"), List.of()),
    VIEWS("views", "My views", Kind.SHARED, List.of("/me/views"), List.of()),
    ALERTS("alerts", "Alerts", Kind.SHARED, List.of("/alerts", "/admin/alerts", "/admin/alerting", "/me/alerts", "/me/notifications", "/me/mutes",
            "/hidden-advice", "/admin/hidden-advice", "/me/hidden-advice"), List.of()),
    EVENTS("events", "Events", Kind.SHARED, List.of("/events", "/admin/events"), List.of()),
    KNOWN_ISSUES("known-issues", "Known issues", Kind.SHARED, List.of("/ignore-rules", "/proposals"), List.of("obs.ignore")),
    DIAGNOSTICS("diagnostics", "Diagnostics", Kind.ADMIN_ONLY, List.of("/admin/diagnostics"), List.of()),
    CONTROL("control", "Control", Kind.OPERATOR_ONLY, List.of("/control"), List.of()),
    LOGS("logs", "EBX logs", Kind.LOGS, List.of("/control/logs"), List.of()),
    CONFIG_ENVS("config-envs", "Configuration: Environments", Kind.SHARED, List.of("/config/instances", "/admin/certificate", "/jmx"),
            List.of("obs.environments.", "obs.instances")),
    CONFIG_DATA("config-data", "Configuration: Data health", Kind.SHARED, List.of("/config/checks", "/admin/catalog"),
            List.of("obs.data-interval", "obs.checks")),
    CONFIG_ALERTING("config-alerting", "Configuration: Alerts and Notifications", Kind.SHARED, List.of("/notify", "/admin/notify"),
            List.of("obs.alerts.", "obs.mail.", "obs.notify.")),
    CONFIG_MONITORING("config-monitoring", "Configuration: Monitoring", Kind.SHARED, List.of("/config/edition"),
            List.of("obs.interval", "obs.thresholds.", "obs.full.", "obs.metrics.", "obs.workers", "obs.edition")),
    CONFIG_FAILOVER("config-failover", "Configuration: Failover", Kind.SHARED, List.of("/config/failover"), List.of("obs.failover.")),
    CONFIG_AI("config-ai", "Configuration: AI", Kind.SHARED, List.of("/admin/ai", "/ai/status"), List.of("obs.ai.")),
    CONFIG_CONTROL("config-control", "Configuration: Control plane", Kind.ADMIN_ONLY, List.of("/admin/control"), List.of("obs.control.")),
    CONFIG_SERVER("config-server", "Configuration: Server and storage", Kind.ADMIN_ONLY, List.of("/admin/storage", "/admin/server"),
            List.of("obs.store.", "obs.server.", "obs.logging.")),
    CONFIG_SECRETS("config-secrets", "Configuration: Passwords", Kind.ADMIN_ONLY, List.of("/admin/secrets"), List.of("obs.secrets.", "obs.security.password-policy")),
    CONFIG_SIGNIN("config-signin", "Configuration: Sign-in", Kind.ADMIN_ONLY, List.of("/admin/sso"), List.of("obs.security.sso.", "obs.security.embed.")),
    CONFIG_USERS("config-users", "Configuration: Users and permissions", Kind.LOCKED, List.of("/admin/users", "/admin/permissions", "/admin/access"),
            List.of("obs.security.permissions.", "obs.security.operator.")),
    CONFIG_FILE("config-file", "Configuration: Properties file", Kind.ADMIN_ONLY, List.of("/admin/config-file"), List.of()),
    /** Downloading log files (EBX logs, Diagnostics, this service's logs), last in the table: checked by LogDownloads. */
    LOG_DOWNLOAD("log-download", "Download logs", Kind.FEATURE, List.of(), List.of());

    /** How an area may be opened up to each role. */
    public enum Kind {
        /** may be read-write for administrators, read-only or hidden for the other roles */
        SHARED,
        /** administrators only (read-write, read-only or hidden for them); always hidden for the other roles */
        ADMIN_ONLY,
        /** always read-write for operators; hidden for everyone else */
        OPERATOR_ONLY,
        /** always read-write for administrators; hidden for the other roles */
        LOCKED,
        /** read-only (nothing to change there) for administrators and operators, hidden for viewers; any role may be given read-only or hidden */
        LOGS,
        /** on (rw) or off (hidden) for each role; on for administrators only by default */
        FEATURE
    }

    /** The API base all paths of the areas are under. */
    public static final String API = "/api/v1";

    private static final List<Map.Entry<String, Area>> PATHS = index(true);
    private static final List<Map.Entry<String, Area>> SETTINGS = index(false);

    private final String id;
    private final String title;
    private final Kind kind;
    private final List<String> paths;
    private final List<String> settings;

    Area(String id, String title, Kind kind, List<String> paths, List<String> settings) {
        this.id = id;
        this.title = title;
        this.kind = kind;
        this.paths = paths;
        this.settings = settings;
    }

    public String id() { return id; }
    public String title() { return title; }
    public Kind kind() { return kind; }
    public List<String> paths() { return paths; }

    /** A Configuration pane (shown under the Configuration tab) rather than a tab of its own. */
    public boolean configPane() {
        return id.startsWith("config-");
    }

    /** A feature switched on or off per role rather than a part of the screens. */
    public boolean feature() {
        return kind == Kind.FEATURE;
    }

    /** The area with this id (overview, config-envs...), or an error people can act on. */
    public static Area parse(String id) {
        String t = id == null ? "" : id.trim().toLowerCase(Locale.ROOT);
        for (Area a : values()) {
            if (a.id.equals(t)) {
                return a;
            }
        }
        throw new IllegalArgumentException("Unknown screen area '" + id + "'.");
    }

    /**
     * The area of a request path without the context path (/api/v1/events/page), or null when it is in none: the
     * longest whole-segment match wins.
     */
    public static Area forPath(String path) {
        if (path == null || !path.startsWith(API + "/")) {
            return null;
        }
        return longest(PATHS, path.substring(API.length()), true);
    }

    /** The area a setting belongs to (obs.ai.model belongs to config-ai), or null. */
    public static Area forSetting(String key) {
        return key == null ? null : longest(SETTINGS, key, false);
    }

    private static Area longest(List<Map.Entry<String, Area>> index, String value, boolean segments) {
        for (Map.Entry<String, Area> e : index) {
            String p = e.getKey();
            if (value.equals(p) || value.startsWith(p) && (!segments || value.charAt(p.length()) == '/' || p.endsWith("/"))) {
                return e.getValue();
            }
        }
        return null;
    }

    /** All prefixes, longest first, so the first match is the most precise. */
    private static List<Map.Entry<String, Area>> index(boolean paths) {
        List<Map.Entry<String, Area>> out = new ArrayList<>();
        for (Area a : values()) {
            for (String p : paths ? a.paths : a.settings) {
                out.add(Map.entry(p, a));
            }
        }
        out.sort(Comparator.comparingInt((Map.Entry<String, Area> e) -> e.getKey().length()).reversed());
        return List.copyOf(out);
    }
}
