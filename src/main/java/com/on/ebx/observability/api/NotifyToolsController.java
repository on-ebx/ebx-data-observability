package com.on.ebx.observability.api;

import com.on.ebx.observability.alert.Alert;
import com.on.ebx.observability.alert.AlertEngine;
import com.on.ebx.observability.config.ConfigService;
import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.notify.AlertKinds;
import com.on.ebx.observability.notify.NoiseReport;
import com.on.ebx.observability.notify.NotificationService;
import com.on.ebx.observability.notify.NotifyPlan;
import com.on.ebx.observability.store.ObsStore;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The checking tools of the Alerts and Notifications screen (administrators): who would get an alert, what its
 * message looks like, a sample sent for real, the delivery log, and the noise report with its one-click fix.
 */
@RestController
@RequestMapping("/api/v1/admin/notify")
public class NotifyToolsController {

    /** The rules the screen offers for previews and samples, with a title like the real one ({0} is the environment). */
    static final Map<String, String[]> SAMPLES = sampleRules();

    private final ConfigService config;
    private final NotificationService notifier;
    private final ObsStore store;

    public NotifyToolsController(ConfigService config, NotificationService notifier, ObsStore store) {
        this.config = config;
        this.notifier = notifier;
        this.store = store;
    }

    /** A sample to send: to whom (a destination, rota or person), about which environment, rule and severity. */
    public record SampleForm(String name, String environment, String rule, String severity) { }

    /** The one-click fix of the noise report: this delivery for this kind of alert in this environment type. */
    public record FixForm(String environmentType, String kind, String mode) { }

    @GetMapping("/who")
    public List<NotificationService.WhoRow> who(@RequestParam String environment, @RequestParam(defaultValue = "ebx-down") String rule,
                                                @RequestParam(defaultValue = "CRITICAL") String severity) {
        ObsConfig.Instance in = instance(environment);
        return notifier.who(in, sample(in, rule, severity));
    }

    @GetMapping("/preview")
    public NotificationService.Preview preview(@RequestParam String environment, @RequestParam(defaultValue = "ebx-down") String rule,
                                               @RequestParam(defaultValue = "CRITICAL") String severity, @RequestParam(defaultValue = "OPENED") String kind,
                                               @RequestParam(defaultValue = "en") String language, @RequestParam(defaultValue = "email") String type) {
        ObsConfig.Instance in = instance(environment);
        AlertEngine.Kind k;
        try {
            k = AlertEngine.Kind.valueOf(kind.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Choose what happened: OPENED, REPEAT, RESOLVED or ACKNOWLEDGED.");
        }
        if (!NotifyPlan.TYPES.contains(type)) {
            throw new IllegalArgumentException("Choose Email, Teams, Slack or Other webhook.");
        }
        Alert a = sample(in, rule, severity);
        if (k == AlertEngine.Kind.RESOLVED) {
            a.setStatus(Alert.Status.RESOLVED);
            a.setResolvedAt(Instant.now());
        } else if (k == AlertEngine.Kind.ACKNOWLEDGED) {
            a.setAckBy("Alex");
        }
        return notifier.preview(in, a, k, language, type);
    }

    /** Sends a sample alert, marked as a sample, to one destination, rota or person; waits for the answer. */
    @PostMapping("/sample")
    public NotifyController.Last sample(@RequestBody SampleForm f) {
        if (f == null || f.name() == null || f.name().isBlank()) {
            throw new IllegalArgumentException("Choose where to send the sample.");
        }
        ObsConfig.Instance in = instance(f.environment());
        NotificationService.Delivery d = notifier.sample(f.name().trim(), in, sample(in, f.rule(), f.severity()));
        return new NotifyController.Last(d.ok(), d.message(), d.at());
    }

    /** The messages sent in the last hours, newest first (recipients included: administrators only). */
    @GetMapping("/log")
    public List<ObsStore.Delivery> log(@RequestParam(defaultValue = "48") int hours, @RequestParam(defaultValue = "200") int limit) {
        return store.deliveries(Math.min(Math.max(hours, 1), 24 * 90), Math.min(Math.max(limit, 1), 1000));
    }

    /** The kinds of alert that sent the most messages in the last days, with a suggested fix. */
    @GetMapping("/noise")
    public List<NoiseReport.Item> noise(@RequestParam(defaultValue = "7") int days) {
        return NoiseReport.of(config.get(), store.deliveries(24 * Math.min(Math.max(days, 1), 90), 20000));
    }

    /** Applies a fix of the noise report: the route of that environment type gets this delivery for that kind of alert. */
    @PostMapping("/fix")
    public Map<String, Object> fix(@RequestBody FixForm f) throws IOException {
        ObsConfig c = config.get();
        NotifyPlan plan = NotifyPlan.of(c);
        if (plan.legacy()) {
            throw new IllegalStateException("Save the Alerts and Notifications screen once first, then apply the fix.");
        }
        if (f == null || f.kind() == null || !AlertKinds.ALL.contains(f.kind())
                || f.mode() == null || !NotifyPlan.MODES.contains(f.mode())) {
            throw new IllegalArgumentException("Choose a kind of alert and now, digest or dashboard.");
        }
        String type = f.environmentType() == null || f.environmentType().isBlank() ? NotifyPlan.ALL : f.environmentType().trim();
        if (!type.equals(NotifyPlan.ALL) && !type.matches("[a-zA-Z0-9_-]+")) {
            throw new IllegalArgumentException("'" + type + "' is not an environment type.");
        }
        Map<String, String> v = new LinkedHashMap<>();
        int i = routeIndex(c, type);
        String p = "obs.notify.routes[" + i + "].";
        if (i == c.getNotify().getRoutes().size()) {
            // this type followed all other environments: it gets its own route, starting from theirs
            NotifyPlan.Rule all = plan.rule(null);
            v.put(p + "environment-type", type);
            v.put(p + "critical", all == null ? null : String.join(", ", all.critical()));
            v.put(p + "warning", all == null ? null : String.join(", ", all.warning()));
        }
        v.put(p + "delivery." + f.kind(), f.mode());
        config.setValues(v);
        return Map.of("ok", true, "message", f.kind() + " alerts of " + (type.equals(NotifyPlan.ALL) ? "all other environments" : type) + ": " + f.mode());
    }

    private static int routeIndex(ObsConfig c, String type) {
        List<ObsConfig.Route> rs = c.getNotify().getRoutes();
        for (int i = 0; i < rs.size(); i++) {
            String t = rs.get(i).getEnvironmentType() == null || rs.get(i).getEnvironmentType().isBlank() ? NotifyPlan.ALL : rs.get(i).getEnvironmentType().trim();
            if (t.equalsIgnoreCase(type)) {
                return i;
            }
        }
        return rs.size();
    }

    private ObsConfig.Instance instance(String id) {
        ObsConfig c = config.get();
        ObsConfig.Instance in = id == null ? null : c.findInstance(id.trim());
        if (in == null) {
            if (c.getInstances().isEmpty()) {
                throw new IllegalStateException("Add an environment first.");
            }
            throw new IllegalArgumentException("Choose an environment.");
        }
        return in;
    }

    /** A sample alert of this rule and severity on this environment, as the checks would raise it. */
    static Alert sample(ObsConfig.Instance in, String rule, String severity) {
        String r = rule == null || !SAMPLES.containsKey(rule) ? "ebx-down" : rule;
        Alert a = new Alert();
        a.setId("sample01");
        a.setInstance(in.getId());
        a.setEnvironment(in.getEnvironment());
        a.setRuleKey(SAMPLES.get(r)[0]);
        a.setSeverity("WARNING".equalsIgnoreCase(severity) ? Alert.Severity.WARNING : Alert.Severity.CRITICAL);
        a.setStatus(Alert.Status.OPEN);
        a.setTitle(SAMPLES.get(r)[1].replace("{0}", in.displayName()));
        a.setDetail(SAMPLES.get(r)[2]);
        a.setFirstSeen(Instant.now().minusSeconds(300));
        a.setLastSeen(Instant.now());
        a.setOccurrences(5);
        return a;
    }

    private static Map<String, String[]> sampleRules() {
        Map<String, String[]> m = new LinkedHashMap<>();
        m.put("ebx-down", new String[] {"ebx-down", "EBX {0} is down", "Connection refused (sample)"});
        m.put("db-slow", new String[] {"db-slow", "Repository database of {0} is slow", "Connect and query took 2400 ms (limit 1000 ms)"});
        m.put("jvm-heap", new String[] {"jvm-heap", "EBX {0} heap memory is high", "91 % of old generation after the last GC (3700 of 4096 MB heap used)"});
        m.put("disk-full", new String[] {"disk-full:repository", "The disk of the EBX repository folder of {0} is almost full", "96 % used, 2.1 GB free of 50 GB"});
        m.put("table-stale", new String[] {"table-stale:sample", "Customer in CustomerMaster on {0} has not changed for 3 days", "Freshness limit 24 h"});
        m.put("log-errors", new String[] {"log-errors:sample", "Errors in the EBX log of {0}", "12 errors in kernel.log in the last 5 min"});
        return Map.copyOf(m);
    }
}
