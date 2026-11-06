package com.onebx.observability.api;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.onebx.observability.alert.IgnoreRuleService;
import com.onebx.observability.collect.LogTailer;
import com.onebx.observability.collect.Probes;
import com.onebx.observability.collect.Snapshot;
import com.onebx.observability.config.ConfigService;
import com.onebx.observability.config.ConfigValidator;
import com.onebx.observability.config.ObsConfig;
import com.onebx.observability.config.SecretResolver;
import com.onebx.observability.store.ObsStore;
import org.springframework.boot.convert.DurationStyle;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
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

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Configuration screens: environments (3-step wizard), table checks,
 * known-issue rules, AI proposals and the raw properties file.
 * Every change is written to ebx-data-observability.properties.
 */
@RestController
@RequestMapping("/api/v1")
public class ConfigController {

    public record InstanceForm(String id, String environment, String baseUrl, String user, String password, String logs,
                               String logDir, String ebxProperties, Boolean enabled, String databaseSource,
                               String databaseUrl, String databaseUser, String databasePassword) {

        ObsConfig.Instance toInstance() {
            ObsConfig.Instance in = new ObsConfig.Instance();
            in.setId(trim(id));
            in.setEnvironment(trim(environment) == null ? "custom" : trim(environment).toLowerCase());
            in.setBaseUrl(trim(baseUrl));
            in.setUser(trim(user));
            in.setPassword(trim(password));
            in.setLogs(trim(logDir) != null ? "shared-folder" : (trim(logs) == null ? "none" : trim(logs)));
            in.setLogDir(trim(logDir));
            in.setEbxProperties(trim(ebxProperties));
            in.setEnabled(enabled == null || enabled);
            ObsConfig.Database db = new ObsConfig.Database();
            db.setSource(trim(databaseSource) == null ? "auto" : trim(databaseSource));
            db.setUrl(trim(databaseUrl));
            db.setUser(trim(databaseUser));
            db.setPassword(trim(databasePassword));
            in.setDatabase(db);
            return in;
        }
    }

    public record CheckForm(String instances, String dataspace, String dataset, String table, String freshness,
                            Double volumeDeviation, Long minRows, Long maxRows, String dateField) {

        ObsConfig.Check toCheck() {
            ObsConfig.Check c = new ObsConfig.Check();
            c.setInstances(trim(instances) == null ? "*" : trim(instances));
            c.setDataspace(trim(dataspace));
            c.setDataset(trim(dataset));
            String t = trim(table);
            c.setTable(t == null ? null : (t.startsWith("/") ? t : "/root/" + t));
            c.setFreshness(trim(freshness) == null ? null : DurationStyle.detectAndParse(trim(freshness)));
            c.setVolumeDeviation(volumeDeviation);
            c.setMinRows(minRows);
            c.setMaxRows(maxRows);
            c.setDateField(trim(dateField));
            return c;
        }
    }

    public record IgnoreForm(String scope, String text, String type, String source, String action, String owner,
                             String reason, String expires) {

        ObsConfig.IgnoreRule toRule() {
            ObsConfig.IgnoreRule r = new ObsConfig.IgnoreRule();
            r.setScope(trim(scope) == null ? "*" : trim(scope));
            r.getMatch().setText(text == null ? null : text.trim());
            r.getMatch().setType(trim(type) == null ? "contains" : trim(type));
            r.setSource(trim(source));
            r.setAction(trim(action) == null ? "ignore" : trim(action));
            r.setOwner(trim(owner));
            r.setReason(trim(reason));
            r.setExpires(trim(expires));
            return r;
        }
    }

    private final ConfigService config;
    private final ConfigValidator validator;
    private final IgnoreRuleService ignore;
    private final Probes probes;
    private final LogTailer logs;
    private final ObsStore store;
    private final ObjectMapper mapper;

    public ConfigController(ConfigService config, ConfigValidator validator, IgnoreRuleService ignore, Probes probes,
                            LogTailer logs, ObsStore store, ObjectMapper mapper) {
        this.config = config;
        this.validator = validator;
        this.ignore = ignore;
        this.probes = probes;
        this.logs = logs;
        this.store = store;
        this.mapper = mapper;
    }

    // ---------------------------------------------------------------- overview
    @GetMapping("/config")
    public Map<String, Object> overview() {
        ObsConfig c = config.get();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("file", config.file().toString());
        out.put("store", store.file().toString());
        out.put("edition", c.getEdition());
        out.put("interval", ConfigServiceDurations.text(c.getInterval()));
        List<Map<String, Object>> instances = new ArrayList<>();
        for (ObsConfig.Instance in : c.getInstances()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", in.getId());
            m.put("environment", in.getEnvironment());
            m.put("baseUrl", in.getBaseUrl());
            m.put("user", in.getUser());
            m.put("password", SecretResolver.describe(in.getPassword()));
            m.put("logs", in.getLogs());
            m.put("logDir", in.getLogDir());
            m.put("ebxProperties", in.getEbxProperties());
            m.put("enabled", in.isEnabled());
            m.put("databaseSource", in.getDatabase() == null ? "auto" : in.getDatabase().getSource());
            m.put("databaseUrl", in.getDatabase() == null ? null : in.getDatabase().getUrl());
            instances.add(m);
        }
        out.put("instances", instances);
        List<Map<String, Object>> checks = new ArrayList<>();
        for (int i = 0; i < c.getChecks().size(); i++) {
            ObsConfig.Check ch = c.getChecks().get(i);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("index", i);
            m.put("instances", ch.getInstances());
            m.put("dataspace", ch.getDataspace());
            m.put("dataset", ch.getDataset());
            m.put("table", ch.getTable());
            m.put("freshness", ConfigServiceDurations.text(ch.getFreshness()));
            m.put("volumeDeviation", ch.getVolumeDeviation());
            m.put("minRows", ch.getMinRows());
            m.put("maxRows", ch.getMaxRows());
            m.put("dateField", ch.getDateField());
            checks.add(m);
        }
        out.put("checks", checks);
        Map<String, Object> ai = new LinkedHashMap<>();
        ai.put("mcpEnabled", c.getAi().getMcp().isEnabled());
        ai.put("mcpPath", c.getAi().getMcp().getPath());
        ai.put("mcpClients", c.getAi().getMcp().getTokens().stream().map(ObsConfig.McpToken::getClient).toList());
        ai.put("writeTools", c.getAi().getMcp().isWriteTools());
        ai.put("provider", c.getAi().getLlm().getProvider());
        ai.put("model", c.getAi().getLlm().getModel());
        out.put("ai", ai);
        Map<String, Object> alerts = new LinkedHashMap<>();
        alerts.put("criticalEmail", c.getAlerts().getCritical().getEmail());
        alerts.put("warningEmail", c.getAlerts().getWarning().getEmail());
        alerts.put("webhook", SecretResolver.describe(c.getAlerts().getWebhook().getUrl()));
        alerts.put("smtpHost", c.getMail().getHost());
        Map<String, Object> envs = new LinkedHashMap<>();
        c.getEnvironments().forEach((k, v) -> envs.put(k, v.getAlerts()));
        alerts.put("environments", envs);
        out.put("alerts", alerts);
        out.put("metrics", Map.of("prometheus", c.getMetrics().getPrometheus().isEnabled(), "otlp", c.getMetrics().getOtlp().isEnabled()));
        out.put("warnings", validator.validate(c, config.loadError()));
        return out;
    }

    @GetMapping("/config/warnings")
    public List<ConfigValidator.Warning> warnings() {
        return validator.validate(config.get(), config.loadError());
    }

    // ---------------------------------------------------------------- environments
    @PostMapping("/config/instances/test")
    public Map<String, Object> testInstance(@RequestBody InstanceForm form) {
        ObsConfig.Instance in = form.toInstance();
        ObsConfig.Instance existing = config.get().findInstance(in.getId());
        if (blank(in.getPassword()) && existing != null) {
            in.setPassword(existing.getPassword());
        }
        Map<String, Object> out = new LinkedHashMap<>();
        if (blank(in.getBaseUrl())) {
            out.put("health", new Snapshot.Health("UNREACHABLE", 0, 0, "No URL"));
            return out;
        }
        Snapshot.Health h = probes.health(in);
        out.put("health", h);
        out.put("workflow", "UP".equals(h.status()) ? probes.workflow(in) : null);
        out.put("scheduler", "UP".equals(h.status()) ? probes.scheduler(in) : null);
        out.put("database", probes.database(in));
        out.put("logs", in.getLogDir() == null ? "not configured" : (logs.enabled(in) ? "folder found" : "folder not found: " + in.getLogDir()));
        return out;
    }

    @PostMapping("/config/instances")
    public Map<String, Object> saveInstance(@RequestBody InstanceForm form) throws IOException {
        ObsConfig.Instance in = form.toInstance();
        if (blank(in.getId()) || !in.getId().matches("[A-Za-z0-9_-]{1,40}")) {
            throw new IllegalArgumentException("Id is required: letters, digits, - or _ (for example prod or uat-eu).");
        }
        if (blank(in.getBaseUrl()) || !in.getBaseUrl().matches("(?i)https?://.+")) {
            throw new IllegalArgumentException("EBX URL must start with http:// or https://");
        }
        List<ObsConfig.Instance> list = new ArrayList<>(config.get().getInstances());
        ObsConfig.Instance existing = config.get().findInstance(in.getId());
        if (blank(in.getPassword()) && existing != null) {
            in.setPassword(existing.getPassword());
        }
        if (blank(in.getDatabase().getPassword()) && existing != null && existing.getDatabase() != null) {
            in.getDatabase().setPassword(existing.getDatabase().getPassword());
        }
        requireReference("EBX password", in.getPassword());
        requireReference("Database password", in.getDatabase().getPassword());
        if (existing != null) {
            in.setTimeout(existing.getTimeout());
            in.setSlowThreshold(existing.getSlowThreshold());
            in.setTimezone(existing.getTimezone());
            in.setSchedulerPath(existing.getSchedulerPath());
            list.set(list.indexOf(existing), in);
        } else {
            list.add(in);
        }
        config.saveInstances(list);
        return Map.of("saved", in.getId(), "warnings", warnings());
    }

    @DeleteMapping("/config/instances/{id}")
    public Map<String, Object> deleteInstance(@PathVariable String id) throws IOException {
        List<ObsConfig.Instance> list = new ArrayList<>(config.get().getInstances());
        boolean removed = list.removeIf(i -> id.equalsIgnoreCase(i.getId()));
        if (removed) {
            config.saveInstances(list);
        }
        return Map.of("removed", removed);
    }

    // ---------------------------------------------------------------- table checks
    @PostMapping("/config/checks")
    public Map<String, Object> addCheck(@RequestBody CheckForm form, @RequestParam(required = false) Integer index) throws IOException {
        ObsConfig.Check c = form.toCheck();
        if (blank(c.getDataspace()) || blank(c.getDataset()) || blank(c.getTable())) {
            throw new IllegalArgumentException("Dataspace, dataset and table are required.");
        }
        List<ObsConfig.Check> list = new ArrayList<>(config.get().getChecks());
        if (index != null && index >= 0 && index < list.size()) {
            list.set(index, c);
        } else {
            list.add(c);
        }
        config.saveChecks(list);
        return Map.of("saved", c.subject(), "warnings", warnings());
    }

    @DeleteMapping("/config/checks/{index}")
    public Map<String, Object> deleteCheck(@PathVariable int index) throws IOException {
        List<ObsConfig.Check> list = new ArrayList<>(config.get().getChecks());
        if (index < 0 || index >= list.size()) {
            return Map.of("removed", false);
        }
        list.remove(index);
        config.saveChecks(list);
        return Map.of("removed", true);
    }

    // ---------------------------------------------------------------- known issues
    @GetMapping("/ignore-rules")
    public Map<String, Object> ignoreRules(@RequestParam(required = false) String q) {
        return Map.of("rules", ignore.list(q), "absorbed24h", store.ignoredCounts(24));
    }

    @PostMapping("/ignore-rules/check")
    public Map<String, Object> checkRule(@RequestBody IgnoreForm form) {
        return Map.of("problems", ignore.check(form.toRule()));
    }

    @PostMapping("/ignore-rules/test")
    public Map<String, Object> testRule(@RequestBody Map<String, String> body) {
        IgnoreRuleService.Match m = ignore.match(body.get("instance"), body.get("environment"), body.get("source"),
                body.get("category"), body.getOrDefault("text", ""));
        return m == null ? Map.of("matched", false) : Map.of("matched", true, "rule", m.ruleId(), "action", m.action());
    }

    @PostMapping("/ignore-rules")
    public Map<String, Object> addRule(@RequestBody IgnoreForm form, Authentication auth) throws IOException {
        ObsConfig.IgnoreRule r = form.toRule();
        if (blank(r.getOwner())) {
            r.setOwner(auth.getName());
        }
        return Map.of("id", ignore.add(r));
    }

    @DeleteMapping("/ignore-rules/{id}")
    public Map<String, Object> removeRule(@PathVariable String id) throws IOException {
        return Map.of("removed", ignore.remove(id));
    }

    // ---------------------------------------------------------------- AI proposals
    @GetMapping("/proposals")
    public List<Map<String, Object>> proposals(@RequestParam(required = false, defaultValue = "PENDING") String status) {
        return store.proposals("ALL".equalsIgnoreCase(status) ? null : status.toUpperCase());
    }

    @PostMapping("/proposals/{id}/approve")
    public Map<String, Object> approve(@PathVariable String id, Authentication auth) throws IOException {
        String payload = store.proposalPayload(id);
        if (payload == null) {
            throw new IllegalArgumentException("No pending proposal " + id);
        }
        ObsConfig.IgnoreRule r = mapper.readValue(payload, ObsConfig.IgnoreRule.class);
        r.setOwner(auth.getName() + " (approved " + r.getOwner() + ")");
        String ruleId = ignore.add(r);
        store.decideProposal(id, "APPROVED", auth.getName());
        return Map.of("approved", id, "rule", ruleId);
    }

    @PostMapping("/proposals/{id}/reject")
    public Map<String, Object> reject(@PathVariable String id, Authentication auth) {
        store.decideProposal(id, "REJECTED", auth.getName());
        return Map.of("rejected", id);
    }

    // ---------------------------------------------------------------- raw file (admin)
    @GetMapping("/admin/config-file")
    public Map<String, Object> rawFile() throws IOException {
        return Map.of("file", config.file().toString(), "text", config.readRaw());
    }

    @PutMapping("/admin/config-file")
    public Map<String, Object> writeRawFile(@RequestBody Map<String, String> body) throws IOException {
        String text = body.get("text");
        if (text == null) {
            throw new IllegalArgumentException("text is required");
        }
        ObsConfig candidate = ConfigService.bind(text);
        List<ConfigValidator.Warning> problems = validator.validate(candidate, null);
        boolean hasErrors = problems.stream().anyMatch(w -> w.level() == ConfigValidator.Level.ERROR);
        if (hasErrors && !"true".equalsIgnoreCase(body.get("force"))) {
            return Map.of("saved", false, "warnings", problems);
        }
        config.writeRaw(text);
        return Map.of("saved", true, "warnings", warnings());
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, Object>> badRequest(IllegalArgumentException e) {
        return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
    }

    @ExceptionHandler(IOException.class)
    public ResponseEntity<Map<String, Object>> ioError(IOException e) {
        return ResponseEntity.internalServerError().body(Map.of("error", "Could not write the configuration file: " + e.getMessage()));
    }

    private static void requireReference(String what, String value) {
        if (!blank(value) && !SecretResolver.isReference(value)) {
            throw new IllegalArgumentException(what + " must be a reference (env:NAME, vault:path or file:/path), never the secret itself.");
        }
    }

    static String trim(String s) {
        if (s == null) {
            return null;
        }
        String t = s.trim();
        return t.isEmpty() ? null : t;
    }

    static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    /** Formats durations the way the properties file writes them. */
    static final class ConfigServiceDurations {
        private ConfigServiceDurations() { }

        static String text(Duration d) {
            if (d == null) {
                return null;
            }
            long s = d.getSeconds();
            if (s % 86400 == 0) {
                return (s / 86400) + "d";
            }
            if (s % 3600 == 0) {
                return (s / 3600) + "h";
            }
            if (s % 60 == 0) {
                return (s / 60) + "m";
            }
            return s + "s";
        }
    }
}
