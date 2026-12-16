package com.on.ebx.observability.api;

import com.on.ebx.observability.config.ConfigService;
import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.config.SecretResolver;
import com.on.ebx.observability.config.SecretsGuard;
import com.on.ebx.observability.notify.NotificationService;
import com.on.ebx.observability.notify.NotifyPlan;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The Alerts and Notifications screen: where alerts go (destinations), who gets what (a route per environment type),
 * delivery (digest, repeat, resolved) and the mail server. Reading is for viewers without addresses, webhooks or the
 * mail server; saving and testing are for administrators (under /api/v1/admin).
 */
@RestController
@RequestMapping("/api/v1")
public class NotifyController {

    private static final String EMAIL_PATTERN = "[^@\\s]+@[^@\\s]+\\.[^@\\s]+";

    private final ConfigService config;
    private final NotificationService notifier;
    private final SecretResolver secrets;
    private final SecretsGuard guard;
    private final ConfigView view;

    public NotifyController(ConfigService config, NotificationService notifier, SecretResolver secrets, SecretsGuard guard, ConfigView view) {
        this.config = config;
        this.notifier = notifier;
        this.secrets = secrets;
        this.guard = guard;
        this.view = view;
    }

    /** A destination as the screen shows it; to, webhook and last message only for administrators. */
    public record DestinationView(String name, String type, String to, String webhook, Last last) {
        DestinationView forViewer() {
            return new DestinationView(name, type, null, null, last == null ? null : new Last(last.ok(), null, last.at()));
        }
    }

    /** The last delivery to a destination since the service started. */
    public record Last(boolean ok, String message, Instant at) { }

    /** Who gets what for one environment type (type * = every other type), and the environments of that type. */
    public record RouteView(String environmentType, List<String> environments, List<String> critical, List<String> warning) { }

    /** The mail server (administrators). */
    public record MailView(String host, Integer port, String from, String user, String password) { }

    /** The whole screen. legacy: read from the older settings, saved in the new form at the next save. */
    public record NotifyView(List<DestinationView> destinations, List<RouteView> routes, String digest, String renotify, boolean sendResolved,
                             MailView mail, boolean legacy, List<String> types) {
        NotifyView forViewer() {
            return new NotifyView(destinations.stream().map(DestinationView::forViewer).toList(), routes, digest, renotify, sendResolved, null, legacy, types);
        }
    }

    /** A destination from the screen. webhookUrl blank = keep the saved one of the destination named was. */
    public record DestinationForm(String name, String type, String to, String webhookUrl, String was) { }

    /** A route from the screen. */
    public record RouteForm(String environmentType, List<String> critical, List<String> warning) { }

    /** The mail server from the screen; a blank password keeps the saved one. */
    public record MailForm(String host, Integer port, String from, String user, String password) { }

    /** Everything the screen saves at once. */
    public record NotifyForm(List<DestinationForm> destinations, List<RouteForm> routes, String digest, String renotify, Boolean sendResolved, MailForm mail) { }

    @GetMapping("/notify")
    public NotifyView read(Authentication who) {
        NotifyView v = view(config.get());
        return ConfigController.isAdmin(who) ? v : v.forViewer();
    }

    @PutMapping("/admin/notify")
    public Map<String, Object> save(@RequestBody NotifyForm form) throws IOException {
        if (form == null) {
            throw new IllegalArgumentException("Nothing to save.");
        }
        ObsConfig c = config.get();
        Map<String, String> v = new LinkedHashMap<>();
        List<DestinationForm> ds = form.destinations() == null ? List.of() : form.destinations();
        Set<String> names = destinationValues(v, ds, c, NotifyPlan.of(c));
        int routes = routeValues(v, form.routes() == null ? List.of() : form.routes(), names, c);
        if (!ds.isEmpty() && routes == 0) {
            throw new IllegalArgumentException("Say who gets what for at least All environments.");
        }
        olderSettingsRemoved(v, c);
        deliveryValues(v, form);
        try {
            config.setValues(v);
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("Not saved: " + e.getMessage());
        }
        guard.protect();
        return Map.of("notify", view(config.get()), "warnings", view.warnings());
    }

    /** The settings of the destinations (and the removal of the ones no longer there); returns their names, lower case. */
    private Set<String> destinationValues(Map<String, String> v, List<DestinationForm> ds, ObsConfig c, NotifyPlan before) {
        Set<String> names = new HashSet<>();
        for (int i = 0; i < ds.size(); i++) {
            DestinationForm d = ds.get(i);
            String name = d.name() == null ? "" : d.name().trim();
            if (name.isEmpty() || name.contains(",") || name.length() > 60) {
                throw new IllegalArgumentException("Give each destination a short name without commas.");
            }
            if (!names.add(name.toLowerCase(Locale.ROOT))) {
                throw new IllegalArgumentException("Two destinations are named '" + name + "': give each its own name.");
            }
            String type = d.type() == null ? "" : d.type().trim().toLowerCase(Locale.ROOT);
            if (!NotifyPlan.TYPES.contains(type)) {
                throw new IllegalArgumentException("'" + name + "': choose Email, Teams, Slack or Other webhook.");
            }
            String p = "obs.notify.destinations[" + i + "].";
            boolean email = NotifyPlan.EMAIL.equals(type);
            v.put(p + "name", name);
            v.put(p + "type", type);
            v.put(p + "to", email ? emails(name, d.to()) : null);
            v.put(p + "webhook-url", email ? null : webhook(name, d, before));
        }
        clearFrom(v, "obs.notify.destinations[", ds.size(), c.getNotify().getDestinations().size(), "name", "type", "to", "webhook-url");
        return names;
    }

    /** The settings of the routes, one per environment type (the first wins); returns how many were written. */
    private static int routeValues(Map<String, String> v, List<RouteForm> rs, Set<String> names, ObsConfig c) {
        Set<String> types = new HashSet<>();
        int n = 0;
        for (RouteForm r : rs) {
            String type = r.environmentType() == null || r.environmentType().isBlank() ? NotifyPlan.ALL : r.environmentType().trim();
            if (!type.equals(NotifyPlan.ALL) && !type.matches("[a-zA-Z0-9_-]+")) {
                throw new IllegalArgumentException("'" + type + "' is not an environment type.");
            }
            if (!types.add(type.toLowerCase(Locale.ROOT))) {
                continue;
            }
            String p = "obs.notify.routes[" + n++ + "].";
            v.put(p + "environment-type", type);
            v.put(p + "critical", routeNames(r.critical(), names));
            v.put(p + "warning", routeNames(r.warning(), names));
        }
        clearFrom(v, "obs.notify.routes[", n, c.getNotify().getRoutes().size(), "environment-type", "critical", "warning");
        return n;
    }

    /** Removes the keys of the list entries from {@code from} to {@code to} (entries no longer there). */
    private static void clearFrom(Map<String, String> v, String prefix, int from, int to, String... keys) {
        for (int i = from; i < to; i++) {
            for (String k : keys) {
                v.put(prefix + i + "]." + k, null);
            }
        }
    }

    /** The older settings are now written in the new form: removed, so nothing is read twice. */
    private static void olderSettingsRemoved(Map<String, String> v, ObsConfig c) {
        for (String k : new String[] {"obs.alerts.critical.email", "obs.alerts.warning.email", "obs.alerts.webhook.url", "obs.alerts.webhook.format"}) {
            v.put(k, null);
        }
        for (String t : c.getEnvironments().keySet()) {
            for (String k : new String[] {"critical", "warning", "critical-email", "warning-email"}) {
                v.put("obs.environments." + t + ".alerts." + k, null);
            }
        }
    }

    /** Digest, repeat, resolved messages and the mail server (a blank password keeps the saved one). */
    private void deliveryValues(Map<String, String> v, NotifyForm form) {
        v.put("obs.alerts.warning.digest", durationOrNull(form.digest()));
        v.put("obs.alerts.renotify", durationOrNull(form.renotify()));
        v.put("obs.alerts.send-resolved", form.sendResolved() == null || form.sendResolved() ? null : "false");
        if (form.mail() == null) {
            return;
        }
        MailForm m = form.mail();
        v.put("obs.mail.host", blankToNull(m.host()));
        v.put("obs.mail.port", m.port() == null ? null : String.valueOf(m.port()));
        v.put("obs.mail.from", blankToNull(m.from()));
        v.put("obs.mail.user", blankToNull(m.user()));
        if (m.password() != null && !m.password().isBlank()) {
            v.put("obs.mail.password", secrets.protect(m.password()));
        }
    }

    /** Sends a test message to one destination as typed (saved or not); the answer says what to fix. */
    @PostMapping("/admin/notify/test")
    public Last test(@RequestBody DestinationForm d) {
        if (d == null || d.type() == null || !NotifyPlan.TYPES.contains(d.type().trim().toLowerCase(Locale.ROOT))) {
            throw new IllegalArgumentException("Choose Email, Teams, Slack or Other webhook.");
        }
        String type = d.type().trim().toLowerCase(Locale.ROOT);
        String name = d.name() == null || d.name().isBlank() ? "Test" : d.name().trim();
        NotifyPlan.Target t = NotifyPlan.EMAIL.equals(type)
                ? new NotifyPlan.Target(name, type, emails(name, d.to()), null)
                : new NotifyPlan.Target(name, type, null, webhook(name, d, NotifyPlan.of(config.get())));
        NotificationService.Delivery r = notifier.testDestination(t);
        return new Last(r.ok(), r.message(), r.at());
    }

    /** The screen's view of these settings (the older ones read as the same plan). */
    NotifyView view(ObsConfig c) {
        NotifyPlan plan = NotifyPlan.of(c);
        Map<String, NotificationService.Delivery> last = notifier.lastResults();
        List<DestinationView> ds = new ArrayList<>();
        for (NotifyPlan.Target t : plan.destinations()) {
            NotificationService.Delivery d = last.get(t.name().toLowerCase(Locale.ROOT));
            ds.add(new DestinationView(t.name(), t.type(), t.to(), t.email() ? null : SecretResolver.describe(t.webhookUrl()),
                    d == null ? null : new Last(d.ok(), d.message(), d.at())));
        }
        // a row per environment type in use or routed, then every other type
        Map<String, List<String>> byType = new LinkedHashMap<>();
        for (ObsConfig.Instance in : c.getInstances()) {
            if (in.getEnvironment() != null) {
                byType.computeIfAbsent(in.getEnvironment().toLowerCase(Locale.ROOT), k -> new ArrayList<>()).add(in.getId());
            }
        }
        Set<String> rows = new LinkedHashSet<>(byType.keySet());
        plan.routes().stream().map(NotifyPlan.Rule::environmentType).filter(t -> !NotifyPlan.ALL.equals(t)).map(t -> t.toLowerCase(Locale.ROOT)).forEach(rows::add);
        List<RouteView> routes = new ArrayList<>();
        for (String type : rows) {
            NotifyPlan.Rule r = plan.rule(type);
            boolean own = r != null && r.environmentType().equalsIgnoreCase(type);
            routes.add(new RouteView(type, byType.getOrDefault(type, List.of()), own ? r.critical() : null, own ? r.warning() : null));
        }
        NotifyPlan.Rule all = plan.rule(null);
        List<String> everyone = plan.routes().isEmpty() && !plan.legacy() ? plan.destinations().stream().map(NotifyPlan.Target::name).toList() : List.of();
        routes.add(new RouteView(NotifyPlan.ALL, List.of(), all != null ? all.critical() : everyone, all != null ? all.warning() : everyone));
        ObsConfig.Mail m = c.getMail();
        return new NotifyView(ds, routes, Durations.text(c.getAlerts().getWarning().getDigest()), Durations.text(c.getAlerts().getRenotify()),
                c.getAlerts().isSendResolved(), new MailView(m.getHost(), m.getPort(), m.getFrom(), m.getUser(), SecretResolver.describe(m.getPassword())),
                plan.legacy(), NotifyPlan.TYPES);
    }

    private static String emails(String name, String to) {
        List<String> ok = new ArrayList<>();
        for (String a : (to == null ? "" : to).split("[,;\\s]+")) {
            if (a.isBlank()) {
                continue;
            }
            if (!a.trim().matches(EMAIL_PATTERN)) {
                throw new IllegalArgumentException("'" + a.trim() + "' is not an email address (" + name + ").");
            }
            ok.add(a.trim());
        }
        if (ok.isEmpty()) {
            throw new IllegalArgumentException("Type at least one address for " + name + ".");
        }
        return String.join(", ", ok);
    }

    /** The webhook to save: the one typed (an https address or a reference), or the saved one of the destination it was. */
    private String webhook(String name, DestinationForm d, NotifyPlan saved) {
        String typed = d.webhookUrl() == null ? "" : d.webhookUrl().trim();
        if (typed.isEmpty()) {
            NotifyPlan.Target old = d.was() == null ? null : saved.find(d.was());
            if (old == null || old.webhookUrl() == null) {
                throw new IllegalArgumentException("Paste the webhook address of " + name + ".");
            }
            return old.webhookUrl();
        }
        String low = typed.toLowerCase(Locale.ROOT);
        if (!(low.startsWith("https://") || low.startsWith("http://") || SecretResolver.isReference(typed))) {
            throw new IllegalArgumentException("The webhook address of " + name + " starts with https:// (or is an env:, file: or vault: reference).");
        }
        return secrets.protect(typed);
    }

    private static String routeNames(List<String> list, Set<String> names) {
        if (list == null || list.isEmpty()) {
            return null;
        }
        List<String> out = new ArrayList<>();
        for (String s : list) {
            if (s != null && !s.isBlank()) {
                if (!names.contains(s.trim().toLowerCase(Locale.ROOT))) {
                    throw new IllegalArgumentException("No destination is named '" + s.trim() + "'.");
                }
                out.add(s.trim());
            }
        }
        return out.isEmpty() ? null : String.join(", ", out);
    }

    private static String durationOrNull(String s) {
        if (s == null || s.isBlank()) {
            return null;
        }
        String t = s.trim();
        if (!t.matches("\\d+\\s*(ms|s|m|h|d)?")) {
            throw new IllegalArgumentException("'" + t + "' is not a duration; examples: 15m, 1h, 0 (off).");
        }
        return t;
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
