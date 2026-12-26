package com.on.ebx.observability.api;

import com.on.ebx.observability.alert.Alert;
import com.on.ebx.observability.alert.AlertEngine;
import com.on.ebx.observability.collect.CollectorService;
import com.on.ebx.observability.config.ConfigService;
import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.store.ObsStore;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Switches the alerts of one environment off or on (administrators). Off: the environment is still checked and its
 * status shown, but no alert is opened or sent, and the ones open are closed without a message. Optionally for a
 * number of hours, after which they come back on by themselves. Also dismisses one warning (Alerts screen), or opens it
 * again.
 */
@RestController
public class AlertingController {

    private final ConfigService config;
    private final AlertEngine alerts;
    private final ObsStore store;
    private final CollectorService collector;

    public AlertingController(ConfigService config, AlertEngine alerts, ObsStore store, CollectorService collector) {
        this.config = config;
        this.alerts = alerts;
        this.store = store;
        this.collector = collector;
    }

    /** enabled: on or off; hours (when off): 1 to 720, or empty for "until switched on"; reason: optional */
    public record Switch(Boolean enabled, Integer hours, String reason) { }

    @PutMapping("/api/v1/admin/alerting/{id}")
    public Map<String, Object> set(@PathVariable String id, @RequestBody Switch body, Authentication who) throws IOException {
        if (body == null || body.enabled() == null) {
            throw new IllegalArgumentException("Say whether alerts are on or off.");
        }
        List<ObsConfig.Instance> list = new ArrayList<>(config.get().getInstances());
        ObsConfig.Instance in = config.get().findInstance(id);
        if (in == null) {
            throw new IllegalArgumentException("Unknown environment '" + id + "'.");
        }
        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        String by = who == null ? "admin" : who.getName();
        ObsConfig.Alerting al = new ObsConfig.Alerting();
        String text;
        if (body.enabled()) {
            text = "Alerts of " + in.displayName() + " switched on by " + by + ".";
        } else {
            Integer h = body.hours();
            if (h != null && (h < 1 || h > 720)) {
                throw new IllegalArgumentException("Switch alerts off for 1 to 720 hours, or until they are switched on again.");
            }
            String reason = body.reason() == null ? null : body.reason().trim().replaceAll("[\\r\\n]+", " ");
            if (reason != null && reason.length() > 200) {
                reason = reason.substring(0, 200);
            }
            al.setEnabled(false);
            al.setOffBy(by);
            al.setOffAt(now.toString());
            al.setOffUntil(h == null ? null : now.plus(Duration.ofHours(h)).toString());
            al.setOffReason(reason == null || reason.isEmpty() ? null : reason);
            text = "Alerts of " + in.displayName() + " switched off by " + by
                    + (h == null ? " until switched on again" : " for " + h + " h") + (al.getOffReason() == null ? "" : ": " + al.getOffReason()) + ".";
        }
        // switching alerts on or off by hand also ends a pause of the control plane (a planned start, stop or restart):
        // what the administrator chose applies at once
        boolean wasPaused = alerts.paused(in.getId());
        alerts.resume(in.getId());
        if (wasPaused && body.enabled()) {
            text = text.substring(0, text.length() - 1) + "; the pause of the planned control-plane action ends too.";
        }
        ObsConfig.Instance copy = in;
        copy.setAlerting(al);
        list.set(list.indexOf(in), copy);
        config.saveInstances(list);
        if (!body.enabled()) {
            alerts.silence(in.getId(), now);
        }
        store.event(in.getId(), "service", "alerting", body.enabled() ? "INFO" : "WARN", text, null, now);
        LoggerFactory.getLogger(AlertingController.class).info("ALERTS {} {} {}", body.enabled() ? "ON" : "OFF", in.logTag(), text);
        collector.runCycle(false);   // the cards follow at once
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", in.getId());
        out.put("enabled", body.enabled());
        out.put("until", al.getOffUntil());
        out.put("message", text);
        return out;
    }

    /** Dismisses an open warning: quiet while its problem lasts, resolved when it clears, open again if it turns critical. */
    @PostMapping("/api/v1/admin/alerts/{id}/dismiss")
    public Alert dismiss(@PathVariable String id, Authentication who) {
        Alert a = alerts.dismiss(id, who == null ? "admin" : who.getName());
        collector.runCycle(false);   // the cards and counts follow at once
        return a;
    }

    /** Opens a dismissed warning again. */
    @PostMapping("/api/v1/admin/alerts/{id}/reopen")
    public Alert reopen(@PathVariable String id, Authentication who) {
        Alert a = alerts.reopen(id, who == null ? "admin" : who.getName());
        collector.runCycle(false);
        return a;
    }
}
