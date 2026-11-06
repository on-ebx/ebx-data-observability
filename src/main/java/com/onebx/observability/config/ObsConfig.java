package com.onebx.observability.config;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Typed view of every "obs.*" key in ebx-data-observability.properties.
 * Bound by {@link ConfigService} with Spring's relaxed binder, so
 * "base-url" maps to baseUrl, "24h" to a Duration, and so on.
 */
public class ObsConfig {

    private String edition = "lite";
    private String home = "./observability-data";
    private Duration interval = Duration.ofSeconds(30);
    private List<Instance> instances = new ArrayList<>();
    private List<Check> checks = new ArrayList<>();
    private Map<String, EnvironmentPolicy> environments = new LinkedHashMap<>();
    private Alerts alerts = new Alerts();
    private Mail mail = new Mail();
    private List<IgnoreRule> ignore = new ArrayList<>();
    private IgnorePolicy ignorePolicy = new IgnorePolicy();
    private Ai ai = new Ai();
    private Metrics metrics = new Metrics();
    private Theme theme = new Theme();
    private Security security = new Security();
    private Store store = new Store();
    private Thresholds thresholds = new Thresholds();

    public Instance findInstance(String id) {
        for (Instance i : instances) {
            if (i.getId() != null && i.getId().equalsIgnoreCase(id)) {
                return i;
            }
        }
        return null;
    }

    public EnvironmentPolicy policyFor(String environment) {
        if (environment == null) {
            return new EnvironmentPolicy();
        }
        EnvironmentPolicy p = environments.get(environment);
        return p != null ? p : new EnvironmentPolicy();
    }

    // ------------------------------------------------------------------
    public static class Instance {
        private String id;
        private String environment = "custom";
        private String baseUrl;
        private String user;
        private String password;
        private String logs = "none";
        private String logDir;
        private String ebxProperties;
        private boolean enabled = true;
        private Duration timeout = Duration.ofSeconds(10);
        private Duration slowThreshold = Duration.ofSeconds(2);
        private String timezone;
        private String schedulerPath = "/ebx-dataservices/rest/scheduler/v1/state";
        private Database database = new Database();

        public String getId() { return id; }
        public void setId(String id) { this.id = id; }
        public String getEnvironment() { return environment; }
        public void setEnvironment(String environment) { this.environment = environment; }
        public String getBaseUrl() { return baseUrl; }
        public void setBaseUrl(String baseUrl) { this.baseUrl = baseUrl; }
        public String getUser() { return user; }
        public void setUser(String user) { this.user = user; }
        public String getPassword() { return password; }
        public void setPassword(String password) { this.password = password; }
        public String getLogs() { return logs; }
        public void setLogs(String logs) { this.logs = logs; }
        public String getLogDir() { return logDir; }
        public void setLogDir(String logDir) { this.logDir = logDir; }
        public String getEbxProperties() { return ebxProperties; }
        public void setEbxProperties(String ebxProperties) { this.ebxProperties = ebxProperties; }
        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }
        public Duration getTimeout() { return timeout; }
        public void setTimeout(Duration timeout) { this.timeout = timeout; }
        public Duration getSlowThreshold() { return slowThreshold; }
        public void setSlowThreshold(Duration slowThreshold) { this.slowThreshold = slowThreshold; }
        public String getTimezone() { return timezone; }
        public void setTimezone(String timezone) { this.timezone = timezone; }
        public String getSchedulerPath() { return schedulerPath; }
        public void setSchedulerPath(String schedulerPath) { this.schedulerPath = schedulerPath; }
        public Database getDatabase() { return database; }
        public void setDatabase(Database database) { this.database = database; }
    }

    public static class Database {
        /** auto | url | none */
        private String source = "auto";
        private String url;
        private String user;
        private String password;

        public String getSource() { return source; }
        public void setSource(String source) { this.source = source; }
        public String getUrl() { return url; }
        public void setUrl(String url) { this.url = url; }
        public String getUser() { return user; }
        public void setUser(String user) { this.user = user; }
        public String getPassword() { return password; }
        public void setPassword(String password) { this.password = password; }
    }

    public static class Check {
        /** comma list of instance ids, or * */
        private String instances = "*";
        private String dataspace;
        private String dataset;
        private String table;
        private Duration freshness;
        private Double volumeDeviation;
        private Long maxRows;
        private Long minRows;
        /** optional business date field used for freshness instead of the technical update time */
        private String dateField;

        public boolean appliesTo(String instanceId) {
            if (instances == null || instances.isBlank() || instances.trim().equals("*")) {
                return true;
            }
            for (String s : instances.split(",")) {
                if (s.trim().equalsIgnoreCase(instanceId)) {
                    return true;
                }
            }
            return false;
        }

        public String subject() {
            return dataspace + "/" + dataset + table;
        }

        public String getInstances() { return instances; }
        public void setInstances(String instances) { this.instances = instances; }
        public String getDataspace() { return dataspace; }
        public void setDataspace(String dataspace) { this.dataspace = dataspace; }
        public String getDataset() { return dataset; }
        public void setDataset(String dataset) { this.dataset = dataset; }
        public String getTable() { return table; }
        public void setTable(String table) { this.table = table; }
        public Duration getFreshness() { return freshness; }
        public void setFreshness(Duration freshness) { this.freshness = freshness; }
        public Double getVolumeDeviation() { return volumeDeviation; }
        public void setVolumeDeviation(Double volumeDeviation) { this.volumeDeviation = volumeDeviation; }
        public Long getMaxRows() { return maxRows; }
        public void setMaxRows(Long maxRows) { this.maxRows = maxRows; }
        public Long getMinRows() { return minRows; }
        public void setMinRows(Long minRows) { this.minRows = minRows; }
        public String getDateField() { return dateField; }
        public void setDateField(String dateField) { this.dateField = dateField; }
    }

    public static class EnvironmentPolicy {
        private Channels alerts = new Channels();

        public Channels getAlerts() { return alerts; }
        public void setAlerts(Channels alerts) { this.alerts = alerts; }
    }

    public static class Channels {
        /** comma list: email, webhook, none */
        private String critical = "email";
        private String warning = "email";

        public String getCritical() { return critical; }
        public void setCritical(String critical) { this.critical = critical; }
        public String getWarning() { return warning; }
        public void setWarning(String warning) { this.warning = warning; }
    }

    public static class Alerts {
        private Recipients critical = new Recipients();
        private Recipients warning = new Recipients();
        private Webhook webhook = new Webhook();
        private Duration renotify = Duration.ofMinutes(30);
        private boolean sendResolved = true;
        private Duration logQuietPeriod = Duration.ofMinutes(15);

        public Recipients getCritical() { return critical; }
        public void setCritical(Recipients critical) { this.critical = critical; }
        public Recipients getWarning() { return warning; }
        public void setWarning(Recipients warning) { this.warning = warning; }
        public Webhook getWebhook() { return webhook; }
        public void setWebhook(Webhook webhook) { this.webhook = webhook; }
        public Duration getRenotify() { return renotify; }
        public void setRenotify(Duration renotify) { this.renotify = renotify; }
        public boolean isSendResolved() { return sendResolved; }
        public void setSendResolved(boolean sendResolved) { this.sendResolved = sendResolved; }
        public Duration getLogQuietPeriod() { return logQuietPeriod; }
        public void setLogQuietPeriod(Duration logQuietPeriod) { this.logQuietPeriod = logQuietPeriod; }
    }

    public static class Recipients {
        private String email;
        private Duration digest;

        public String getEmail() { return email; }
        public void setEmail(String email) { this.email = email; }
        public Duration getDigest() { return digest; }
        public void setDigest(Duration digest) { this.digest = digest; }
    }

    public static class Webhook {
        private String url;
        /** text (Slack and most chat tools) | teams (MessageCard) */
        private String format = "text";

        public String getUrl() { return url; }
        public void setUrl(String url) { this.url = url; }
        public String getFormat() { return format; }
        public void setFormat(String format) { this.format = format; }
    }

    public static class Mail {
        private String host;
        private int port = 587;
        private String from;
        private String user;
        private String password;
        private boolean starttls = true;

        public String getHost() { return host; }
        public void setHost(String host) { this.host = host; }
        public int getPort() { return port; }
        public void setPort(int port) { this.port = port; }
        public String getFrom() { return from; }
        public void setFrom(String from) { this.from = from; }
        public String getUser() { return user; }
        public void setUser(String user) { this.user = user; }
        public String getPassword() { return password; }
        public void setPassword(String password) { this.password = password; }
        public boolean isStarttls() { return starttls; }
        public void setStarttls(boolean starttls) { this.starttls = starttls; }
    }

    public static class IgnoreRule {
        /** instance id, environment name, comma list, or * */
        private String scope = "*";
        private Match match = new Match();
        /** log file name (kernel.log), log category (log.kernel), alert:<rule>, or blank for any */
        private String source;
        /** ignore | downgrade | count-only */
        private String action = "ignore";
        private String owner;
        private String reason;
        /** ISO date yyyy-MM-dd; required */
        private String expires;

        public String getScope() { return scope; }
        public void setScope(String scope) { this.scope = scope; }
        public Match getMatch() { return match; }
        public void setMatch(Match match) { this.match = match; }
        public String getSource() { return source; }
        public void setSource(String source) { this.source = source; }
        public String getAction() { return action; }
        public void setAction(String action) { this.action = action; }
        public String getOwner() { return owner; }
        public void setOwner(String owner) { this.owner = owner; }
        public String getReason() { return reason; }
        public void setReason(String reason) { this.reason = reason; }
        public String getExpires() { return expires; }
        public void setExpires(String expires) { this.expires = expires; }
    }

    public static class Match {
        private String text;
        /** contains | exact | regex */
        private String type = "contains";

        public String getText() { return text; }
        public void setText(String text) { this.text = text; }
        public String getType() { return type; }
        public void setType(String type) { this.type = type; }
    }

    public static class IgnorePolicy {
        private int maxDays = 180;
        private int minTextLength = 8;

        public int getMaxDays() { return maxDays; }
        public void setMaxDays(int maxDays) { this.maxDays = maxDays; }
        public int getMinTextLength() { return minTextLength; }
        public void setMinTextLength(int minTextLength) { this.minTextLength = minTextLength; }
    }

    public static class Ai {
        private Mcp mcp = new Mcp();
        private Llm llm = new Llm();
        private Summary summary = new Summary();

        public Mcp getMcp() { return mcp; }
        public void setMcp(Mcp mcp) { this.mcp = mcp; }
        public Llm getLlm() { return llm; }
        public void setLlm(Llm llm) { this.llm = llm; }
        public Summary getSummary() { return summary; }
        public void setSummary(Summary summary) { this.summary = summary; }
    }

    public static class Mcp {
        private boolean enabled = true;
        private String path = "/mcp";
        private List<McpToken> tokens = new ArrayList<>();
        private boolean writeTools = false;

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }
        public String getPath() { return path; }
        public void setPath(String path) { this.path = path; }
        public List<McpToken> getTokens() { return tokens; }
        public void setTokens(List<McpToken> tokens) { this.tokens = tokens; }
        public boolean isWriteTools() { return writeTools; }
        public void setWriteTools(boolean writeTools) { this.writeTools = writeTools; }
    }

    public static class McpToken {
        private String client;
        private String token;

        public String getClient() { return client; }
        public void setClient(String client) { this.client = client; }
        public String getToken() { return token; }
        public void setToken(String token) { this.token = token; }
    }

    public static class Llm {
        /** anthropic | openai | azure-openai | ollama | none */
        private String provider = "none";
        private String model;
        private String apiKey;
        private String endpoint;
        private int maxTokens = 600;

        public String getProvider() { return provider; }
        public void setProvider(String provider) { this.provider = provider; }
        public String getModel() { return model; }
        public void setModel(String model) { this.model = model; }
        public String getApiKey() { return apiKey; }
        public void setApiKey(String apiKey) { this.apiKey = apiKey; }
        public String getEndpoint() { return endpoint; }
        public void setEndpoint(String endpoint) { this.endpoint = endpoint; }
        public int getMaxTokens() { return maxTokens; }
        public void setMaxTokens(int maxTokens) { this.maxTokens = maxTokens; }
    }

    public static class Summary {
        private boolean enabled = true;
        private long dailyTokenBudget = 200000;

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }
        public long getDailyTokenBudget() { return dailyTokenBudget; }
        public void setDailyTokenBudget(long dailyTokenBudget) { this.dailyTokenBudget = dailyTokenBudget; }
    }

    public static class Metrics {
        private Toggle prometheus = new Toggle(true);
        private Otlp otlp = new Otlp();

        public Toggle getPrometheus() { return prometheus; }
        public void setPrometheus(Toggle prometheus) { this.prometheus = prometheus; }
        public Otlp getOtlp() { return otlp; }
        public void setOtlp(Otlp otlp) { this.otlp = otlp; }
    }

    public static class Toggle {
        private boolean enabled;

        public Toggle() { }
        public Toggle(boolean enabled) { this.enabled = enabled; }
        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }
    }

    public static class Otlp {
        private boolean enabled;
        private String endpoint;

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }
        public String getEndpoint() { return endpoint; }
        public void setEndpoint(String endpoint) { this.endpoint = endpoint; }
    }

    public static class Theme {
        /** ebx (captured EBX look) | custom */
        private String source = "ebx";
        private String perspective = "advanced";
        private String mainColor;
        private String headerColor;
        private String buttonColor;

        public String getSource() { return source; }
        public void setSource(String source) { this.source = source; }
        public String getPerspective() { return perspective; }
        public void setPerspective(String perspective) { this.perspective = perspective; }
        public String getMainColor() { return mainColor; }
        public void setMainColor(String mainColor) { this.mainColor = mainColor; }
        public String getHeaderColor() { return headerColor; }
        public void setHeaderColor(String headerColor) { this.headerColor = headerColor; }
        public String getButtonColor() { return buttonColor; }
        public void setButtonColor(String buttonColor) { this.buttonColor = buttonColor; }
    }

    public static class Security {
        private Account admin = new Account("admin");
        private Account viewer = new Account("viewer");

        public Account getAdmin() { return admin; }
        public void setAdmin(Account admin) { this.admin = admin; }
        public Account getViewer() { return viewer; }
        public void setViewer(Account viewer) { this.viewer = viewer; }
    }

    public static class Account {
        private String user;
        private String password;

        public Account() { }
        public Account(String user) { this.user = user; }
        public String getUser() { return user; }
        public void setUser(String user) { this.user = user; }
        public String getPassword() { return password; }
        public void setPassword(String password) { this.password = password; }
    }

    public static class Store {
        private Duration retention = Duration.ofDays(30);

        public Duration getRetention() { return retention; }
        public void setRetention(Duration retention) { this.retention = retention; }
    }

    public static class Thresholds {
        private Duration dbSlow = Duration.ofMillis(500);
        private long heartbeatSlowMs = 1000;
        private int logErrors = 5;

        public Duration getDbSlow() { return dbSlow; }
        public void setDbSlow(Duration dbSlow) { this.dbSlow = dbSlow; }
        public long getHeartbeatSlowMs() { return heartbeatSlowMs; }
        public void setHeartbeatSlowMs(long heartbeatSlowMs) { this.heartbeatSlowMs = heartbeatSlowMs; }
        public int getLogErrors() { return logErrors; }
        public void setLogErrors(int logErrors) { this.logErrors = logErrors; }
    }

    // ------------------------------------------------------------------
    public String getEdition() { return edition; }
    public void setEdition(String edition) { this.edition = edition; }
    public String getHome() { return home; }
    public void setHome(String home) { this.home = home; }
    public Duration getInterval() { return interval; }
    public void setInterval(Duration interval) { this.interval = interval; }
    public List<Instance> getInstances() { return instances; }
    public void setInstances(List<Instance> instances) { this.instances = instances; }
    public List<Check> getChecks() { return checks; }
    public void setChecks(List<Check> checks) { this.checks = checks; }
    public Map<String, EnvironmentPolicy> getEnvironments() { return environments; }
    public void setEnvironments(Map<String, EnvironmentPolicy> environments) { this.environments = environments; }
    public Alerts getAlerts() { return alerts; }
    public void setAlerts(Alerts alerts) { this.alerts = alerts; }
    public Mail getMail() { return mail; }
    public void setMail(Mail mail) { this.mail = mail; }
    public List<IgnoreRule> getIgnore() { return ignore; }
    public void setIgnore(List<IgnoreRule> ignore) { this.ignore = ignore; }
    public IgnorePolicy getIgnorePolicy() { return ignorePolicy; }
    public void setIgnorePolicy(IgnorePolicy ignorePolicy) { this.ignorePolicy = ignorePolicy; }
    public Ai getAi() { return ai; }
    public void setAi(Ai ai) { this.ai = ai; }
    public Metrics getMetrics() { return metrics; }
    public void setMetrics(Metrics metrics) { this.metrics = metrics; }
    public Theme getTheme() { return theme; }
    public void setTheme(Theme theme) { this.theme = theme; }
    public Security getSecurity() { return security; }
    public void setSecurity(Security security) { this.security = security; }
    public Store getStore() { return store; }
    public void setStore(Store store) { this.store = store; }
    public Thresholds getThresholds() { return thresholds; }
    public void setThresholds(Thresholds thresholds) { this.thresholds = thresholds; }
}
