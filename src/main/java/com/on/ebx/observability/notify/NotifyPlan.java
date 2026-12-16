package com.on.ebx.observability.notify;

import com.on.ebx.observability.alert.Alert;
import com.on.ebx.observability.config.ObsConfig;

import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Where alerts go, read from the settings: the destinations (email, Teams, Slack or any webhook) and, per environment
 * type, which of them get critical alerts and which get warnings.
 *
 * <p>The settings of obs.notify are used when at least one destination or route is set. Otherwise the older settings are read
 * as the same plan (legacy), so an existing setup keeps sending exactly as before: one email destination per address
 * list (Email, Email 2, ...), a destination named Webhook for obs.alerts.webhook.url, and a route per environment type from
 * obs.environments.&lt;type&gt;.alerts. The screen shows that plan and saves it in the new form.
 *
 * <p>Both email and webhooks are optional: no destination means alerts are shown on the dashboard only.
 *
 * @param destinations the destinations, in the order of the settings
 * @param routes       per environment type (type {@link #ALL} for every other type)
 * @param legacy       read from the older settings
 */
public record NotifyPlan(List<Target> destinations, List<Rule> routes, boolean legacy) {

    public static final String EMAIL = "email";
    public static final String TEAMS = "teams";
    public static final String TEAMS_LEGACY = "teams-legacy";
    public static final String SLACK = "slack";
    public static final String WEBHOOK = "webhook";
    /** The kinds of destination, in the order the screens offer them. */
    public static final List<String> TYPES = List.of(EMAIL, TEAMS, SLACK, WEBHOOK, TEAMS_LEGACY);
    /** The environment type of the route for every type without its own. */
    public static final String ALL = "*";
    /** The name of the webhook destination read from obs.alerts.webhook.url. */
    static final String LEGACY_WEBHOOK = "Webhook";

    /**
     * One destination.
     *
     * @param name       unique, used by the routes
     * @param type       one of {@link #TYPES}
     * @param to         email: the addresses, comma separated
     * @param webhookUrl the webhook address as written in the settings (a secret or a reference)
     * @param language   the language of its messages (blank: obs.notify.language)
     * @param weekly     gets the weekly health summary
     */
    public record Target(String name, String type, String to, String webhookUrl, String language, boolean weekly) {

        public Target(String name, String type, String to, String webhookUrl) {
            this(name, type, to, webhookUrl, null, false);
        }

        public boolean email() {
            return EMAIL.equals(type);
        }
    }

    /**
     * The destinations of one environment type, by name (destinations, on-call rotas or people), for critical alerts and
     * for warnings, and the delivery per kind of alert (now, digest, dashboard; see {@link AlertKinds}).
     */
    public record Rule(String environmentType, List<String> critical, List<String> warning, Map<String, String> delivery) {

        public Rule(String environmentType, List<String> critical, List<String> warning) {
            this(environmentType, critical, warning, Map.of());
        }

        /** now, digest or dashboard for this kind of alert; null when not chosen. */
        public String mode(String kind) {
            String m = delivery == null ? null : delivery.get(kind);
            return m == null || m.isBlank() ? null : m.trim().toLowerCase(Locale.ROOT);
        }
    }

    /** The delivery choices of a route: now, digest or dashboard per kind of alert. */
    public static final List<String> MODES = List.of("now", "digest", "dashboard");

    /** The plan of these settings: obs.notify when it has a destination or a route (people and rotas need no destination), otherwise the older settings. */
    public static NotifyPlan of(ObsConfig c) {
        return of(c, c.getNotify());
    }

    /** The plan the sending uses: in standard mode without the advanced choices (see ObsConfig.Notify#inUse). */
    public static NotifyPlan inUse(ObsConfig c) {
        return of(c, c.getNotify().inUse());
    }

    /** The plan of these notification settings (the ones in the file, or the ones in use). */
    private static NotifyPlan of(ObsConfig c, ObsConfig.Notify n) {
        if (n == null || (n.getDestinations() == null || n.getDestinations().isEmpty()) && (n.getRoutes() == null || n.getRoutes().isEmpty())) {
            return legacy(c);
        }
        List<Target> targets = new ArrayList<>();
        for (ObsConfig.Destination d : n.getDestinations()) {
            if (d == null || blank(d.getName())) {
                continue;
            }
            String type = blank(d.getType()) ? (blank(d.getTo()) ? guessType(d.getWebhookUrl()) : EMAIL) : d.getType().trim().toLowerCase(Locale.ROOT);
            targets.add(new Target(d.getName().trim(), type, trimOrNull(d.getTo()), trimOrNull(d.getWebhookUrl()), trimOrNull(d.getLanguage()), d.isWeeklySummary()));
        }
        List<Rule> rules = new ArrayList<>();
        for (ObsConfig.Route r : n.getRoutes() == null ? List.<ObsConfig.Route>of() : n.getRoutes()) {
            if (r == null) {
                continue;
            }
            String type = blank(r.getEnvironmentType()) ? ALL : r.getEnvironmentType().trim();
            rules.add(new Rule(type, names(r.getCritical()), names(r.getWarning()), delivery(r.getDelivery())));
        }
        return new NotifyPlan(List.copyOf(targets), List.copyOf(rules), false);
    }

    /**
     * The destinations for an alert of this severity in an environment of this type: its own route, else the route
     * {@link #ALL}, else (no route at all in obs.notify) every destination. Unknown names are left out.
     */
    public List<Target> targets(String environmentType, Alert.Severity severity) {
        Rule rule = rule(environmentType);
        if (rule == null) {
            return routes.isEmpty() && !legacy ? destinations : List.of();
        }
        List<String> names = severity == Alert.Severity.CRITICAL ? rule.critical() : rule.warning();
        List<Target> out = new ArrayList<>();
        for (String name : names) {
            Target t = find(name);
            if (t != null && !out.contains(t)) {
                out.add(t);
            }
        }
        return out;
    }

    /**
     * The names an alert of this severity in an environment of this type goes to: destinations, on-call rotas or
     * people, as written in its route (else the route {@link #ALL}; no route at all in obs.notify: every destination).
     */
    public List<String> names(String environmentType, Alert.Severity severity) {
        Rule rule = rule(environmentType);
        if (rule == null) {
            return routes.isEmpty() && !legacy ? destinations.stream().map(Target::name).toList() : List.of();
        }
        return severity == Alert.Severity.CRITICAL ? rule.critical() : rule.warning();
    }

    /** The route of this environment type (not case sensitive), else the route for all types, else null. */
    public Rule rule(String environmentType) {
        Rule all = null;
        for (Rule r : routes) {
            if (environmentType != null && r.environmentType().equalsIgnoreCase(environmentType)) {
                return r;
            }
            if (ALL.equals(r.environmentType())) {
                all = r;
            }
        }
        return all;
    }

    /** The destination of this name (not case sensitive), or null. */
    public Target find(String name) {
        for (Target t : destinations) {
            if (t.name().equalsIgnoreCase(name == null ? "" : name.trim())) {
                return t;
            }
        }
        return null;
    }

    /**
     * The kind of a webhook from its address: Slack incoming webhooks, Teams Workflows (Power Automate), the older
     * Teams connectors, otherwise a plain JSON webhook. A reference (env:, file:, vault:) or ENC(...) cannot tell: webhook.
     */
    public static String guessType(String url) {
        String host;
        try {
            host = url == null || !url.trim().toLowerCase(Locale.ROOT).startsWith("http") ? null : URI.create(url.trim()).getHost();
        } catch (IllegalArgumentException e) {
            host = null;
        }
        if (host == null) {
            return WEBHOOK;
        }
        String h = host.toLowerCase(Locale.ROOT);
        if (h.equals("hooks.slack.com")) {
            return SLACK;
        }
        if (h.endsWith(".logic.azure.com") || h.endsWith(".powerplatform.com") || h.endsWith(".powerautomate.com")) {
            return TEAMS;
        }
        if (h.endsWith(".webhook.office.com") || h.equals("outlook.office.com") || h.equals("outlook.office365.com")) {
            return TEAMS_LEGACY;
        }
        return WEBHOOK;
    }

    // ------------------------------------------------------------------ the older settings, read as a plan

    private static NotifyPlan legacy(ObsConfig c) {
        Map<String, Target> targets = new LinkedHashMap<>();
        String hook = trimOrNull(c.getAlerts().getWebhook().getUrl());
        if (hook != null) {
            String type = "teams".equalsIgnoreCase(c.getAlerts().getWebhook().getFormat()) ? TEAMS_LEGACY : guessType(hook);
            // a Workflows address never took plain text: keep what was sent before, a plain JSON post
            targets.put(LEGACY_WEBHOOK, new Target(LEGACY_WEBHOOK, TEAMS.equals(type) ? WEBHOOK : type, null, hook));
        }
        // each environment type once, whatever its case (obs.environments.ft and an environment of type FT)
        Map<String, String> types = new LinkedHashMap<>();
        c.getEnvironments().keySet().forEach(t -> types.putIfAbsent(t.toLowerCase(Locale.ROOT), t));
        for (ObsConfig.Instance in : c.getInstances()) {
            if (in.getEnvironment() != null) {
                types.putIfAbsent(in.getEnvironment().toLowerCase(Locale.ROOT), in.getEnvironment());
            }
        }
        List<Rule> rules = new ArrayList<>();
        for (String type : types.values()) {
            rules.add(legacyRule(c, type, type, targets, hook != null));
        }
        rules.add(legacyRule(c, null, ALL, targets, hook != null));
        // an email destination per address list, before the webhook, in the order first used
        List<Target> ordered = new ArrayList<>();
        targets.values().stream().filter(Target::email).forEach(ordered::add);
        targets.values().stream().filter(t -> !t.email()).forEach(ordered::add);
        return new NotifyPlan(List.copyOf(ordered), List.copyOf(rules), true);
    }

    private static Rule legacyRule(ObsConfig c, String envType, String ruleType, Map<String, Target> targets, boolean hook) {
        ObsConfig.Channels ch = c.policyFor(envType).getAlerts();
        return new Rule(ruleType, legacyNames(c, envType, Alert.Severity.CRITICAL, ch.getCritical(), targets, hook),
                legacyNames(c, envType, Alert.Severity.WARNING, ch.getWarning(), targets, hook));
    }

    private static List<String> legacyNames(ObsConfig c, String envType, Alert.Severity sev, String channels, Map<String, Target> targets, boolean hook) {
        String ch = channels == null ? "" : channels.toLowerCase(Locale.ROOT);
        List<String> out = new ArrayList<>();
        if (ch.contains("email")) {
            String to = trimOrNull(legacyRecipients(c, envType, sev));
            if (to != null) {
                // named Email, Email 2, ... (an address list may hold commas, which separate names in the routes)
                long emails = targets.values().stream().filter(Target::email).count();
                Target t = targets.computeIfAbsent(to, k -> new Target(emails == 0 ? "Email" : "Email " + (emails + 1), EMAIL, k, null));
                out.add(t.name());
            }
        }
        if (ch.contains("webhook") && hook) {
            out.add(LEGACY_WEBHOOK);
        }
        return List.copyOf(out);
    }

    /** The older recipients of an environment type: its own addresses when set, otherwise the global ones. */
    static String legacyRecipients(ObsConfig cfg, String envType, Alert.Severity sev) {
        ObsConfig.Channels ch = cfg.policyFor(envType).getAlerts();
        String own = sev == Alert.Severity.CRITICAL ? ch.getCriticalEmail() : ch.getWarningEmail();
        if (!blank(own)) {
            return own;
        }
        String globalWarning = cfg.getAlerts().getWarning().getEmail();
        if (sev == Alert.Severity.WARNING && !blank(ch.getCriticalEmail()) && blank(globalWarning)) {
            return ch.getCriticalEmail();
        }
        String critical = cfg.getAlerts().getCritical().getEmail();
        if (sev == Alert.Severity.CRITICAL) {
            return critical;
        }
        return !blank(globalWarning) ? globalWarning : critical;
    }

    /** The delivery choices of a route: known kinds with now, digest or dashboard; the rest is left out. */
    private static Map<String, String> delivery(Map<String, String> in) {
        Map<String, String> out = new LinkedHashMap<>();
        if (in != null) {
            in.forEach((k, v) -> {
                String kind = k == null ? "" : k.trim().toLowerCase(Locale.ROOT);
                String mode = v == null ? "" : v.trim().toLowerCase(Locale.ROOT);
                if (AlertKinds.ALL.contains(kind) && MODES.contains(mode)) {
                    out.put(kind, mode);
                }
            });
        }
        return Map.copyOf(out);
    }

    private static List<String> names(String list) {
        List<String> out = new ArrayList<>();
        if (list != null) {
            for (String s : list.split(",")) {
                if (!s.isBlank() && !"none".equalsIgnoreCase(s.trim())) {
                    out.add(s.trim());
                }
            }
        }
        return List.copyOf(out);
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    private static String trimOrNull(String s) {
        return blank(s) ? null : s.trim();
    }
}
