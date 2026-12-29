package com.on.ebx.observability.api;

import com.on.ebx.observability.access.BuiltInAccounts;
import com.on.ebx.observability.access.LocalUser;
import com.on.ebx.observability.access.PasswordRules;
import com.on.ebx.observability.access.Permissions;
import com.on.ebx.observability.access.Role;
import com.on.ebx.observability.access.UserStore;
import com.on.ebx.observability.ai.SummaryService;
import com.on.ebx.observability.alert.Alert;
import com.on.ebx.observability.alert.AlertEngine;
import com.on.ebx.observability.collect.CollectorService;
import com.on.ebx.observability.collect.Snapshot;
import com.on.ebx.observability.config.ConfigService;
import com.on.ebx.observability.config.ConfigValidator;
import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.notify.NotificationService;
import com.on.ebx.observability.security.SsoRoles;
import com.on.ebx.observability.security.SsoState;
import com.on.ebx.observability.store.ObsStore;
import com.on.ebx.observability.store.StoredEvent;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** Read API behind the live dashboard (viewer role), plus "check now". */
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
    private final SsoState sso;
    private final Permissions permissions;
    private final UserStore users;
    private final BuiltInAccounts builtIn;
    private final ObjectMapper mapper;

    public ApiController(ConfigService config, ConfigValidator validator, CollectorService collector, AlertEngine alerts,
                         ObsStore store, SummaryService summary, NotificationService notifier, SsoState sso, ObjectMapper mapper,
                         Permissions permissions, UserStore users, BuiltInAccounts builtIn) {
        this.builtIn = builtIn;
        this.permissions = permissions;
        this.users = users;
        this.sso = sso;
        this.mapper = mapper;
        this.config = config;
        this.validator = validator;
        this.collector = collector;
        this.alerts = alerts;
        this.store = store;
        this.summary = summary;
        this.notifier = notifier;
    }

    @GetMapping("/fleet")
    public Map<String, Object> fleet(Authentication who) {
        ObsConfig cfg = config.get();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("edition", cfg.isFullEdition() ? "full" : "lite");
        out.put("appName", cfg.appName());
        out.put("dataInterval", cfg.getDataInterval() == null ? null : cfg.getDataInterval().getSeconds());
        out.put("lastCycle", collector.lastCycle());
        out.put("slowCheckMs", cfg.thresholdsInUse().getSlowCheck() == null ? 10000 : cfg.thresholdsInUse().getSlowCheck().toMillis());
        out.put("interval", cfg.getInterval() == null ? null : cfg.getInterval().getSeconds());
        // viewers get no addresses or folders
        boolean admin = ConfigController.isAdmin(who);
        out.put("instances", admin ? collector.latest().values()
                : collector.latest().values().stream().map(s -> SnapshotView.forViewer(mapper, s)).toList());
        out.put("openAlerts", alerts.open());
        out.put("warnings", validator.validateCached(cfg, config.loadError()));
        out.put("serverTime", Instant.now());
        return out;
    }

    @GetMapping("/instances/{id}")
    public ResponseEntity<Object> instance(@PathVariable String id, Authentication who) {
        Snapshot s = collector.latest(id);
        if (s == null) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok(ConfigController.isAdmin(who) ? s : SnapshotView.forViewer(mapper, s));
    }

    @GetMapping("/instances/{id}/series")
    public List<double[]> series(@PathVariable String id, @RequestParam String metric,
                                 @RequestParam(required = false) String subject,
                                 @RequestParam(required = false) Integer minutes,
                                 @RequestParam(required = false) Integer hours) {
        int m = Math.min(Math.max(minutes != null ? minutes : (hours != null ? hours * 60 : 5), 1), 60 * 24 * 31);
        if (metric == null || !metric.matches("[a-z0-9_]{1,64}")) {
            throw new IllegalArgumentException("Unknown metric.");
        }
        // every open browser asks for the same charts at every refresh: answer from a short cache
        String key = id + '|' + metric + '|' + (subject == null ? "" : subject) + '|' + m;
        long ttl = Math.max(1000, Math.min(15_000, m * 60_000L / 300));
        long now = System.currentTimeMillis();
        CachedSeries c = seriesCache.get(key);
        if (c != null && now - c.at() < ttl) {
            return c.points();
        }
        List<double[]> pts = store.series(id, metric, subject, m);
        if (seriesCache.size() > 5000) {
            seriesCache.clear();
        }
        seriesCache.put(key, new CachedSeries(now, pts));
        return pts;
    }

    /** Most environments one chart of a custom view may compare. */
    static final int MAX_SERIES_INSTANCES = 20;

    /**
     * One measure for several environments in one request (the charts of a custom view): {"<id>": [[time, value], ...]}.
     * Each environment is answered as by /instances/{id}/series, from the same short cache.
     */
    @GetMapping("/series")
    public Map<String, List<double[]>> seriesOf(@RequestParam String metric, @RequestParam String instances,
                                                @RequestParam(required = false) Integer minutes) {
        List<String> ids = Arrays.stream(instances.split(",")).map(String::trim).filter(s -> !s.isEmpty()).distinct().toList();
        if (ids.isEmpty() || ids.size() > MAX_SERIES_INSTANCES) {
            throw new IllegalArgumentException("Choose 1 to " + MAX_SERIES_INSTANCES + " environments.");
        }
        Map<String, List<double[]>> out = new LinkedHashMap<>();
        for (String id : ids) {
            out.put(id, series(id, metric, null, minutes, null));
        }
        return out;
    }

    /**
     * Several measures of one environment in one request (the charts of its details): {"<metric>": [[time, value], ...]}.
     * Each is answered as by /instances/{id}/series, from the same short cache; the ones not in it are read from the
     * history database in ONE query: one request and one pass over the history instead of one per chart.
     */
    @GetMapping("/instances/{id}/charts")
    public Map<String, List<double[]>> charts(@PathVariable String id, @RequestParam String metrics,
                                              @RequestParam(required = false) Integer minutes) {
        List<String> names = Arrays.stream(metrics.split(",")).map(String::trim).filter(s -> !s.isEmpty()).distinct().toList();
        if (names.isEmpty() || names.size() > MAX_CHARTS) {
            throw new IllegalArgumentException("Choose 1 to " + MAX_CHARTS + " measures.");
        }
        int m = Math.min(Math.max(minutes != null ? minutes : 5, 1), 60 * 24 * 31);
        long ttl = Math.max(1000, Math.min(15_000, m * 60_000L / 300));
        long now = System.currentTimeMillis();
        Map<String, List<double[]>> out = new LinkedHashMap<>();
        List<String> missing = new ArrayList<>();
        for (String metric : names) {
            if (!metric.matches("[a-z0-9_]{1,64}")) {
                throw new IllegalArgumentException("Unknown metric.");
            }
            CachedSeries c = seriesCache.get(id + '|' + metric + "||" + m);
            out.put(metric, c != null && now - c.at() < ttl ? c.points() : null);
            if (out.get(metric) == null) {
                missing.add(metric);
            }
        }
        if (!missing.isEmpty()) {
            Map<String, List<double[]>> read = store.seriesOf(id, missing, m);
            if (seriesCache.size() > 5000) {
                seriesCache.clear();
            }
            for (String metric : missing) {
                List<double[]> pts = read.getOrDefault(metric, List.of());
                out.put(metric, pts);
                seriesCache.put(id + '|' + metric + "||" + m, new CachedSeries(now, pts));
            }
        }
        return out;
    }

    /**
     * The record count of every checked table of one environment over time, in one request and one history query (the
     * charts of Business data health): {"<subject>": [[time, value], ...]}. Answered from a short cache, like the
     * other charts, since every open browser asks for the same at every refresh.
     */
    @GetMapping("/instances/{id}/data-series")
    public Map<String, List<double[]>> dataSeries(@PathVariable String id, @RequestParam(required = false) Integer minutes) {
        int m = Math.min(Math.max(minutes != null ? minutes : 5, 1), 60 * 24 * 31);
        String key = id + '|' + m;
        long ttl = Math.max(1000, Math.min(15_000, m * 60_000L / 300));
        long now = System.currentTimeMillis();
        CachedSubjects c = dataSeriesCache.get(key);
        if (c != null && now - c.at() < ttl) {
            return c.points();
        }
        Map<String, List<double[]>> pts = store.subjectSeries(id, "table_rows", m);
        if (dataSeriesCache.size() > 1000) {
            dataSeriesCache.clear();
        }
        dataSeriesCache.put(key, new CachedSubjects(now, pts));
        return pts;
    }

    private record CachedSubjects(long at, Map<String, List<double[]>> points) { }

    private final Map<String, CachedSubjects> dataSeriesCache = new ConcurrentHashMap<>();

    static final int MAX_CHARTS = 40;

    private record CachedSeries(long at, List<double[]> points) { }

    private final Map<String, CachedSeries> seriesCache = new ConcurrentHashMap<>();

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, Object>> badRequest(IllegalArgumentException e) {
        return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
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

    /** One page of events (10, 50 or 100 rows), newest first, with the total that match. */
    @GetMapping("/events/page")
    public ObsStore.EventPage eventPage(@RequestParam(required = false) String q,
                                        @RequestParam(required = false) String instance,
                                        @RequestParam(required = false) String level,
                                        @RequestParam(defaultValue = "24") int hours,
                                        @RequestParam(defaultValue = "false") boolean includeIgnored,
                                        @RequestParam(defaultValue = "1") int page,
                                        @RequestParam(defaultValue = "50") int size) {
        return store.pageEvents(q, instance, level, hours, includeIgnored, page, size);
    }

    public record EventDelete(List<Long> ids, Boolean similar, Boolean matching, String q, String instance, String level,
                              Integer hours, Boolean includeIgnored, Boolean dryRun) { }

    /**
     * Deletes events (administrators): the selected ones, the selected ones and all similar events, or all events
     * that match the search. dryRun=true only counts, for the confirmation.
     */
    @PostMapping("/admin/events/delete")
    public Map<String, Object> deleteEvents(@RequestBody EventDelete d) {
        boolean dry = Boolean.TRUE.equals(d.dryRun());
        long n = Boolean.TRUE.equals(d.matching())
                ? store.deleteMatchingEvents(d.q(), d.instance(), d.level(), d.hours() == null ? 24 : d.hours(), Boolean.TRUE.equals(d.includeIgnored()), dry)
                : store.deleteEvents(d.ids(), Boolean.TRUE.equals(d.similar()), dry);
        return Map.of(dry ? "count" : "deleted", n);
    }

    // ---------------------------------------------------------------- the signed-in user's Overview layout
    static final String LAYOUT = "overview-layout";
    static final int MAX_LAYOUT = 64 * 1024;
    static final String THEME = "theme";
    /** The themes a person may choose: System follows the computer (the default), Light, Dark. */
    static final List<String> THEMES = List.of("system", "light", "dark");

    /** The saved layout of the signed-in user ({} when none: the default layout). */
    @GetMapping(value = "/me/layout", produces = "application/json")
    public String layout(Authentication auth) {
        String v = auth == null ? null : store.pref(auth.getName(), LAYOUT);
        return v == null || v.isBlank() ? "{}" : v;
    }

    /** Saves the layout for the signed-in user (viewers too: it only changes their own screen). */
    @PutMapping(value = "/me/layout", consumes = "application/json")
    public Map<String, Object> saveLayout(@RequestBody String json, Authentication auth) {
        if (auth == null) {
            throw new IllegalArgumentException("Sign in first.");
        }
        if (json == null || json.length() > MAX_LAYOUT || !json.trim().startsWith("{")) {
            throw new IllegalArgumentException("The layout must be a JSON object under 64 KB.");
        }
        try {
            mapper.readTree(json);
        } catch (Exception e) {
            throw new IllegalArgumentException("The layout is not valid JSON.");
        }
        store.savePref(auth.getName(), LAYOUT, json.trim());
        return Map.of("saved", true);
    }

    /** Back to the standard layout. */
    @DeleteMapping("/me/layout")
    public Map<String, Object> resetLayout(Authentication auth) {
        if (auth != null) {
            store.deletePref(auth.getName(), LAYOUT);
        }
        return Map.of("reset", true);
    }

    /*
     * Asking the AI is a POST: it sends text to the AI provider and spends the daily token budget, so it must not be
     * triggered by a link or an image on another site (POST is checked by SameOriginFilter). Viewers may ask.
     */
    @PostMapping("/ai/summary")
    public Map<String, Object> aiSummary(@RequestParam(required = false) String instance) {
        return summary.summarize(instance);
    }

    @PostMapping("/ai/explain/{alertId}")
    public Map<String, Object> explain(@PathVariable String alertId) {
        return summary.explain(alertId);
    }

    /** A tip of an environment's details explained by the AI (SummaryService.TIPS); viewers may ask, like the summary. */
    @PostMapping("/ai/explain/tip/{tip}")
    public Map<String, Object> explainTip(@PathVariable String tip, @RequestParam String instance) {
        return summary.explainTip(tip, instance);
    }

    @GetMapping("/me")
    public Map<String, Object> me(Authentication auth, HttpServletRequest req) {
        List<String> roles = auth.getAuthorities().stream().map(GrantedAuthority::getAuthority).toList();
        ObsConfig.Sso saved = config.get().getSecurity().getSso();
        Map<String, Object> out = new LinkedHashMap<>();
        Set<Role> held = Role.of(auth);
        out.put("user", auth.getName());
        out.put("admin", held.contains(Role.ADMIN));
        out.put("operator", held.contains(Role.OPERATOR));
        out.put("roles", roles);
        // what the screen shows and lets this person change, per area (the server enforces the same: AreaFilter)
        out.put("areas", permissions.areas(held));
        out.put("control", config.get().getControl().isEnabled() && held.contains(Role.OPERATOR));
        // a named user (their own password, changed in the screen), and whether an administrator chose it
        Optional<LocalUser> named = users.find(auth.getName());
        // the top bar shows the full name when one is set, and the user name with the roles on hover
        out.put("fullName", named.map(LocalUser::fullName).orElse(null));
        boolean withPassword = !(auth instanceof SsoRoles.SsoAuthentication);
        boolean builtInAccount = withPassword && named.isEmpty() && builtIn.find(auth.getName()).isPresent();
        out.put("localUser", withPassword && (builtInAccount || named.isPresent() && !PasswordRules.SSO.equals(users.policy())));
        String rules = builtInAccount && PasswordRules.SSO.equals(users.policy()) ? PasswordRules.LITE : users.policy();
        out.put("passwordRule", PasswordRules.describe(rules));
        out.put("passwordPolicy", rules);
        // only a named user whose password an administrator chose: a change of the rules never forces a new password
        out.put("mustChangePassword", withPassword && named.isPresent() && named.get().mustChangePassword());
        boolean ssoOn = sso.active(saved);
        out.put("sso", ssoOn ? saved.effectiveType() : null);
        out.put("signOut", canSignOut(req));
        // My notifications is part of the advanced notification settings
        out.put("notifyMode", config.get().getNotify().advanced() ? ObsConfig.Notify.ADVANCED : ObsConfig.Notify.STANDARD);
        String theme = store.pref(auth.getName(), THEME);
        out.put("theme", theme != null && THEMES.contains(theme) ? theme : "system");
        return out;
    }

    /** Saves the theme of the signed-in person (every role: it only changes their own screen). */
    @PutMapping(value = "/me/theme", consumes = "application/json")
    public Map<String, Object> saveTheme(@RequestBody Map<String, Object> body, Authentication auth) {
        if (auth == null) {
            throw new IllegalArgumentException("Sign in first.");
        }
        Object theme = body == null ? null : body.get("theme");
        if (!(theme instanceof String t) || !THEMES.contains(t)) {
            throw new IllegalArgumentException("Choose the theme system, light or dark.");
        }
        store.savePref(auth.getName(), THEME, t);
        return Map.of("theme", t);
    }

    /**
     * Whether Sign out can end this sign-in: yes for a session (the sign-in page, single sign-on), no for HTTP basic,
     * whose password the browser sends again with every request until it is closed.
     */
    static boolean canSignOut(HttpServletRequest req) {
        String h = req.getHeader("Authorization");
        return h == null || !h.regionMatches(true, 0, "Basic ", 0, 6);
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
    public ResponseEntity<Map<String, Object>> collectNow() {
        if (!collector.runManualCycle()) {
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).body(Map.of("error", "A check is already running; try again in a moment."));
        }
        return ResponseEntity.ok(Map.of("lastCycle", collector.lastCycle()));
    }

    @PostMapping("/notify/test")
    public ResponseEntity<Map<String, Object>> testNotify() {
        return ResponseEntity.status(HttpStatus.OK).body(Map.of("results", notifier.test()));
    }

    private static String or(String v, String def) {
        return v == null || v.isBlank() ? def : v;
    }
}
