package com.onebx.observability.api;

import com.onebx.observability.ai.SummaryService;
import com.onebx.observability.alert.Alert;
import com.onebx.observability.alert.AlertEngine;
import com.onebx.observability.collect.CollectorService;
import com.onebx.observability.collect.Snapshot;
import com.onebx.observability.config.ConfigService;
import com.onebx.observability.config.ConfigValidator;
import com.onebx.observability.config.ObsConfig;
import com.onebx.observability.notify.NotificationService;
import com.onebx.observability.store.ObsStore;
import com.onebx.observability.store.StoredEvent;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Read API behind the live report (viewer role), plus "check now". */
@RestController
@RequestMapping("/api/v1")
public class ApiController {

    private final ConfigService config;
    private final ConfigValidator validator;
    private final CollectorService collector;
    private final AlertEngine alerts;
    private final ObsStore store;
    private final SummaryService summary;
    private final NotificationService notifier;

    public ApiController(ConfigService config, ConfigValidator validator, CollectorService collector, AlertEngine alerts,
                         ObsStore store, SummaryService summary, NotificationService notifier) {
        this.config = config;
        this.validator = validator;
        this.collector = collector;
        this.alerts = alerts;
        this.store = store;
        this.summary = summary;
        this.notifier = notifier;
    }

    @GetMapping("/fleet")
    public Map<String, Object> fleet() {
        ObsConfig cfg = config.get();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("edition", cfg.getEdition());
        out.put("lastCycle", collector.lastCycle());
        out.put("interval", cfg.getInterval() == null ? null : cfg.getInterval().getSeconds());
        out.put("instances", collector.latest().values());
        out.put("openAlerts", alerts.open());
        out.put("warnings", validator.validate(cfg, config.loadError()));
        out.put("serverTime", Instant.now());
        return out;
    }

    @GetMapping("/instances/{id}")
    public ResponseEntity<Snapshot> instance(@PathVariable String id) {
        Snapshot s = collector.latest(id);
        return s == null ? ResponseEntity.notFound().build() : ResponseEntity.ok(s);
    }

    @GetMapping("/instances/{id}/series")
    public List<double[]> series(@PathVariable String id, @RequestParam String metric,
                                 @RequestParam(required = false) String subject,
                                 @RequestParam(defaultValue = "6") int hours) {
        return store.series(id, metric, subject, Math.min(Math.max(hours, 1), 24 * 30));
    }

    @GetMapping("/alerts")
    public List<Alert> alerts(@RequestParam(required = false, defaultValue = "open") String status,
                              @RequestParam(required = false) String instance,
                              @RequestParam(defaultValue = "200") int limit) {
        return store.alerts("all".equalsIgnoreCase(status) ? null : status, instance, limit);
    }

    @GetMapping("/events")
    public List<StoredEvent> events(@RequestParam(required = false) String q,
                                    @RequestParam(required = false) String instance,
                                    @RequestParam(required = false) String level,
                                    @RequestParam(defaultValue = "24") int hours,
                                    @RequestParam(defaultValue = "200") int limit,
                                    @RequestParam(defaultValue = "false") boolean includeIgnored) {
        return store.searchEvents(q, instance, level, hours, limit, includeIgnored);
    }

    @GetMapping("/ai/summary")
    public Map<String, Object> aiSummary(@RequestParam(required = false) String instance) {
        return summary.summarize(instance);
    }

    @GetMapping("/ai/explain/{alertId}")
    public Map<String, Object> explain(@PathVariable String alertId) {
        return summary.explain(alertId);
    }

    @GetMapping("/me")
    public Map<String, Object> me(Authentication auth) {
        List<String> roles = auth.getAuthorities().stream().map(GrantedAuthority::getAuthority).toList();
        return Map.of("user", auth.getName(), "admin", roles.contains("ROLE_ADMIN"), "roles", roles);
    }

    @GetMapping("/theme")
    public Map<String, String> theme() {
        ObsConfig.Theme t = config.get().getTheme();
        Map<String, String> m = new LinkedHashMap<>();
        // Captured from the EBX 6.3 default theme (MultiDomain / advanced perspective)
        m.put("main", or(t.getMainColor(), "#7F17FF"));
        m.put("header", "#FFFFFF");
        m.put("headerText", "#000000");
        m.put("subHeader", or(t.getHeaderColor(), "#07073C"));
        m.put("subHeaderText", "#FFFFFF");
        m.put("button", or(t.getButtonColor(), "#5FFFB7"));
        m.put("buttonText", "#000000");
        m.put("buttonBorder", "#33837A");
        m.put("workspace", "#F2F2F2");
        m.put("label", "#909090");
        m.put("inputBorder", "#D0D0D0");
        m.put("font", "Lato, 'Segoe UI', Arial, sans-serif");
        m.put("mono", "'Droid Sans Mono', Consolas, monospace");
        return m;
    }

    @PostMapping("/collect")
    public Map<String, Object> collectNow() {
        collector.runCycle();
        return Map.of("lastCycle", collector.lastCycle());
    }

    @PostMapping("/notify/test")
    public ResponseEntity<Map<String, Object>> testNotify() {
        return ResponseEntity.status(HttpStatus.OK).body(Map.of("results", notifier.test()));
    }

    private static String or(String v, String def) {
        return v == null || v.isBlank() ? def : v;
    }
}
