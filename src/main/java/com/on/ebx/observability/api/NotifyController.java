package com.on.ebx.observability.api;

import com.on.ebx.observability.config.ConfigService;
import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.config.SecretResolver;
import com.on.ebx.observability.config.SecretsGuard;
import com.on.ebx.observability.notify.NotificationService;
import com.on.ebx.observability.notify.AlertKinds;
import com.on.ebx.observability.notify.NotifyPlan;
import com.on.ebx.observability.notify.Texts;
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

    /**
     * A destination as the screen shows it; to, webhook and last message only for administrators. failures: failed
     * deliveries in a row (the screen warns from 3).
     */
    public record DestinationView(String name, String type, String to, String webhook, Last last, String language, boolean weeklySummary, int failures) {
        DestinationView forViewer() {
            return new DestinationView(name, type, null, null, last == null ? null : new Last(last.ok(), null, last.at()), language, weeklySummary, failures);
        }
    }

    /** The last delivery to a destination since the service started. */
    public record Last(boolean ok, String message, Instant at) { }

    /** Who gets what for one environment type (type * = every other type), and the environments of that type. */
    public record RouteView(String environmentType, List<String> environments, List<String> critical, List<String> warning, Map<String, String> delivery) { }

    /** The mail server (administrators). */
    public record MailView(String host, Integer port, String from, String user, String password) { }

    /**
     * The whole screen. legacy: read from the older settings, saved in the new form at the next save. People (with
     * their addresses) only for administrators; viewers get their names in the rotas.
     */
    public record NotifyView(List<DestinationView> destinations, List<RouteView> routes, String digest, String renotify, boolean sendResolved,
                             MailView mail, boolean legacy, List<String> types, List<NotifyForms.PersonForm> people, List<NotifyForms.RotaForm> rotas,
                             List<NotifyForms.WindowForm> maintenance, NotifyForms.OptionsForm options, List<String> kinds, List<String> languages,
                             String mode) {
        NotifyView forViewer() {
            return new NotifyView(destinations.stream().map(DestinationView::forViewer).toList(), routes, digest, renotify, sendResolved, null, legacy, types,
                    null, rotas, maintenance, options, kinds, languages, mode);
        }
    }

    /** A destination from the screen. webhookUrl blank = keep the saved one of the destination named was. */
    public record DestinationForm(String name, String type, String to, String webhookUrl, String was, String language, Boolean weeklySummary) {

        public DestinationForm(String name, String type, String to, String webhookUrl, String was) {
            this(name, type, to, webhookUrl, was, null, null);
        }
    }

    /** A route from the screen. */
    public record RouteForm(String environmentType, List<String> critical, List<String> warning, Map<String, String> delivery) { }

    /** The mail server from the screen; a blank password keeps the saved one. */
    public record MailForm(String host, Integer port, String from, String user, String password) { }

    /** Everything the screen saves at once. */
    public record NotifyForm(List<DestinationForm> destinations, List<RouteForm> routes, String digest, String renotify, Boolean sendResolved, MailForm mail,
                             List<NotifyForms.PersonForm> people, List<NotifyForms.RotaForm> rotas, List<NotifyForms.WindowForm> maintenance,
                             NotifyForms.OptionsForm options, String mode) { }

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
        Set<String> people = form.people() == null ? lower(c.getPeople().stream().map(p -> p.getName()).toList())
                : NotifyForms.people(v, form.people(), c);
        Set<String> rotas = form.rotas() == null ? lower(c.getNotify().getRotas().stream().map(r -> r.getName()).toList())
                : NotifyForms.rotas(v, form.rotas(), people, c);
        Set<String> routable = new HashSet<>(names);
        for (Set<String> other : List.of(rotas, people)) {
            for (String n : other) {
                if (!routable.add(n)) {
                    throw new IllegalArgumentException("'" + n + "' is the name of two things (destinations, rotas, people): give each its own name.");
                }
            }
        }
        if (form.maintenance() != null) {
            NotifyForms.windows(v, form.maintenance(), c);
        }
        if (form.options() != null) {
            NotifyForms.options(v, form.options());
        }
        if (form.mode() != null) {
            v.put("obs.notify.mode", ObsConfig.Notify.ADVANCED.equalsIgnoreCase(form.mode().trim()) ? ObsConfig.Notify.ADVANCED : null);
        }
        int routes = routeValues(v, form.routes() == null ? List.of() : form.routes(), routable, c);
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
            if (d.language() != null && !d.language().isBlank() && !Texts.LANGUAGES.contains(d.language().trim().toLowerCase(Locale.ROOT))) {
                throw new IllegalArgumentException("The language of " + name + " is en, fr or es.");
            }
            v.put(p + "language", d.language() == null || d.language().isBlank() ? null : d.language().trim().toLowerCase(Locale.ROOT));
            v.put(p + "weekly-summary", Boolean.TRUE.equals(d.weeklySummary()) ? "true" : null);
        }
        NotifyForms.clear(v, "obs.notify.destinations[", ds.size(), c.getNotify().getDestinations().size(), "name", "type", "to", "webhook-url", "language", "weekly-summary");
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
            for (String kind : AlertKinds.ALL) {
                String mode = r.delivery() == null ? null : r.delivery().get(kind);
                if (mode != null && !mode.isBlank() && !NotifyPlan.MODES.contains(mode.trim().toLowerCase(Locale.ROOT))) {
                    throw new IllegalArgumentException("'" + mode + "' is not a delivery: choose now, digest or dashboard.");
                }
                v.put(p + "delivery." + kind, mode == null || mode.isBlank() ? null : mode.trim().toLowerCase(Locale.ROOT));
            }
        }
        for (int i = n; i < c.getNotify().getRoutes().size(); i++) {
            for (String kind : AlertKinds.ALL) {
                v.put("obs.notify.routes[" + i + "].delivery." + kind, null);
            }
        }
        NotifyForms.clear(v, "obs.notify.routes[", n, c.getNotify().getRoutes().size(), "environment-type", "critical", "warning");
        return n;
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
        v.put("obs.alerts.warning.digest", NotifyForms.duration(form.digest()));
        v.put("obs.alerts.renotify", NotifyForms.duration(form.renotify()));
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
                ? new NotifyPlan.Target(name, type, emails(name, d.to()), null, d.language(), false)
                : new NotifyPlan.Target(name, type, null, webhook(name, d, NotifyPlan.of(config.get())), d.language(), false);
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
                    d == null ? null : new Last(d.ok(), d.message(), d.at()), t.language(), t.weekly(), notifier.failures(t.name())));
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
            routes.add(new RouteView(type, byType.getOrDefault(type, List.of()), own ? r.critical() : null, own ? r.warning() : null, own ? r.delivery() : null));
        }
        NotifyPlan.Rule all = plan.rule(null);
        List<String> everyone = plan.routes().isEmpty() && !plan.legacy() ? plan.destinations().stream().map(NotifyPlan.Target::name).toList() : List.of();
        routes.add(new RouteView(NotifyPlan.ALL, List.of(), all != null ? all.critical() : everyone, all != null ? all.warning() : everyone,
                all != null ? all.delivery() : Map.of()));
        ObsConfig.Mail m = c.getMail();
        return new NotifyView(ds, routes, Durations.text(c.getAlerts().getWarning().getDigest()), Durations.text(c.getAlerts().getRenotify()),
                c.getAlerts().isSendResolved(), new MailView(m.getHost(), m.getPort(), m.getFrom(), m.getUser(), SecretResolver.describe(m.getPassword())),
                plan.legacy(), NotifyPlan.TYPES, NotifyForms.people(c), NotifyForms.rotas(c, notifier.people()), NotifyForms.windows(c),
                NotifyForms.options(c), AlertKinds.ALL, Texts.LANGUAGES, c.getNotify().advanced() ? ObsConfig.Notify.ADVANCED : ObsConfig.Notify.STANDARD);
    }

    private static Set<String> lower(List<String> names) {
        Set<String> out = new HashSet<>();
        names.stream().filter(n -> n != null && !n.isBlank()).forEach(n -> out.add(n.trim().toLowerCase(Locale.ROOT)));
        return out;
    }

    private static String emails(String name, String to) {
        List<String> ok = new ArrayList<>();
        for (String a : (to == null ? "" : to).split("[,;\\s]+")) {
            if (a.isBlank()) {
                continue;
            }
            if (!a.trim().matches(NotifyForms.EMAIL_PATTERN)) {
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
                    throw new IllegalArgumentException("No destination, rota or person is named '" + s.trim() + "'.");
                }
                out.add(s.trim());
            }
        }
        return out.isEmpty() ? null : String.join(", ", out);
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
