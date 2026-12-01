package com.on.ebx.observability.api;

import tools.jackson.databind.ObjectMapper;
import com.on.ebx.observability.alert.IgnoreRuleService;
import com.on.ebx.observability.collect.AppServer;
import com.on.ebx.observability.collect.JmxProbe;
import com.on.ebx.observability.collect.LocalJvmLocator;
import com.on.ebx.observability.collect.LogTailer;
import com.on.ebx.observability.collect.Probes;
import com.on.ebx.observability.collect.Snapshot;
import com.on.ebx.observability.config.ConfigService;
import com.on.ebx.observability.config.ConfigValidator;
import com.on.ebx.observability.config.InstanceIds;
import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.config.SecretCipher;
import com.on.ebx.observability.config.SecretResolver;
import com.on.ebx.observability.ebx.EbxCatalog;
import com.on.ebx.observability.failover.FailoverService;
import com.on.ebx.observability.failover.FailoverPlan;
import com.on.ebx.observability.failover.StandbyClient;
import com.on.ebx.observability.full.FullEdition;
import java.nio.file.Files;
import java.nio.file.Path;
import com.on.ebx.observability.store.ObsStore;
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
                               String logDir, String ebxProperties, Boolean enabled, Boolean databaseEnabled, String databaseSource,
                               String databaseUrl, String databaseUser, String databasePassword,
                               @com.fasterxml.jackson.annotation.JsonAlias("tomcatLogDir") String serverLogDir,
                               Boolean jmxEnabled, Boolean jmxLocal, String jmxLocalMatch, Integer jmxLocalHttpPort, String jmxUrl, String jmxHost,
                               Integer jmxPort, String jmxUser, String jmxPassword, String label, String serverType, String jmxClientJar,
                               String tlsCertificate) {

        /** The same form with the id and name the service settled on. */
        public InstanceForm withIdAndLabel(String newId, String newLabel) {
            return new InstanceForm(newId, environment, baseUrl, user, password, logs, logDir, ebxProperties, enabled, databaseEnabled,
                    databaseSource, databaseUrl, databaseUser, databasePassword, serverLogDir, jmxEnabled, jmxLocal, jmxLocalMatch,
                    jmxLocalHttpPort, jmxUrl, jmxHost, jmxPort, jmxUser, jmxPassword, newLabel, serverType, jmxClientJar, tlsCertificate);
        }

        public ObsConfig.Instance toInstance() {
            ObsConfig.Instance in = new ObsConfig.Instance();
            in.setId(trim(id));
            in.setLabel(trim(label));
            in.setEnvironment(trim(environment) == null ? "custom" : trim(environment).toLowerCase());
            in.setBaseUrl(trim(baseUrl));
            String fp = trim(tlsCertificate) == null ? null : com.on.ebx.observability.ebx.EbxTls.normalise(tlsCertificate);
            if (trim(tlsCertificate) != null && fp == null) {
                throw new IllegalArgumentException("The trusted certificate must be a SHA-256 fingerprint (64 hexadecimal digits).");
            }
            // only an https:// address has a certificate
            in.setTlsCertificate(in.getBaseUrl() != null && in.getBaseUrl().toLowerCase(java.util.Locale.ROOT).startsWith("https:") ? fp : null);
            in.setUser(trim(user));
            in.setPassword(trim(password));
            in.setLogs(trim(logDir) != null ? "shared-folder" : (trim(logs) == null ? "none" : trim(logs)));
            in.setLogDir(trim(logDir));
            in.setEbxProperties(trim(ebxProperties));
            in.setEnabled(enabled == null || enabled);
            ObsConfig.Database db = new ObsConfig.Database();
            db.setEnabled(databaseEnabled == null || databaseEnabled);
            db.setSource(trim(databaseSource) == null ? "auto" : trim(databaseSource));
            db.setUrl(trim(databaseUrl));
            db.setUser(trim(databaseUser));
            db.setPassword(trim(databasePassword));
            in.setDatabase(db);
            in.getServer().setLogDir(trim(serverLogDir));
            in.getServer().setType(trim(serverType) == null ? "auto" : trim(serverType));
            ObsConfig.Jmx j = in.getJmx();
            j.setEnabled(Boolean.TRUE.equals(jmxEnabled));
            j.setLocal(Boolean.TRUE.equals(jmxLocal));
            j.setLocalMatch(trim(jmxLocalMatch));
            j.setLocalHttpPort(jmxLocalHttpPort);
            j.setUrl(trim(jmxUrl));
            j.setHost(trim(jmxHost));
            j.setPort(jmxPort);
            j.setUser(trim(jmxUser));
            j.setPassword(trim(jmxPassword));
            j.setClientJar(trim(jmxClientJar));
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
    private final JmxProbe jmx;
    private final LocalJvmLocator locator;
    private final FullEdition full;
    private final EbxCatalog catalog;
    private final FailoverService failover;
    private final SecretResolver secrets;
    private final com.on.ebx.observability.web.WebServerConfig web;

    public ConfigController(ConfigService config, ConfigValidator validator, IgnoreRuleService ignore, Probes probes,
                            LogTailer logs, ObsStore store, ObjectMapper mapper, JmxProbe jmx, FullEdition full,
                            LocalJvmLocator locator, EbxCatalog catalog, FailoverService failover, SecretResolver secrets,
                            com.on.ebx.observability.web.WebServerConfig web) {
        this.secrets = secrets;
        this.web = web;
        this.catalog = catalog;
        this.failover = failover;
        this.locator = locator;
        this.jmx = jmx;
        this.full = full;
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
        out.put("dataInterval", ConfigServiceDurations.text(c.getDataInterval()));
        out.put("appName", c.appName());
        out.put("sso", ssoView(c.getSecurity().getSso()));
        Map<String, Object> th = new LinkedHashMap<>();
        th.put("slowCheck", ConfigServiceDurations.text(c.getThresholds().getSlowCheck()));
        th.put("dbSlow", c.getThresholds().getDbSlow() == null ? null : c.getThresholds().getDbSlow().toMillis() + "ms");
        th.put("heapWarningPercent", c.getThresholds().getHeapWarningPercent());
        th.put("heapCriticalPercent", c.getThresholds().getHeapCriticalPercent());
        th.put("gcTimePercent", c.getThresholds().getGcTimePercent());
        th.put("tomcatThreadsPercent", c.getThresholds().getTomcatThreadsPercent());
        th.put("http5xxPercent", c.getThresholds().getHttp5xxPercent());
        th.put("logErrors", c.getThresholds().getLogErrors());
        out.put("thresholds", th);
        ObsConfig.Failover fo = c.getFailover();
        Map<String, Object> fm = new LinkedHashMap<>();
        fm.put("automatic", c.getInstances().stream().filter(i -> {
            FailoverPlan p = FailoverPlan.of(c, i.getId());
            return p != null && p.automatic();
        }).count());
        fm.put("afterFailures", fo.getAfterFailures());
        fm.put("cooldown", ConfigServiceDurations.text(fo.getCooldown()));
        fm.put("activationTimeout", ConfigServiceDurations.text(fo.getActivationTimeout()));
        fm.put("legacy", fo.getInstance() != null && !fo.getInstance().isBlank());
        fm.put("state", failover.state());
        out.put("failover", fm);
        List<Map<String, Object>> instances = new ArrayList<>();
        for (ObsConfig.Instance in : c.getInstances()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", in.getId());
            m.put("label", in.displayName());
            m.put("standby", standbyView(c, in));
            m.put("environment", in.getEnvironment());
            m.put("baseUrl", in.getBaseUrl());
            m.put("tlsCertificate", in.getTlsCertificate());
            m.put("user", in.getUser());
            m.put("password", SecretResolver.describe(in.getPassword()));
            m.put("logs", in.getLogs());
            m.put("logDir", in.getLogDir());
            m.put("ebxProperties", in.getEbxProperties());
            m.put("enabled", in.isEnabled());
            m.put("databaseMonitored", ObsConfig.databaseMonitored(in));
            m.put("serverType", in.getServer() == null ? "auto" : in.getServer().effectiveType());
            m.put("serverLogDir", in.getServer() == null ? null : in.getServer().getLogDir());
            m.put("jmxClientJar", in.getJmx() == null ? null : in.getJmx().getClientJar());
            m.put("alertsOn", in.getAlerting().active(java.time.Instant.now()));
            m.put("alerting", in.getAlerting());
            m.put("jmxEnabled", in.getJmx() != null && in.getJmx().isEnabled());
            m.put("jmxLocal", in.getJmx() != null && in.getJmx().isLocal());
            m.put("jmxLocalMatch", in.getJmx() == null ? null : in.getJmx().getLocalMatch());
            m.put("jmxLocalHttpPort", in.getJmx() == null ? null : in.getJmx().getLocalHttpPort());
            m.put("jmxUrl", in.getJmx() == null ? null : in.getJmx().getUrl());
            m.put("jmxHost", in.getJmx() == null ? null : in.getJmx().getHost());
            m.put("jmxPort", in.getJmx() == null ? null : in.getJmx().getPort());
            m.put("jmxUser", in.getJmx() == null ? null : in.getJmx().getUser());
            m.put("jmxPassword", in.getJmx() == null ? null : SecretResolver.describe(in.getJmx().getPassword()));
            m.put("databaseSource", in.getDatabase() == null ? "auto" : in.getDatabase().getSource());
            m.put("databaseUrl", in.getDatabase() == null ? null : in.getDatabase().getUrl());
            m.put("databaseUser", in.getDatabase() == null ? null : in.getDatabase().getUser());
            m.put("databasePassword", in.getDatabase() == null ? null : SecretResolver.describe(in.getDatabase().getPassword()));
            List<Map<String, Object>> paths = new ArrayList<>();
            path(paths, "EBX log folder", in.getLogDir(), true);
            path(paths, "ebx.properties", in.getEbxProperties(), false);
            path(paths, "Application server log folder", in.getServer() == null ? null : in.getServer().getLogDir(), true);
            m.put("paths", paths);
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
        ObsConfig.Llm llm = c.getAi().getLlm();
        ai.put("endpoint", llm.getEndpoint());
        ai.put("apiKey", SecretResolver.describe(llm.getApiKey()));
        ai.put("apiVersion", llm.getApiVersion());
        ai.put("proxy", llm.getProxy());
        ai.put("timeout", ConfigServiceDurations.text(llm.getTimeout()));
        ai.put("maxTokens", llm.getMaxTokens());
        ai.put("headers", llm.getHeaders().keySet());
        ai.put("allowLogText", llm.isAllowLogText());
        ai.put("summaryEnabled", c.getAi().getSummary().isEnabled());
        ai.put("dailyTokenBudget", c.getAi().getSummary().getDailyTokenBudget());
        out.put("ai", ai);
        Map<String, Object> alerts = new LinkedHashMap<>();
        alerts.put("criticalEmail", c.getAlerts().getCritical().getEmail());
        alerts.put("warningEmail", c.getAlerts().getWarning().getEmail());
        alerts.put("webhook", SecretResolver.describe(c.getAlerts().getWebhook().getUrl()));
        alerts.put("smtpHost", c.getMail().getHost());
        alerts.put("smtpPort", c.getMail().getPort());
        alerts.put("smtpFrom", c.getMail().getFrom());
        alerts.put("smtpUser", c.getMail().getUser());
        alerts.put("smtpPassword", SecretResolver.describe(c.getMail().getPassword()));
        alerts.put("digest", ConfigServiceDurations.text(c.getAlerts().getWarning().getDigest()));
        List<Map<String, Object>> routing = new ArrayList<>();
        java.util.Set<String> labels = new java.util.LinkedHashSet<>();
        c.getInstances().forEach(i -> labels.add(i.getEnvironment() == null ? "custom" : i.getEnvironment().toLowerCase()));
        labels.addAll(c.getEnvironments().keySet());
        for (String label : labels) {
            ObsConfig.Channels ch = c.policyFor(label).getAlerts();
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("environment", label);
            r.put("instances", c.getInstances().stream().filter(i -> label.equalsIgnoreCase(i.getEnvironment())).map(ObsConfig.Instance::getId).toList());
            r.put("critical", ch.getCritical());
            r.put("warning", ch.getWarning());
            r.put("criticalEmail", ch.getCriticalEmail());
            r.put("warningEmail", ch.getWarningEmail());
            routing.add(r);
        }
        alerts.put("routing", routing);
        Map<String, Object> envs = new LinkedHashMap<>();
        c.getEnvironments().forEach((k, v) -> envs.put(k, v.getAlerts()));
        alerts.put("environments", envs);
        out.put("alerts", alerts);
        out.put("metrics", Map.of("prometheus", c.getMetrics().getPrometheus().isEnabled(), "otlp", c.getMetrics().getOtlp().isEnabled()));
        out.put("full", full.status(c));
        out.put("warnings", validator.validate(c, config.loadError()));
        return out;
    }

    /** Java processes on this machine (like VisualVM's Local node); EBX ones are flagged. */
    @GetMapping("/jmx/local")
    public List<LocalJvmLocator.LocalJvm> localJvms() {
        return locator.list();
    }

    /** Switches between the Lite and Full edition (obs.edition) in the properties file. */
    @PutMapping("/config/edition")
    public Map<String, Object> setEdition(@RequestBody Map<String, String> body) throws IOException {
        String e = body.getOrDefault("edition", "").trim().toLowerCase();
        if (!e.equals("lite") && !e.equals("full")) {
            throw new IllegalArgumentException("Edition must be lite or full.");
        }
        config.setValue("obs.edition", e);
        return Map.of("edition", e, "warnings", warnings());
    }

    private static void path(List<Map<String, Object>> out, String what, String value, boolean folder) {
        if (value == null || value.isBlank()) {
            return;
        }
        boolean ok;
        try {
            ok = folder ? Files.isDirectory(Path.of(value)) : Files.isReadable(Path.of(value));
        } catch (Exception e) {
            ok = false;
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("what", what);
        m.put("path", value);
        m.put("reachable", ok);
        out.add(m);
    }

    /** Keys the configuration screens may change directly. */
    private static final List<String> EDITABLE = List.of("obs.interval", "obs.data-interval", "obs.thresholds.", "obs.environments.",
            "obs.alerts.", "obs.mail.", "obs.ai.", "obs.failover.", "obs.full.", "obs.metrics.", "obs.store.", "obs.edition", "obs.secrets.", "obs.workers",
            "obs.server.", "obs.logging.", "obs.security.sso.", "obs.security.embed.");
    private static final List<String> SECRET_SUFFIXES = List.of("password", "api-key", "token", "routing-key", "-key", "-secret");

    /** Changes several settings at once (Configuration screens); validated before the file is written. */
    @PutMapping("/config/values")
    public Map<String, Object> setValues(@RequestBody Map<String, String> values) throws IOException {
        if (values == null || values.isEmpty()) {
            throw new IllegalArgumentException("Nothing to change.");
        }
        Map<String, String> clean = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : values.entrySet()) {
            String k = e.getKey() == null ? "" : e.getKey().trim();
            if (EDITABLE.stream().noneMatch(k::startsWith) || !k.matches("[a-z0-9.\\[\\]_-]+")) {
                throw new IllegalArgumentException("This setting cannot be changed here: " + k);
            }
            String v = e.getValue();
            if (k.equals("obs.security.sso.enabled") && "true".equalsIgnoreCase(v == null ? "" : v.trim())) {
                throw new IllegalArgumentException("Single sign-on is switched on with Switch on (Configuration > Sign-in), after a test sign-in.");
            }
            if (k.equals("obs.data-interval")) {
                v = dataInterval(v);
            }
            if (k.equals("obs.secrets.master-key")) {
                requireReference("The master key", v);
            } else if (k.equals("obs.secrets.mode")) {
                if (v == null || !(v.trim().equalsIgnoreCase("plain") || v.trim().equalsIgnoreCase("encrypted"))) {
                    throw new IllegalArgumentException("obs.secrets.mode must be plain or encrypted.");
                }
                v = v.trim().toLowerCase(java.util.Locale.ROOT);
                if (v.equals("encrypted") && secrets.masterKey(values.getOrDefault("obs.secrets.master-key", config.get().getSecrets().getMasterKey())) == null) {
                    throw new IllegalArgumentException("Encrypted mode needs a master key on this server first: create a key file, or set OBS_MASTER_KEY and restart.");
                }
            } else if (isSecretKey(k) && v != null && !v.isBlank()) {
                v = secrets.protect(v);
            }
            if (k.endsWith("-email") || k.endsWith(".email")) {
                for (String a : (v == null ? "" : v).split(",")) {
                    if (!a.isBlank() && !a.trim().matches("[^@\\s]+@[^@\\s]+\\.[^@\\s]+")) {
                        throw new IllegalArgumentException("'" + a.trim() + "' is not an email address.");
                    }
                }
            }
            clean.put(k, v);
        }
        String ssoBefore = com.on.ebx.observability.security.SsoState.fingerprint(config.get().getSecurity().getSso());
        try {
            config.setValues(clean);
            // new identity provider settings are not tested yet: single sign-on goes off until a test sign-in with them
            ObsConfig.Sso after = config.get().getSecurity().getSso();
            if (after.isEnabled() && !ssoBefore.equals(com.on.ebx.observability.security.SsoState.fingerprint(after))) {
                config.setValues(Map.of("obs.security.sso.enabled", "false"));
            }
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("Not saved: " + e.getMessage());
        }
        int encrypted = 0;
        if ("encrypted".equals(clean.get("obs.secrets.mode"))) {
            // switching to encrypted: the plain passwords already in the file are encrypted at once, so nothing stops working
            encrypted = config.encryptPlainSecrets(ConfigController::isSecretKey, secrets::encrypt);
        }
        return Map.of("saved", clean.keySet(), "encrypted", encrypted, "warnings", warnings());
    }

    // ---------------------------------------------------------------- data-health picker (Full)
    @GetMapping("/admin/catalog/{id}/dataspaces")
    public List<EbxCatalog.Node> catalogDataspaces(@PathVariable String id, @RequestParam(required = false) String parent) {
        notEbx5(id);
        return catalog.dataspaces(instance(id), parent);
    }

    @GetMapping("/admin/catalog/{id}/datasets")
    public List<EbxCatalog.Node> catalogDatasets(@PathVariable String id, @RequestParam String dataspace,
                                                 @RequestParam(required = false) String parent) {
        notEbx5(id);
        return catalog.datasets(instance(id), dataspace, parent);
    }

    @GetMapping("/admin/catalog/{id}/tables")
    public List<EbxCatalog.Table> catalogTables(@PathVariable String id, @RequestParam String dataspace, @RequestParam String dataset) {
        notEbx5(id);
        return catalog.tables(instance(id), dataspace, dataset);
    }

    /** Data health is not offered for EBX 5.9 and 5.10: the picker says why instead of failing on their REST answers. */
    private void notEbx5(String id) {
        if (probes.isEbx5(instance(id))) {
            throw new IllegalStateException(Probes.DATA_HEALTH_EBX5);
        }
    }

    private ObsConfig.Instance instance(String id) {
        ObsConfig.Instance in = config.get().findInstance(id);
        if (in == null) {
            throw new IllegalArgumentException("Unknown environment " + id);
        }
        return in;
    }

    public record BulkChecks(List<CheckForm> items, String mode) { }

    /** Adds (or replaces) several data-health checks at once; duplicates are skipped. */
    @PostMapping("/config/checks/bulk")
    public Map<String, Object> bulkChecks(@RequestBody BulkChecks body) throws IOException {
        List<ObsConfig.Check> list = "replace".equalsIgnoreCase(body.mode()) ? new ArrayList<>() : new ArrayList<>(config.get().getChecks());
        int added = 0;
        for (CheckForm f : body.items() == null ? List.<CheckForm>of() : body.items()) {
            ObsConfig.Check c = f.toCheck();
            if (blank(c.getDataspace()) || blank(c.getDataset()) || blank(c.getTable())) {
                continue;
            }
            boolean dup = list.stream().anyMatch(x -> x.subject().equalsIgnoreCase(c.subject())
                    && String.valueOf(x.getInstances()).equalsIgnoreCase(String.valueOf(c.getInstances())));
            if (!dup) {
                list.add(c);
                added++;
            }
        }
        config.saveChecks(list);
        return Map.of("added", added, "total", list.size(), "warnings", warnings());
    }

    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<Map<String, Object>> ebxError(IllegalStateException e) {
        return ResponseEntity.status(502).body(Map.of("error", e.getMessage()));
    }

    @GetMapping("/config/warnings")
    public List<ConfigValidator.Warning> warnings() {
        return validator.validateCached(config.get(), config.loadError());
    }

    // ---------------------------------------------------------------- single sign-on (Configuration > Sign-in)
    private static Map<String, Object> ssoView(ObsConfig.Sso s) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("type", s.effectiveType());
        m.put("running", com.on.ebx.observability.security.SecurityConfig.runningSso());
        m.put("label", s.getLabel());
        m.put("groupsAttribute", s.getGroupsAttribute());
        m.put("defaultGroupsAttribute", ObsConfig.Sso.DEFAULT_GROUP_ATTRIBUTES);
        m.put("adminGroups", s.getAdminGroups());
        m.put("viewerGroups", s.getViewerGroups());
        m.put("adminUsers", s.getAdminUsers());
        m.put("enabled", s.isEnabled());
        m.put("directAccess", s.effectiveDirectAccess());
        m.put("viewerUsers", s.getViewerUsers());
        ObsConfig.Oidc o = s.getOidc();
        Map<String, Object> om = new LinkedHashMap<>();
        om.put("issuerUri", o.getIssuerUri());
        om.put("clientId", o.getClientId());
        om.put("clientSecret", SecretResolver.describe(o.getClientSecret()));
        om.put("scopes", o.getScopes());
        om.put("usernameClaim", o.getUsernameClaim());
        m.put("oidc", om);
        ObsConfig.Saml2 sa = s.getSaml2();
        Map<String, Object> sm = new LinkedHashMap<>();
        sm.put("idpMetadataUri", sa.getIdpMetadataUri());
        sm.put("entityId", sa.getEntityId());
        sm.put("signingKeyFile", sa.getSigningKeyFile());
        sm.put("signingCertificateFile", sa.getSigningCertificateFile());
        m.put("saml2", sm);
        return m;
    }

    // ---------------------------------------------------------------- failover (one standby per environment)
    /** The standby of one environment as the Failover tab shows it (older obs.failover.* settings included). */
    private Map<String, Object> standbyView(ObsConfig c, ObsConfig.Instance in) {
        Map<String, Object> m = new LinkedHashMap<>();
        FailoverPlan plan = FailoverPlan.of(c, in.getId());
        m.put("mode", plan == null ? "none" : "activate");
        m.put("legacy", plan != null && plan.legacy());
        m.put("url", plan == null ? null : plan.address());
        m.put("trigger", plan != null && plan.automatic() ? "automatic" : "manual");
        m.put("databaseMonitored", ObsConfig.databaseMonitored(in));
        m.put("activationKey", SecretResolver.describe(plan == null ? null : plan.activationKey()));
        m.put("curl", plan == null ? null : StandbyClient.curlCommands(plan.address()));
        m.put("tlsCertificate", plan == null ? null : plan.tlsCertificate());
        m.put("state", failover.state(in.getId()));
        return m;
    }

    /** trigger: manual (default) or automatic */
    public record StandbyForm(String id, String mode, String url, String activationKey, String trigger) { }

    public record FailoverForm(Boolean enabled, String afterFailures, String cooldown, String activationTimeout,
                               List<StandbyForm> standbys) { }

    /**
     * Saves the whole Failover tab at once: the policy (obs.failover.*) and each environment's standby
     * (obs.instances[n].standby.*). Older single-environment settings are moved to their environment.
     */
    @PutMapping("/config/failover")
    public Map<String, Object> saveFailover(@RequestBody FailoverForm form) throws IOException {
        List<ObsConfig.Instance> list = new ArrayList<>(config.get().getInstances());
        if (form.standbys() != null) {
            for (StandbyForm sf : form.standbys()) {
                ObsConfig.Instance in = sf.id() == null ? null : config.get().findInstance(sf.id());
                if (in == null) {
                    throw new IllegalArgumentException("Unknown environment '" + sf.id() + "'.");
                }
                FailoverPlan before = FailoverPlan.of(config.get(), in.getId());
                String mode = sf.mode() == null ? "none" : sf.mode().trim().toLowerCase(java.util.Locale.ROOT);
                if (!ObsConfig.Standby.MODES.contains(mode)) {
                    throw new IllegalArgumentException("Standby of " + in.displayName() + ": choose none or activate.");
                }
                ObsConfig.Standby sb = new ObsConfig.Standby();
                sb.setMode(mode);
                if (mode.equals("activate")) {
                    String url = FailoverPlan.toAddress(sf.url());
                    if (url == null || !url.matches("(?i)https?://\\S+")) {
                        throw new IllegalArgumentException("Standby of " + in.displayName() + ": the activation URL must start with http:// or https://.");
                    }
                    sb.setUrl(url);
                    // the certificate setting of the standby stays while its address keeps the same host and port
                    if (before != null && !before.legacy() && before.tlsCertificate() != null && sameHostPort(before.address(), url)) {
                        sb.setTlsCertificate(before.tlsCertificate());
                    }
                    String key = sf.activationKey();
                    if (blank(key)) {
                        key = before != null ? before.activationKey() : null;   // empty box: keep the saved key
                    } else {
                        String problem = SecretResolver.isReference(key.trim()) || SecretResolver.isEncrypted(key) ? null
                                : StandbyClient.keyProblem(key.trim());
                        if (problem != null) {
                            throw new IllegalArgumentException("Standby of " + in.displayName() + ": " + problem);
                        }
                        key = secrets.protect(key.trim());
                    }
                    if (blank(key)) {
                        throw new IllegalArgumentException("Standby of " + in.displayName() + ": enter the activation key.");
                    }
                    sb.setActivationKey(key);
                    String trigger = sf.trigger() == null ? "manual" : sf.trigger().trim().toLowerCase(java.util.Locale.ROOT);
                    if (!ObsConfig.Standby.TRIGGERS.contains(trigger)) {
                        throw new IllegalArgumentException("Standby of " + in.displayName() + ": choose manual or automatic.");
                    }
                    sb.setTrigger(trigger);
                }
                ObsConfig.Instance copy = list.get(list.indexOf(in));
                copy.setStandby(sb);
            }
        }
        config.saveInstances(list);
        Map<String, String> values = new LinkedHashMap<>();
        // each environment now chooses manual or automatic: the old on/off switch for all of them is not used
        values.put("obs.failover.enabled", null);
        values.put("obs.failover.after-failures", form.afterFailures());
        values.put("obs.failover.cooldown", form.cooldown());
        values.put("obs.failover.activation-timeout", form.activationTimeout());
        // the older single-environment settings now live on the environment itself
        for (String k : List.of("instance", "standby", "method", "start-command", "working-dir", "standby-url", "activation-key", "require-database-up")) {   // older settings
            values.put("obs.failover." + k, null);
        }
        config.setValues(values);
        return Map.of("saved", true, "warnings", warnings());
    }

    private static boolean sameHostPort(String a, String b) {
        try {
            java.net.URI x = java.net.URI.create(a), y = java.net.URI.create(b);
            return x.getScheme().equalsIgnoreCase(y.getScheme()) && x.getHost().equalsIgnoreCase(y.getHost()) && x.getPort() == y.getPort();
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * The HTTPS certificate setting of an environment's standby, saved at once: {"fingerprint": "AB:CD:..."} trusts the
     * certificate it showed when tested, {"fingerprint": "any"} accepts any certificate (not checked), and an empty
     * value goes back to Java's own checks.
     */
    @PutMapping("/config/failover/certificate")
    public Map<String, Object> standbyCertificate(@RequestParam String id, @RequestBody Map<String, String> body) throws IOException {
        ObsConfig.Instance in = config.get().findInstance(id);
        if (in == null) {
            throw new IllegalArgumentException("Unknown environment '" + id + "'.");
        }
        FailoverPlan plan = FailoverPlan.of(config.get(), id);
        if (plan == null || plan.legacy()) {
            throw new IllegalArgumentException(plan == null ? "This environment has no standby: choose Remote activation, then Save."
                    : "The standby of " + in.displayName() + " uses the older obs.failover.* settings: click Save on this tab first.");
        }
        if (plan.address() == null || !plan.address().toLowerCase(java.util.Locale.ROOT).startsWith("https:")) {
            throw new IllegalArgumentException("Only a standby on an https:// address has a certificate.");
        }
        String raw = body == null ? null : body.get("fingerprint");
        String fp = blank(raw) ? null : com.on.ebx.observability.ebx.EbxTls.ANY.equalsIgnoreCase(raw.trim())
                ? com.on.ebx.observability.ebx.EbxTls.ANY : com.on.ebx.observability.ebx.EbxTls.normalise(raw);
        if (!blank(raw) && fp == null) {
            throw new IllegalArgumentException("The certificate must be a SHA-256 fingerprint (64 hexadecimal digits) or any.");
        }
        List<ObsConfig.Instance> list = new ArrayList<>(config.get().getInstances());
        list.get(list.indexOf(in)).getStandby().setTlsCertificate(fp);
        config.saveInstances(list);
        return Map.of("saved", true, "tlsCertificate", fp == null ? "" : fp);
    }

    /** Reads the standby's repository state (?repositoryInformationRequest) and checks the key; changes nothing. */
    @PostMapping("/config/failover/test")
    public Map<String, Object> testFailover(@RequestParam String id) {
        return failover.test(config.get(), id, secrets);
    }

    /** Sends the activation request to an environment's standby now. Its main EBX, if it runs, is shut down cleanly by EBX. */
    @PostMapping("/config/failover/activate")
    public Map<String, Object> activateStandby(@RequestParam String id, @RequestBody(required = false) Map<String, Object> body,
                                               java.security.Principal who) {
        if (body == null || !Boolean.TRUE.equals(body.get("confirm"))) {
            throw new IllegalArgumentException("Confirm the activation: the main EBX hands over the repository and stops.");
        }
        StandbyClient.Activation a = failover.activateNow(config.get(), id, who == null ? null : who.getName());
        if (!a.accepted()) {
            throw new IllegalArgumentException(a.message());
        }
        return Map.of("message", a.message(), "state", failover.state(id));
    }

    // ---------------------------------------------------------------- environments
    /**
     * The HTTPS certificate an EBX address shows (subject, issuer, expiry, SHA-256 fingerprint, trusted by Java or not),
     * so an administrator can choose to trust it for that environment. Only the TLS handshake is made.
     */
    @PostMapping("/admin/certificate")
    public Map<String, Object> certificate(@RequestBody Map<String, String> body) {
        String url = body == null ? null : body.get("url");
        if (blank(url)) {
            throw new IllegalArgumentException("Give the https:// address of EBX.");
        }
        return com.on.ebx.observability.ebx.EbxTls.peek(url, 8000);
    }

    @PostMapping("/config/instances/test")
    public Map<String, Object> testInstance(@RequestBody InstanceForm form) {
        ObsConfig.Instance in = form.toInstance();
        if (blank(in.getId())) {
            in.setId("test-" + InstanceIds.slug(in.getLabel()));   // not saved yet: a throwaway key for the probes
        }
        ObsConfig.Instance existing = config.get().findInstance(in.getId());
        if (blank(in.getPassword()) && existing != null) {
            in.setPassword(existing.getPassword());
        }
        if (blank(in.getJmx().getPassword()) && existing != null && existing.getJmx() != null) {
            in.getJmx().setPassword(existing.getJmx().getPassword());
        }
        protect(in);
        Map<String, Object> out = new LinkedHashMap<>();
        if (blank(in.getBaseUrl())) {
            out.put("health", new Snapshot.Health("UNREACHABLE", 0, 0, "No URL"));
            return out;
        }
        Snapshot.Health h = probes.health(in);
        out.put("health", h);
        boolean ebx5 = probes.isEbx5(in.getId());
        out.put("ebx5", ebx5);
        // the EBX user is needed by data health only; checked here once, never on a schedule
        out.put("signIn", "UP".equals(h.status()) && !ebx5 ? probes.signIn(in) : null);
        out.put("database", probes.database(in));
        out.put("logs", in.getLogDir() == null ? "not configured" : (logs.enabled(in) ? "folder found" : "folder not found: " + in.getLogDir()));
        String tl = in.getServer().getLogDir();
        out.put("serverLogs", tl == null ? "not configured" : (logs.serverLogsEnabled(in) ? "folder found" : "folder not found: " + tl));
        out.put("jmx", jmx.enabled(in) ? jmx.read(in) : null);
        AppServer server = jmx.server(in);
        out.put("serverType", server.id());
        out.put("serverName", server.label());
        return out;
    }

    @PostMapping("/config/instances")
    public Map<String, Object> saveInstance(@RequestBody InstanceForm form) throws IOException {
        ObsConfig.Instance in = form.toInstance();
        List<String> taken = config.get().getInstances().stream().map(ObsConfig.Instance::getId).toList();
        if (blank(in.getId())) {
            // a new environment: the id is made from the name and never changes afterwards
            String problem = InstanceIds.labelProblem(in.getLabel());
            if (problem != null) {
                throw new IllegalArgumentException(problem);
            }
            in.setId(InstanceIds.newId(in.getLabel(), taken));
        } else if (!InstanceIds.validId(in.getId())) {
            throw new IllegalArgumentException("Id: letters, digits, - or _ (for example prod or uat-eu).");
        }
        if (!blank(in.getLabel()) && InstanceIds.labelProblem(in.getLabel()) != null) {
            throw new IllegalArgumentException(InstanceIds.labelProblem(in.getLabel()));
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
        if (blank(in.getJmx().getPassword()) && existing != null && existing.getJmx() != null) {
            in.getJmx().setPassword(existing.getJmx().getPassword());
        }
        if (existing != null && existing.getServer() != null) {
            in.getServer().setAccessLog(existing.getServer().isAccessLog());
        }
        protect(in);
        if (existing != null) {
            in.setStandby(existing.getStandby());   // set on the Failover tab, not in this wizard
            in.setAlerting(existing.getAlerting());   // switched on and off on the environment, not in this wizard
            in.setTimeout(existing.getTimeout());
            in.setSlowThreshold(existing.getSlowThreshold());
            in.setTimezone(existing.getTimezone());
            list.set(list.indexOf(existing), in);
        } else {
            list.add(in);
        }
        config.saveInstances(list);
        return Map.of("saved", in.displayName(), "id", in.getId(), "warnings", warnings());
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

    /** Secret keys of the properties file (not the master key itself, not URLs). */
    public static boolean isSecretKey(String k) {
        if (k == null || k.startsWith("obs.secrets.")) {
            return false;
        }
        return SECRET_SUFFIXES.stream().anyMatch(k::endsWith) || k.startsWith("obs.ai.llm.headers.");
    }

    /** Typed passwords are saved as plain text or ENC(...), following obs.secrets.mode. */
    private void protect(ObsConfig.Instance in) {
        in.setPassword(secrets.protect(in.getPassword()));
        in.getJmx().setPassword(secrets.protect(in.getJmx().getPassword()));
        in.getDatabase().setPassword(secrets.protect(in.getDatabase().getPassword()));
    }

    // ---------------------------------------------------------------- storage: where everything is, and clean-up
    @GetMapping("/admin/storage")
    public Map<String, Object> storage() {
        ObsConfig c = config.get();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("home", c.homeDir().toString());
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("file", store.file().toString());
        data.put("bytes", store.sizeOnDisk());
        data.put("rows", store.counts());
        Long oldest = store.oldest();
        data.put("oldest", oldest == null ? null : java.time.Instant.ofEpochMilli(oldest).toString());
        data.put("retention", ConfigServiceDurations.text(c.getStore().getRetention()));
        data.put("rawRetention", ConfigServiceDurations.text(c.getStore().getRawRetention()));
        data.put("memoryLimit", c.getStore().getMemoryLimit());
        out.put("data", data);
        Map<String, Object> logs = new LinkedHashMap<>();
        logs.put("dir", c.logsDir().toString());
        long bytes = 0;
        int count = 0;
        if (java.nio.file.Files.isDirectory(c.logsDir())) {
            try (java.util.stream.Stream<java.nio.file.Path> st = java.nio.file.Files.list(c.logsDir())) {
                for (java.nio.file.Path p : st.filter(java.nio.file.Files::isRegularFile).toList()) {
                    count++;
                    bytes += java.nio.file.Files.size(p);
                }
            } catch (IOException e) {
                logs.put("error", e.getMessage());
            }
        }
        logs.put("files", count);
        logs.put("bytes", bytes);
        logs.put("keepDays", c.getLogging().getKeepDays());
        logs.put("maxTotalSize", c.getLogging().getMaxTotalSize());
        logs.put("level", c.getLogging().getLevel());
        out.put("logs", logs);
        out.put("secretsDir", c.secretsDir().toString());
        out.put("configFile", config.file().toString());
        return out;
    }

    /** Deletes old log files; the files the service is writing right now are kept. */
    @PostMapping("/admin/storage/clear-logs")
    public Map<String, Object> clearLogs() throws IOException {
        java.nio.file.Path dir = config.get().logsDir();
        java.util.Set<String> active = java.util.Set.of("ebx-data-observability.log", "console.log");
        int deleted = 0;
        long bytes = 0;
        if (java.nio.file.Files.isDirectory(dir)) {
            try (java.util.stream.Stream<java.nio.file.Path> st = java.nio.file.Files.list(dir)) {
                for (java.nio.file.Path p : st.filter(java.nio.file.Files::isRegularFile).toList()) {
                    if (active.contains(p.getFileName().toString())) {
                        continue;
                    }
                    try {
                        long size = java.nio.file.Files.size(p);
                        java.nio.file.Files.delete(p);
                        deleted++;
                        bytes += size;
                    } catch (IOException inUse) {
                        // still open (Windows): left for the next clean-up
                    }
                }
            }
        }
        return Map.of("deleted", deleted, "bytes", bytes);
    }

    /** Empties the monitoring history; settings, open alerts and known-issue rules are kept. */
    @PostMapping("/admin/storage/clear-history")
    public Map<String, Object> clearHistory() {
        return Map.of("rows", store.clearHistory());
    }

    // ---------------------------------------------------------------- web server ports (applied at start)
    @GetMapping("/admin/server")
    public Map<String, Object> server() {
        ObsConfig.Server srv = config.get().getServer();
        ObsConfig.Https https = srv.getHttps();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("port", config.filePort());   // the file's value: a --port given at start is in "overrides"
        out.put("address", srv.getAddress());
        out.put("httpEnabled", srv.getHttp().isEnabled());
        out.put("httpsEnabled", https.isEnabled());
        out.put("httpsPort", https.getPort());
        out.put("keyStore", https.getKeyStore());
        out.put("keyStoreType", https.getKeyStoreType());
        out.put("keyStorePassword", SecretResolver.describe(https.getKeyStorePassword()));
        out.put("keyAlias", https.getKeyAlias());
        out.put("redirectHttp", https.isRedirectHttp());
        out.put("keyStoreProblem", https.isEnabled() ? com.on.ebx.observability.web.WebServerConfig.checkKeyStore(https, secrets) : null);
        com.on.ebx.observability.web.WebServerConfig.Ports running = web.ports();
        out.put("runningHttp", running.http());
        out.put("runningHttps", running.https());
        out.put("runningProblem", running.problem());
        out.put("overrides", config.overrides());
        // other sites allowed to show the report in a frame (EBX): the list applies at once, cross-site at the next start
        ObsConfig.Embed embed = config.get().getSecurity().getEmbed();
        out.put("embedSites", embed.getAllowedSites());
        out.put("embedCrossSite", embed.isCrossSite());
        // the start scripts read the port and the data folder from this file, over the settings file
        out.put("startOptions", System.getProperty("obs.start-options"));
        return out;
    }

    // ---------------------------------------------------------------- passwords (plain or encrypted)
    @GetMapping("/admin/secrets")
    public Map<String, Object> secretsStatus() {
        ObsConfig c = config.get();
        String key = secrets.masterKey();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("mode", c.getSecrets().encrypted() ? "encrypted" : "plain");
        out.put("masterKey", SecretResolver.describe(c.getSecrets().getMasterKey()));
        out.put("keyAvailable", key != null);
        out.put("fingerprint", key == null ? null : SecretCipher.fingerprint(key));
        List<Map<String, Object>> rows = new ArrayList<>();
        ConfigValidator.secretValues(c).forEach((k, v) -> {
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("key", k);
            r.put("kind", SecretResolver.isReference(v.trim()) ? "reference" : SecretResolver.isEncrypted(v) ? "encrypted" : "plain");
            r.put("value", SecretResolver.describe(v));
            boolean ok = secrets.canResolve(v);
            r.put("resolves", ok);
            r.put("problem", ok ? null : secretProblem(v, c.getSecrets().encrypted(), key != null));
            r.put("removable", !k.equals("obs.security.admin.password"));
            rows.add(r);
        });
        out.put("secrets", rows);
        return out;
    }

    /** Why a stored password cannot be used on this server, in plain words. */
    static String secretProblem(String v, boolean encryptedMode, boolean keyAvailable) {
        String t = v.trim();
        if (t.startsWith("env:")) {
            String name = t.substring(4).trim();
            return "the environment variable " + name + " is not set for the service" + (System.getenv(name) == null ? "" : " (or its value cannot be read)");
        }
        if (t.startsWith("file:")) {
            java.nio.file.Path f = java.nio.file.Path.of(t.substring(5).trim());
            return java.nio.file.Files.isRegularFile(f) ? "the file " + f + " is empty or cannot be read" : "the file " + f + " does not exist";
        }
        if (t.startsWith("vault:")) {
            return "Vault did not give it (check VAULT_ADDR, VAULT_TOKEN and the path)";
        }
        if (SecretResolver.isEncrypted(t)) {
            return keyAvailable ? "it was encrypted with another master key" : "no master key on this server to decrypt it";
        }
        return encryptedMode ? "plain text is refused in Encrypted mode" : "it cannot be used";
    }

    public record SecretForm(String key, String value, Boolean remove) { }

    /**
     * Sets one password of the configuration directly (Configuration > Passwords): the value typed is stored encrypted
     * in Encrypted mode (as typed in Plain mode); an env:, file: or vault: reference is stored as it is. Remove takes
     * the setting out of the file (for a feature that is not used).
     */
    @PutMapping("/admin/secrets/value")
    public Map<String, Object> setSecret(@RequestBody SecretForm form) throws IOException {
        ObsConfig c = config.get();
        String k = form == null || form.key() == null ? "" : form.key().trim();
        if (!ConfigValidator.secretValues(c).containsKey(k)) {
            throw new IllegalArgumentException("Not a password of this configuration: " + k);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        if (Boolean.TRUE.equals(form.remove())) {
            if (k.equals("obs.security.admin.password")) {
                throw new IllegalArgumentException("The admin password cannot be removed here: change it instead.");
            }
            Map<String, String> v = new LinkedHashMap<>();
            v.put(k, null);
            config.setValues(v);
            out.put("removed", true);
        } else {
            String raw = form.value() == null ? "" : form.value();
            if (raw.isBlank()) {
                throw new IllegalArgumentException("Type the password, or a reference (env:NAME, file:path, vault:path#field).");
            }
            boolean reference = SecretResolver.isReference(raw.trim());
            if (!reference && c.getSecrets().encrypted() && secrets.masterKey() == null) {
                throw new IllegalArgumentException("No master key on this server to encrypt it: create a master key file first.");
            }
            String stored = reference ? raw.trim() : secrets.protect(raw);
            config.setValues(Map.of(k, stored));
            boolean ok = secrets.canResolve(stored);
            out.put("stored", reference ? "reference" : SecretResolver.isEncrypted(stored) ? "encrypted" : "plain");
            out.put("resolves", ok);
            out.put("problem", ok ? null : secretProblem(stored, c.getSecrets().encrypted(), secrets.masterKey() != null));
        }
        out.put("warnings", warnings());
        return out;
    }

    public record EncryptForm(String value) { }

    /** Encrypts one value with the master key; the answer is the ENC(...) text to paste into the file. */
    @PostMapping("/admin/secrets/encrypt")
    public Map<String, Object> encryptValue(@RequestBody EncryptForm form) {
        if (form == null || form.value() == null || form.value().isEmpty()) {
            throw new IllegalArgumentException("Type the password to encrypt.");
        }
        return Map.of("encrypted", secrets.encrypt(form.value()));
    }

    /** Rewrites every plain-text password in the file as ENC(...); references are left alone. */
    @PostMapping("/admin/secrets/encrypt-all")
    public Map<String, Object> encryptAll() throws IOException {
        if (secrets.masterKey() == null) {
            throw new IllegalArgumentException("No master key is available: set OBS_MASTER_KEY, or create a key file first.");
        }
        int n = config.encryptPlainSecrets(ConfigController::isSecretKey, secrets::encrypt);
        return Map.of("encrypted", n, "warnings", warnings());
    }

    /** Creates a random master key in a file next to the store (once) and points obs.secrets.master-key at it. */
    @PostMapping("/admin/secrets/key-file")
    public Map<String, Object> createKeyFile() throws IOException {
        java.nio.file.Path dir = config.get().secretsDir();
        java.nio.file.Path file = dir.resolve("master.key");
        boolean created = false;
        if (!java.nio.file.Files.exists(file)) {
            java.nio.file.Files.createDirectories(dir);
            java.nio.file.Files.writeString(file, SecretCipher.generateKey() + System.lineSeparator(), java.nio.charset.StandardCharsets.UTF_8,
                    java.nio.file.StandardOpenOption.CREATE_NEW);
            restrictToOwner(file);
            created = true;
        }
        Map<String, String> v = new LinkedHashMap<>();
        v.put("obs.secrets.master-key", "file:" + file.toString().replace('\\', '/'));
        config.setValues(v);
        return Map.of("file", file.toString(), "created", created, "warnings", warnings());
    }

    private static void restrictToOwner(java.nio.file.Path file) {
        try {
            java.nio.file.attribute.PosixFileAttributeView px = java.nio.file.Files.getFileAttributeView(file, java.nio.file.attribute.PosixFileAttributeView.class);
            if (px != null) {
                px.setPermissions(java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
                return;
            }
            java.nio.file.attribute.AclFileAttributeView acl = java.nio.file.Files.getFileAttributeView(file, java.nio.file.attribute.AclFileAttributeView.class);
            if (acl != null) {
                java.nio.file.attribute.UserPrincipal owner = java.nio.file.Files.getOwner(file);
                acl.setAcl(List.of(java.nio.file.attribute.AclEntry.newBuilder()
                        .setType(java.nio.file.attribute.AclEntryType.ALLOW).setPrincipal(owner)
                        .setPermissions(java.util.EnumSet.allOf(java.nio.file.attribute.AclEntryPermission.class)).build()));
            }
        } catch (Exception e) {
            // best effort: the file still works; the folder's own permissions apply
        }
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
    /** Data health runs every 1 min, 5 min, 30 min, 1 h, 6 h or 24 h; the value already set in the file is kept as it is. */
    private String dataInterval(String v) {
        Duration d;
        try {
            d = v == null || v.isBlank() ? null : org.springframework.boot.convert.DurationStyle.detectAndParse(v.trim());
        } catch (Exception e) {
            d = null;
        }
        if (d != null && ObsConfig.DATA_INTERVALS.contains(d)) {
            return ObsConfig.dataIntervalText(d);
        }
        if (d != null && d.equals(config.get().getDataInterval())) {
            return v.trim();
        }
        throw new IllegalArgumentException("Data health every: choose 1 min, 5 min, 30 min, 1 h, 6 h or 24 h.");
    }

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
