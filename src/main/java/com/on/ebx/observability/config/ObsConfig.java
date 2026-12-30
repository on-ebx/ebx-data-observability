package com.on.ebx.observability.config;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Typed view of every "obs.*" key in ebx-data-observability.properties.
 * Bound by {@link ConfigService} with Spring's relaxed binder, so
 * "base-url" maps to baseUrl, "24h" to a Duration, and so on.
 */
public class ObsConfig {

    /** Shortest bearer token accepted (MCP clients, Prometheus scraper): there is no user name, so it must not be guessable. */
    public static final int MIN_TOKEN_LENGTH = 32;

    private String edition = "lite";
    private String home = "./observability-data";
    /** platform health: EBX, application server, logs, JMX, repository ping */
    private Duration interval = Duration.ofSeconds(5);
    /** data health (Full edition): business-critical data, deeper database checks */
    private Duration dataInterval = Duration.ofSeconds(300);
    /** starts a standby EBX when the main one stays down (both editions) */
    private Failover failover = new Failover();
    private List<Instance> instances = new ArrayList<>();
    private List<Check> checks = new ArrayList<>();
    private Map<String, EnvironmentPolicy> environments = new LinkedHashMap<>();
    private Alerts alerts = new Alerts();
    private Notify notify = new Notify();
    /** The people who can get alerts (obs.people[n]): usable in the routes and in on-call rotas. */
    private List<NotifyOptions.Person> people = new ArrayList<>();
    private Mail mail = new Mail();
    private List<IgnoreRule> ignore = new ArrayList<>();
    private IgnorePolicy ignorePolicy = new IgnorePolicy();
    private Ai ai = new Ai();
    private Metrics metrics = new Metrics();
    private Theme theme = new Theme();
    private Security security = new Security();
    /** The control plane: start, stop, restart EBX and CI/CD pipelines, run by the Operator role (obs.control.*). */
    private ControlOptions control = new ControlOptions();
    private Store store = new Store();
    /** How passwords are written in this file: plain (default, easy testing) or encrypted (ENC(...)). */
    private Secrets secrets = new Secrets();
    /** Web server: HTTP port, optional HTTPS port and certificate. Applied at start. */
    private Server server = new Server();
    /** Service log files under obs.home/logs. Applied at start. */
    private Logging logging = new Logging();
    /** Threads that check environments in parallel (one environment never gets two checks at once). */
    private int workers = 8;
    private Thresholds thresholds = new Thresholds();
    /** Settings used only when obs.edition=full; ignored by the Lite edition. */
    private Full full = new Full();
    /** Diagnostics: log archives (zip of an environment's EBX and application-server logs). */
    private Diagnostics diagnostics = new Diagnostics();

    /** True when the Full edition is switched on (obs.edition=full). */
    public boolean isFullEdition() {
        return "full".equalsIgnoreCase(edition);
    }

    /** The product name shown everywhere: EBX Observability (lite) or EBX Data Observability (full). */
    public String appName() {
        return isFullEdition() ? "EBX Data Observability" : "EBX Observability";
    }

    public Instance findInstance(String id) {
        for (Instance i : instances) {
            if (i.getId() != null && i.getId().equalsIgnoreCase(id)) {
                return i;
            }
        }
        return null;
    }

    /** Whether the repository database of this environment is monitored (default yes). */
    public static boolean databaseMonitored(Instance in) {
        return in.getDatabase() == null || in.getDatabase().monitored();
    }

    public EnvironmentPolicy policyFor(String environment) {
        if (environment == null) {
            return new EnvironmentPolicy();
        }
        EnvironmentPolicy p = environments.get(environment);
        if (p == null) {
            for (Map.Entry<String, EnvironmentPolicy> e : environments.entrySet()) {
                if (e.getKey().equalsIgnoreCase(environment)) {
                    p = e.getValue();
                    break;
                }
            }
        }
        return p != null ? p : new EnvironmentPolicy();
    }

    // ------------------------------------------------------------------
    public static class Instance {
        /** Internal key (history, alerts, URLs): letters, digits, - and _. Made from the label when not given. */
        private String id;
        /** Name shown on screens and in alerts; any text, spaces and dots included. Empty: the id is shown. */
        private String label;
        private String environment = "custom";
        private String baseUrl;
        /** SHA-256 fingerprint of the HTTPS certificate of this EBX that an administrator chose to trust (one Java does not trust). */
        private String tlsCertificate;
        public String getTlsCertificate() { return tlsCertificate; }
        public void setTlsCertificate(String tlsCertificate) { this.tlsCertificate = tlsCertificate == null || tlsCertificate.isBlank() ? null : tlsCertificate.trim(); }
        private String user;
        private String password;
        private String logs = "none";
        private String logDir;
        private String ebxProperties;
        private boolean enabled = true;
        private Duration timeout = Duration.ofSeconds(10);
        private Duration slowThreshold = Duration.ofSeconds(2);
        private String timezone;
        /** when this environment's EBX license raises alerts; empty values use obs.thresholds.license-* */
        private LicenseLimits license = new LicenseLimits();
        private Database database = new Database();
        private AppServer server = new AppServer();
        private Jmx jmx = new Jmx();
        /** Optional standby EBX of this environment, used by failover (obs.failover.*). */
        private Standby standby = new Standby();
        public Standby getStandby() { return standby; }
        public void setStandby(Standby standby) { this.standby = standby == null ? new Standby() : standby; }

        /** obs.instances[n].storage.*: the disks of EBX (repository folder, log folder) and their write test */
        private Storage storage = new Storage();
        public Storage getStorage() { return storage; }
        public void setStorage(Storage storage) { this.storage = storage == null ? new Storage() : storage; }

        /** obs.instances[n].alerting.*: alerts of this environment on (default) or switched off by an administrator */
        private Alerting alerting = new Alerting();
        public Alerting getAlerting() { return alerting; }
        public void setAlerting(Alerting alerting) { this.alerting = alerting == null ? new Alerting() : alerting; }

        /** The application server that runs EBX (obs.instances[n].server.*). */
        public AppServer getServer() { return server; }
        public void setServer(AppServer server) { this.server = server == null ? new AppServer() : server; }
        public Jmx getJmx() { return jmx; }
        public void setJmx(Jmx jmx) { this.jmx = jmx; }
        public String getId() { return id; }
        public void setId(String id) { this.id = id; }
        public String getLabel() { return label; }
        public void setLabel(String label) { this.label = label; }
        /** The label, or the id when there is no label. */
        public String displayName() { return label != null && !label.isBlank() ? label.trim() : id; }

        /**
         * How this environment is named in the service log: {@code [env=ft "Sales EU 6.3"]}. Search the log for
         * {@code env=ft} (the id) or for the name to see only this environment.
         */
        public String logTag() {
            String name = displayName();
            return "[env=" + id + (name == null || name.equals(id) ? "" : " \"" + name.replace('"', '\'') + "\"") + "]";
        }
        /**
         * A disaster-recovery environment (environment type dr): an EBX that normally waits in failover standby mode.
         * Standby (repository state S) is its expected state: shown as STANDBY, the environment stays OK and raises no alert.
         */
        public boolean isDr() {
            String e = environment == null ? "" : environment.trim().toLowerCase(Locale.ROOT);
            return e.equals("dr") || e.equals("disaster-recovery") || e.equals("disaster recovery");
        }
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
        public LicenseLimits getLicense() { return license; }
        public void setLicense(LicenseLimits license) { this.license = license; }
        public Database getDatabase() { return database; }
        public void setDatabase(Database database) { this.database = database; }
    }

    public static class Database {
        /** false = the repository database is not monitored (no ping, no heartbeat alerts). Default true. */
        private boolean enabled = true;
        /** auto | url | none */
        private String source = "auto";
        private String url;
        private String user;
        private String password;
        /**
         * Table prefix of the EBX repository (ebx.persistence.table.prefix), used to read who holds the repository
         * when the database is given by URL. Read from ebx.properties when that is set. Default EBX_.
         */
        private String tablePrefix;

        public String getTablePrefix() { return tablePrefix; }
        public void setTablePrefix(String tablePrefix) { this.tablePrefix = tablePrefix; }

        /** True unless monitoring is switched off with enabled=false or source=none. */
        public boolean monitored() {
            return enabled && !"none".equalsIgnoreCase(source);
        }

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }
        public String getSource() { return source; }
        public void setSource(String source) { this.source = source; }
        public String getUrl() { return url; }
        public void setUrl(String url) { this.url = url; }
        public String getUser() { return user; }
        public void setUser(String user) { this.user = user; }
        public String getPassword() { return password; }
        public void setPassword(String password) { this.password = password; }
    }

    /**
     * The application server that runs EBX (EBX supports Tomcat 10.1, JBoss EAP 8 and WebSphere Liberty 23 or later):
     * which one it is, and its log folder (server errors, request rate and HTTP 5xx from its access log).
     * Properties obs.instances[n].server.*.
     */
    public static class AppServer {
        public static final List<String> TYPES = List.of("auto", "tomcat", "jboss", "liberty");
        /** auto (default: found from JMX, then from the log folder), tomcat, jboss (JBoss EAP and WildFly) or liberty */
        private String type = "auto";
        private String logDir;
        /** read the access log for request rate and HTTP 5xx errors */
        private boolean accessLog = true;

        /** tomcat, jboss, liberty or auto */
        public String effectiveType() {
            String t = type == null ? "" : type.trim().toLowerCase(Locale.ROOT);
            if (t.equals("wildfly") || t.equals("jboss-eap") || t.equals("eap")) {
                return "jboss";
            }
            if (t.equals("websphere") || t.equals("websphere-liberty") || t.equals("open-liberty") || t.equals("openliberty")) {
                return "liberty";
            }
            return TYPES.contains(t) ? t : "auto";
        }

        public String getType() { return type; }
        public void setType(String type) { this.type = type; }
        public String getLogDir() { return logDir; }
        public void setLogDir(String logDir) { this.logDir = logDir; }
        public boolean isAccessLog() { return accessLog; }
        public void setAccessLog(boolean accessLog) { this.accessLog = accessLog; }
    }

    /** JMX connection to the JVM that runs EBX: heap, GC, threads, CPU, the server's request thread pool. */
    /**
     * The standby EBX of one environment: a hot standby that already runs with
     * ebx.repository.ownership.mode=failoverstandby at url. When the environment stays down it is sent
     * GET url/ebx/?activationKeyFromStandbyMode=activation-key. mode: none (default) or activate.
     */
    /**
     * Alerts of one environment (obs.instances[n].alerting.*). On by default. Switched off, the environment is still
     * checked and its status shown, but no alert is opened or sent; switched off "until" a time, they come back by
     * themselves at that time.
     */
    public static class Alerting {
        private boolean enabled = true;
        /** ISO-8601 instant; empty = until switched on again */
        private String offUntil;
        private String offBy;
        private String offAt;
        private String offReason;

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }
        public String getOffUntil() { return offUntil; }
        public void setOffUntil(String offUntil) { this.offUntil = offUntil; }
        public String getOffBy() { return offBy; }
        public void setOffBy(String offBy) { this.offBy = offBy; }
        public String getOffAt() { return offAt; }
        public void setOffAt(String offAt) { this.offAt = offAt; }
        public String getOffReason() { return offReason; }
        public void setOffReason(String offReason) { this.offReason = offReason; }

        /** The time they come back on by themselves, or null (until switched on). */
        public Instant until() {
            try {
                return offUntil == null || offUntil.isBlank() ? null : Instant.parse(offUntil.trim());
            } catch (Exception e) {
                return null;
            }
        }

        /** Alerts apply now: on, or switched off until a time that has passed. */
        public boolean active(Instant now) {
            if (enabled) {
                return true;
            }
            Instant u = until();
            return u != null && !now.isBefore(u);
        }
    }

    public static class Standby {
        public static final List<String> MODES = List.of("none", "activate");
        private String mode;
        private String url;
        /** ebx.repository.ownership.activationkey of this environment's EBX (a secret) */
        private String activationKey;
        public static final List<String> TRIGGERS = List.of("manual", "automatic");
        /**
         * manual (default): the standby is activated only with Activate now. automatic: activated when the main EBX
         * stays down, its repository database answers, and no live EBX holds the repository.
         */
        private String trigger;

        public String effectiveTrigger() {
            String t = trigger == null ? "" : trigger.trim().toLowerCase(Locale.ROOT);
            if (t.equals("auto")) {
                return "automatic";
            }
            return TRIGGERS.contains(t) ? t : "manual";
        }
        public boolean automatic() { return configured() && "automatic".equals(effectiveTrigger()); }
        public String getTrigger() { return trigger; }
        public void setTrigger(String trigger) { this.trigger = trigger; }

        public String effectiveMode() {
            String m = mode == null ? "" : mode.trim().toLowerCase(Locale.ROOT);
            return MODES.contains(m) ? m : "none";
        }
        public boolean configured() { return "activate".equals(effectiveMode()); }
        public String getMode() { return mode; }
        public void setMode(String mode) { this.mode = mode; }
        public String getUrl() { return url; }
        public void setUrl(String url) { this.url = url; }
        public String getActivationKey() { return activationKey; }
        public void setActivationKey(String activationKey) { this.activationKey = activationKey; }
        /**
         * HTTPS certificate of the standby that Java does not trust: its SHA-256 fingerprint (trusted for this standby
         * only), or "any" (no certificate check at all for this standby, chosen by an administrator, always shown as a warning).
         */
        private String tlsCertificate;
        public String getTlsCertificate() { return tlsCertificate; }
        public void setTlsCertificate(String tlsCertificate) { this.tlsCertificate = tlsCertificate == null || tlsCertificate.isBlank() ? null : tlsCertificate.trim(); }
    }

    public static class Jmx {
        private boolean enabled;
        /** true = attach to a JVM on this machine (like VisualVM's Local node), no JMX port needed */
        private boolean local;
        /** local mode: process id, or text found in the process name / ebx.home / the server folder; blank = first JVM running EBX */
        private String localMatch;
        /** local mode: only the JVM whose application server listens for HTTP on this port (for example 8080) */
        private Integer localHttpPort;
        /** full JMX service URL; when blank it is built from host and port */
        private String url;
        private String host;
        private Integer port;
        private String user;
        private String password;
        /**
         * Only for a JMX URL whose protocol Java does not include, such as JBoss EAP / WildFly's
         * service:jmx:remote+http://host:9990: the server's client jar (JBOSS_HOME/bin/client/jboss-client.jar).
         */
        private String clientJar;

        public String getClientJar() { return clientJar; }
        public void setClientJar(String clientJar) { this.clientJar = clientJar; }

        public String serviceUrl() {
            if (url != null && !url.isBlank()) {
                return url.trim();
            }
            if (port == null) {
                return null;
            }
            String h = host == null || host.isBlank() ? "localhost" : host.trim();
            return "service:jmx:rmi:///jndi/rmi://" + h + ":" + port + "/jmxrmi";
        }

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }
        public boolean isLocal() { return local; }
        public void setLocal(boolean local) { this.local = local; }
        public Integer getLocalHttpPort() { return localHttpPort; }
        public void setLocalHttpPort(Integer localHttpPort) { this.localHttpPort = localHttpPort; }
        public String getLocalMatch() { return localMatch; }
        public void setLocalMatch(String localMatch) { this.localMatch = localMatch; }
        public String getUrl() { return url; }
        public void setUrl(String url) { this.url = url; }
        public String getHost() { return host; }
        public void setHost(String host) { this.host = host; }
        public Integer getPort() { return port; }
        public void setPort(Integer port) { this.port = port; }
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
        /** the table's name as people know it (its EBX label, kept when it is picked); blank = the last part of the path */
        private String label;

        /** The last part of a table path: /root/Personne gives Personne. */
        public static String lastPart(String table) {
            if (table == null) {
                return null;
            }
            String t = table.endsWith("/") ? table.substring(0, table.length() - 1) : table;
            return t.substring(t.lastIndexOf('/') + 1);
        }

        /** The name shown for this table: its label, else the last part of its path. */
        public String displayName() {
            return label != null && !label.isBlank() ? label.trim() : lastPart(table);
        }

        public String getLabel() { return label; }
        public void setLabel(String label) { this.label = label; }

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
        /** recipients for this environment; blank = obs.alerts.critical.email / warning.email */
        private String criticalEmail;
        private String warningEmail;

        public String getCriticalEmail() { return criticalEmail; }
        public void setCriticalEmail(String criticalEmail) { this.criticalEmail = criticalEmail; }
        public String getWarningEmail() { return warningEmail; }
        public void setWarningEmail(String warningEmail) { this.warningEmail = warningEmail; }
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

    /**
     * Where alerts are sent (obs.notify): named destinations (email, Teams, Slack or any webhook) and, per environment
     * type, which destinations get critical alerts and which get warnings. Both optional: with no destination, alerts
     * are shown on the dashboard only. When no destination is set, the older settings (obs.alerts.*.email,
     * obs.environments.*.alerts, obs.alerts.webhook) are read the same way (notify/NotifyPlan).
     */
    public static class Notify {
        /** Standard or advanced settings in use (see {@link #inUse()}). */
        public static final String STANDARD = "standard";
        public static final String ADVANCED = "advanced";

        /**
         * standard: destinations, routes, digest, repeat and the mail server; everything else at its default (the
         * advanced choices stay in the file, unused). advanced: people, rotas, maintenance, delivery per kind and the
         * finer options too.
         */
        private String mode = STANDARD;
        private List<Destination> destinations = new ArrayList<>();
        private List<Route> routes = new ArrayList<>();
        /** wait before the first message of an alert, per kind of alert (obs.notify.wait.disk=5m): cleared before, nothing is sent */
        private Map<String, Duration> wait = new LinkedHashMap<>();
        /** how long new alerts are gathered so that one problem in many environments, or behind EBX down, makes one message */
        private Duration groupWindow = Duration.ofSeconds(30);
        /** repeats of an open critical alert are spaced out: renotify, twice that, 4x, 8x, then daily */
        private boolean repeatBackoff = true;
        /** most messages per destination or person in an hour; over it, one summary every 15 minutes (storm mode); 0 = no limit */
        private int hourlyLimit = 20;
        /** an alert that opens this many times in an hour is flapping: one message says so, then it is quiet; 0 = off */
        private int flapping = 4;
        /** add a short AI summary to critical messages (when Configuration > AI is set up; within its daily budget) */
        private boolean aiSummary;
        /** the weekly health summary, "MON 08:00" in the time zone of this service; blank = none */
        private String weeklySummary = "MON 08:00";
        /** the language of messages when the destination or person has none: en, fr or es */
        private String language = "en";
        private List<NotifyOptions.Rota> rotas = new ArrayList<>();
        private List<NotifyOptions.Maintenance> maintenance = new ArrayList<>();

        public List<Destination> getDestinations() { return destinations; }
        public void setDestinations(List<Destination> destinations) { this.destinations = destinations; }
        public List<Route> getRoutes() { return routes; }
        public void setRoutes(List<Route> routes) { this.routes = routes; }
        public Map<String, Duration> getWait() { return wait; }
        public void setWait(Map<String, Duration> wait) { this.wait = wait; }
        public Duration getGroupWindow() { return groupWindow; }
        public void setGroupWindow(Duration groupWindow) { this.groupWindow = groupWindow; }
        public boolean isRepeatBackoff() { return repeatBackoff; }
        public void setRepeatBackoff(boolean repeatBackoff) { this.repeatBackoff = repeatBackoff; }
        public int getHourlyLimit() { return hourlyLimit; }
        public void setHourlyLimit(int hourlyLimit) { this.hourlyLimit = hourlyLimit; }
        public int getFlapping() { return flapping; }
        public void setFlapping(int flapping) { this.flapping = flapping; }
        public boolean isAiSummary() { return aiSummary; }
        public void setAiSummary(boolean aiSummary) { this.aiSummary = aiSummary; }
        public String getWeeklySummary() { return weeklySummary; }
        public void setWeeklySummary(String weeklySummary) { this.weeklySummary = weeklySummary; }
        public String getLanguage() { return language; }
        public void setLanguage(String language) { this.language = language; }
        public List<NotifyOptions.Rota> getRotas() { return rotas; }
        public void setRotas(List<NotifyOptions.Rota> rotas) { this.rotas = rotas; }
        public List<NotifyOptions.Maintenance> getMaintenance() { return maintenance; }
        public void setMaintenance(List<NotifyOptions.Maintenance> maintenance) { this.maintenance = maintenance; }
        public String getMode() { return mode; }
        public void setMode(String mode) { this.mode = mode; }

        public boolean advanced() {
            return ADVANCED.equalsIgnoreCase(mode == null ? "" : mode.trim());
        }

        /**
         * The settings the sending uses: these in advanced mode; in standard mode the destinations and routes (who gets
         * what) with every advanced choice at its default: no per-kind delivery, people, rotas, maintenance windows,
         * waits or weekly summary, English messages.
         */
        public Notify inUse() {
            if (advanced()) {
                return this;
            }
            Notify n = new Notify();
            for (Destination d : destinations) {
                Destination c = new Destination();
                c.setName(d.getName());
                c.setType(d.getType());
                c.setTo(d.getTo());
                c.setWebhookUrl(d.getWebhookUrl());
                n.destinations.add(c);
            }
            for (Route r : routes) {
                Route c = new Route();
                c.setEnvironmentType(r.getEnvironmentType());
                c.setCritical(r.getCritical());
                c.setWarning(r.getWarning());
                n.routes.add(c);
            }
            n.weeklySummary = "off";
            return n;
        }
    }

    /** One place alerts go to (obs.notify.destinations[n]). */
    public static class Destination {
        /** shown on the screens and used by the routes; unique */
        private String name;
        /** email | teams (Workflows, Adaptive Card) | teams-legacy (Office 365 connector, MessageCard) | slack | webhook (plain JSON) */
        private String type;
        /** email: the addresses, comma separated */
        private String to;
        /** the webhook address (a secret: ENC(...), env:, file: or vault: reference, or plain) */
        private String webhookUrl;
        /** the language of its messages: en, fr or es; blank = obs.notify.language */
        private String language;
        /** gets the weekly health summary */
        private boolean weeklySummary;

        public String getLanguage() { return language; }
        public void setLanguage(String language) { this.language = language; }
        public boolean isWeeklySummary() { return weeklySummary; }
        public void setWeeklySummary(boolean weeklySummary) { this.weeklySummary = weeklySummary; }

        public String getName() { return name; }
        public void setName(String name) { this.name = name; }
        public String getType() { return type; }
        public void setType(String type) { this.type = type; }
        public String getTo() { return to; }
        public void setTo(String to) { this.to = to; }
        public String getWebhookUrl() { return webhookUrl; }
        public void setWebhookUrl(String webhookUrl) { this.webhookUrl = webhookUrl; }
    }

    /** Which destinations get the alerts of one environment type (obs.notify.routes[n]); type * = all other types. */
    public static class Route {
        private String environmentType;
        /** destination names, comma separated; blank = dashboard only */
        private String critical;
        private String warning;
        /**
         * per kind of alert (ebx, database, memory, threads, disk, license, logs, data, failover, other): now, digest
         * (warnings wait for the digest) or dashboard (nothing sent); unset = critical now, warnings by email in the digest
         */
        private Map<String, String> delivery = new LinkedHashMap<>();

        public Map<String, String> getDelivery() { return delivery; }
        public void setDelivery(Map<String, String> delivery) { this.delivery = delivery; }

        public String getEnvironmentType() { return environmentType; }
        public void setEnvironmentType(String environmentType) { this.environmentType = environmentType; }
        public String getCritical() { return critical; }
        public void setCritical(String critical) { this.critical = critical; }
        public String getWarning() { return warning; }
        public void setWarning(String warning) { this.warning = warning; }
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
        /**
         * obs.ai.backup: a second model, used when the main one fails (rate limit, quota, overloaded, unreachable); for
         * example a free cloud model first and Ollama behind it. Provider none (the default) = no backup. Its proxy,
         * timeout and token limit are the main model's when not set.
         */
        private Llm backup = new Llm();
        private Summary summary = new Summary();

        public Mcp getMcp() { return mcp; }
        public void setMcp(Mcp mcp) { this.mcp = mcp; }
        public Llm getLlm() { return llm; }
        public void setLlm(Llm llm) { this.llm = llm; }
        public Llm getBackup() { return backup; }
        public void setBackup(Llm backup) { this.backup = backup; }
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
        /** The reasoning_effort values OpenAI-style APIs accept. */
        public static final Set<String> EFFORTS = Set.of("none", "minimal", "low", "medium", "high");
        /** anthropic | openai | azure-openai | openai-compatible (enterprise gateway) | ollama | none */
        private String provider = "none";
        private String model;
        private String apiKey;
        private String endpoint;
        private int maxTokens = 600;
        /** Azure OpenAI api-version */
        private String apiVersion = "2024-10-21";
        /** extra HTTP headers sent to the provider or gateway (values may be env:, vault:, file: references) */
        private Map<String, String> headers = new LinkedHashMap<>();
        /** outbound HTTP proxy host:port for the AI calls */
        private String proxy;
        private Duration timeout = Duration.ofSeconds(60);
        /** false = never send log or alert text to the provider (summaries use the built-in text) */
        private boolean allowLogText = true;
        /**
         * Optional reasoning_effort sent to OpenAI-style APIs (none, minimal, low, medium, high): thinking models such as
         * Gemini otherwise may spend the whole max-tokens on thinking. Empty: not sent, the model's own default.
         */
        private String reasoningEffort;

        public String getReasoningEffort() { return reasoningEffort; }
        public void setReasoningEffort(String reasoningEffort) { this.reasoningEffort = reasoningEffort; }
        public String getApiVersion() { return apiVersion; }
        public void setApiVersion(String apiVersion) { this.apiVersion = apiVersion; }
        public Map<String, String> getHeaders() { return headers; }
        public void setHeaders(Map<String, String> headers) { this.headers = headers; }
        public String getProxy() { return proxy; }
        public void setProxy(String proxy) { this.proxy = proxy; }
        public Duration getTimeout() { return timeout; }
        public void setTimeout(Duration timeout) { this.timeout = timeout; }
        public boolean isAllowLogText() { return allowLogText; }
        public void setAllowLogText(boolean allowLogText) { this.allowLogText = allowLogText; }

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
        private Prometheus prometheus = new Prometheus();
        private Otlp otlp = new Otlp();

        public Prometheus getPrometheus() { return prometheus; }
        public void setPrometheus(Prometheus prometheus) { this.prometheus = prometheus; }
        public Otlp getOtlp() { return otlp; }
        public void setOtlp(Otlp otlp) { this.otlp = otlp; }
    }

    /**
     * The Prometheus scrape endpoint (/actuator/prometheus). Not open by default: a scraper sends
     * Authorization: Bearer with obs.metrics.prometheus.token (or signs in as a viewer); public=true (read at start)
     * opens it to anyone who can reach the port.
     */
    public static class Prometheus extends Toggle {
        /** Shortest scrape token accepted. */
        public static final int MIN_TOKEN = MIN_TOKEN_LENGTH;
        private boolean open;
        private String token;

        public Prometheus() { super(true); }
        public boolean isPublic() { return open; }
        public void setPublic(boolean open) { this.open = open; }
        public String getToken() { return token; }
        public void setToken(String token) { this.token = token; }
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
        public static final List<String> PASSWORD_POLICIES = List.of("lite", "secure", "sso");
        /** The built-in admin account; the other people are named users (Users and permissions). */
        private Account admin = new Account("admin");
        /** obs.security.viewer.* of an older settings file: no longer used (add a named user with the viewer role); the configuration check says so. */
        private Account viewer = new Account(null);
        /** obs.security.operator.* of an older settings file: no longer used (add a named user with the operator role); the configuration check says so. */
        private Account operator = new Account(null);
        /**
         * Permissions per role and screen area that differ from the defaults: role id (admin, operator, viewer) to
         * area id (overview, config-envs...) to rw, ro or hidden. See access/Permissions.
         */
        private Map<String, Map<String, String>> permissions = new LinkedHashMap<>();
        /**
         * The rules for the passwords people choose: lite (default: any password), secure (12 characters or more, with
         * letters, digits and a special character, without the user name) or sso (named users sign in with single
         * sign-on only; the built-in admin account keeps its password). A password an administrator sets for a named user
         * may be simple: the person replaces it with one that follows the rules at their next sign-in. A change of the
         * rules applies to the passwords chosen from then on: nobody is asked to change a password they already have.
         */
        private String passwordPolicy = "lite";
        /**
         * The built-in accounts (the admin account and the named users) on or off (obs.security.built-in.enabled): off
         * means single sign-on only. It applies only while single sign-on is on, so nobody is locked out.
         */
        private BuiltIn builtIn = new BuiltIn();
        /** Single sign-on with OIDC or SAML 2.0 (obs.security.sso.*). Applied at start. */
        private Sso sso = new Sso();
        {
            sso.builtIn = builtIn;
        }
        /** Sites allowed to show the dashboard in a frame (obs.security.embed.*). */
        private Embed embed = new Embed();

        public Account getAdmin() { return admin; }
        public void setAdmin(Account admin) { this.admin = admin; }
        public Account getViewer() { return viewer; }
        public void setViewer(Account viewer) { this.viewer = viewer; }
        public Account getOperator() { return operator; }
        public void setOperator(Account operator) { this.operator = operator; }
        public String getPasswordPolicy() { return passwordPolicy; }
        public void setPasswordPolicy(String passwordPolicy) { this.passwordPolicy = passwordPolicy; }
        /** lite, secure or sso (lower case); anything else is lite. */
        public String effectivePasswordPolicy() {
            String p = passwordPolicy == null ? "" : passwordPolicy.trim().toLowerCase(Locale.ROOT);
            return PASSWORD_POLICIES.contains(p) ? p : "lite";
        }
        public Map<String, Map<String, String>> getPermissions() { return permissions; }
        public void setPermissions(Map<String, Map<String, String>> permissions) { this.permissions = permissions; }
        public Sso getSso() { return sso; }
        public void setSso(Sso sso) { this.sso = sso; sso.builtIn = builtIn; }
        public BuiltIn getBuiltIn() { return builtIn; }
        public void setBuiltIn(BuiltIn builtIn) { this.builtIn = builtIn; sso.builtIn = builtIn; }
        public Embed getEmbed() { return embed; }
        public void setEmbed(Embed embed) { this.embed = embed; }
    }

    /**
     * Other web applications (an EBX perspective or UI service, a portal) allowed to show the dashboard in an iframe.
     * Blank (default): no other site may frame it. The list applies at once; cross-site applies at the next start.
     */
    /** obs.security.built-in.*: the built-in accounts (admin and named users) on or off. */
    public static class BuiltIn {
        /** true (default): the admin account and named users may sign in; false: single sign-on only, while it is on */
        private boolean enabled = true;

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }
    }

    public static class Embed {
        /** one site: optional http(s)://, optional *. for its sub-domains, a host name, an optional :port or :* */
        private static final Pattern SITE = Pattern.compile(
                "(?i)(https?://)?(\\*\\.)?[a-z0-9]([a-z0-9-]*[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)*(:([0-9]{1,5}|\\*))?");

        /** sites allowed to frame the dashboard, comma or space separated, for example https://ebx.mycompany.com:8443 */
        private String allowedSites;
        /**
         * true when one of those sites is on another domain than this service (not just another port or sub-domain):
         * the sign-in cookie is then also sent inside their frame (SameSite=None and Secure, so this service needs HTTPS).
         */
        private boolean crossSite;

        public String getAllowedSites() { return allowedSites; }
        public void setAllowedSites(String allowedSites) { this.allowedSites = allowedSites; }
        public boolean isCrossSite() { return crossSite; }
        public void setCrossSite(boolean crossSite) { this.crossSite = crossSite; }

        /** The allowed sites that are well formed, without a trailing slash; the others are left out. */
        public List<String> sites() {
            return entries().stream().filter(e -> SITE.matcher(e).matches()).toList();
        }

        /** The entries that are not a site (left out, and reported by the configuration check). */
        public List<String> invalidSites() {
            return entries().stream().filter(e -> !SITE.matcher(e).matches()).toList();
        }

        private List<String> entries() {
            if (allowedSites == null || allowedSites.isBlank()) {
                return List.of();
            }
            List<String> out = new ArrayList<>();
            for (String e : allowedSites.trim().split("[,;\\s]+")) {
                String t = e.endsWith("/") ? e.substring(0, e.length() - 1) : e;
                if (!t.isEmpty()) {
                    out.add(t);
                }
            }
            return out;
        }
    }

    /**
     * Single sign-on: people sign in with the company identity provider (Microsoft Entra ID, Okta, Ping, ADFS,
     * Keycloak, Google...) instead of, or as well as, the built-in admin and viewer accounts. Their groups decide
     * their role.
     *
     * <p>Two steps: the identity provider (type and its settings) is loaded at start, so an administrator can test a
     * sign-in; single sign-on is then switched on with enabled=true, which applies at once.
     */
    public static class Sso {
        public static final List<String> DIRECT = List.of("any", "local", "off");
        public static final List<String> TYPES = List.of("none", "oidc", "saml2");
        /** Group claims and attributes looked at when groups-attribute is not set (OIDC, Entra ID, ADFS, Okta, Ping, AWS Cognito, LDAP-style). */
        public static final String DEFAULT_GROUP_ATTRIBUTES = "groups,roles,memberOf,cognito:groups,"
                + "http://schemas.microsoft.com/ws/2008/06/identity/claims/groups,http://schemas.microsoft.com/ws/2008/06/identity/claims/role,"
                + "http://schemas.xmlsoap.org/claims/Group";

        /** none (default: built-in accounts only), oidc or saml2 */
        private String type = "none";
        /** text of the sign-in choice, for example "Sign in with Microsoft" */
        private String label;
        /** claim or attribute names holding the user's groups or roles, comma separated */
        private String groupsAttribute;
        /** groups (names or ids) whose members are administrators, comma separated */
        private String adminGroups;
        /** groups whose members may view, comma separated */
        private String viewerGroups;
        /** login ids (user names or e-mail addresses) that are administrators, comma separated */
        private String adminUsers;
        /** login ids that may view, comma separated; * = everyone who signs in. Nobody else gets in. */
        private String viewerUsers;
        /** login ids that are operators (control plane), comma separated */
        private String operatorUsers;
        /** groups whose members are operators, comma separated */
        private String operatorGroups;
        /** single sign-on is in use (after a successful test sign-in); false = loaded for testing only */
        private boolean enabled;
        /**
         * Direct sign-in with the built-in admin and viewer accounts while single sign-on is on: any (default, from
         * anywhere, also for scripts and monitoring tools), local (from this machine only) or off.
         */
        private String directAccess = "any";
        /**
         * The identity provider's sign-out address. After Sign out, people who signed in with single sign-on are sent
         * there, so the company sign-in ends too; {return} = this service's signed-out page and {id_token} = the OIDC ID
         * token (most providers want it as id_token_hint), both filled in URL-encoded. Empty: only this service's
         * session ends.
         */
        private String logoutUrl;
        private Oidc oidc = new Oidc();
        private Saml2 saml2 = new Saml2();
        /** obs.security.built-in.* of the same file, linked by {@link Security} (not a setting of its own here) */
        private BuiltIn builtIn = new BuiltIn();

        public String effectiveType() {
            String t = type == null ? "" : type.trim().toLowerCase(Locale.ROOT);
            if (t.equals("saml") || t.equals("saml-2") || t.equals("saml2.0")) {
                return "saml2";
            }
            if (t.equals("oauth2") || t.equals("openid") || t.equals("openid-connect")) {
                return "oidc";
            }
            return TYPES.contains(t) ? t : "none";
        }
        /** an identity provider is configured (loaded at start, so it can be tested) */
        public boolean configured() { return !"none".equals(effectiveType()); }
        /** single sign-on is configured and switched on */
        public boolean active() { return configured() && enabled; }
        /** The built-in accounts are on (obs.security.built-in.enabled, true by default). */
        public boolean builtInEnabled() { return builtIn.isEnabled(); }
        /** Direct sign-in while single sign-on is on: off when the built-in accounts are off, else direct-access. */
        public String effectiveDirectAccess() {
            if (!builtIn.isEnabled()) {
                return "off";
            }
            String d = directAccess == null ? "" : directAccess.trim().toLowerCase(Locale.ROOT);
            if (d.equals("localhost") || d.equals("this-machine")) {
                return "local";
            }
            if (d.equals("none") || d.equals("false") || d.equals("no")) {
                return "off";
            }
            return DIRECT.contains(d) ? d : "any";
        }

        public String getType() { return type; }
        public void setType(String type) { this.type = type; }
        public String getLabel() { return label; }
        public void setLabel(String label) { this.label = label; }
        public String getGroupsAttribute() { return groupsAttribute; }
        public void setGroupsAttribute(String groupsAttribute) { this.groupsAttribute = groupsAttribute; }
        public String getAdminGroups() { return adminGroups; }
        public void setAdminGroups(String adminGroups) { this.adminGroups = adminGroups; }
        public String getViewerGroups() { return viewerGroups; }
        public void setViewerGroups(String viewerGroups) { this.viewerGroups = viewerGroups; }
        public String getViewerUsers() { return viewerUsers; }
        public void setViewerUsers(String viewerUsers) { this.viewerUsers = viewerUsers; }
        public String getAdminUsers() { return adminUsers; }
        public String getOperatorUsers() { return operatorUsers; }
        public void setOperatorUsers(String operatorUsers) { this.operatorUsers = operatorUsers; }
        public String getOperatorGroups() { return operatorGroups; }
        public void setOperatorGroups(String operatorGroups) { this.operatorGroups = operatorGroups; }
        public void setAdminUsers(String adminUsers) { this.adminUsers = adminUsers; }
        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }
        public String getDirectAccess() { return directAccess; }
        public void setDirectAccess(String directAccess) { this.directAccess = directAccess; }
        public String getLogoutUrl() { return logoutUrl; }
        public void setLogoutUrl(String logoutUrl) { this.logoutUrl = logoutUrl == null || logoutUrl.isBlank() ? null : logoutUrl.trim(); }
        public Oidc getOidc() { return oidc; }
        public void setOidc(Oidc oidc) { this.oidc = oidc; }
        public Saml2 getSaml2() { return saml2; }
        public void setSaml2(Saml2 saml2) { this.saml2 = saml2; }
    }

    /** OpenID Connect: the provider is found from its issuer URL (/.well-known/openid-configuration). */
    public static class Oidc {
        /** for example https://login.microsoftonline.com/<tenant id>/v2.0 or https://<company>.okta.com */
        private String issuerUri;
        private String clientId;
        /** a secret like any password: ENC(...), env:, file: or vault: */
        private String clientSecret;
        private String scopes = "openid,profile,email";
        /**
         * claim used as the login id on screens, in events and in the role lists; when the provider does not send it, the
         * first of preferred_username, email, upn, cognito:username and sub is used
         */
        private String usernameClaim = "preferred_username";

        public String getIssuerUri() { return issuerUri; }
        public void setIssuerUri(String issuerUri) { this.issuerUri = issuerUri; }
        public String getClientId() { return clientId; }
        public void setClientId(String clientId) { this.clientId = clientId; }
        public String getClientSecret() { return clientSecret; }
        public void setClientSecret(String clientSecret) { this.clientSecret = clientSecret; }
        public String getScopes() { return scopes; }
        public void setScopes(String scopes) { this.scopes = scopes; }
        public String getUsernameClaim() { return usernameClaim; }
        public void setUsernameClaim(String usernameClaim) { this.usernameClaim = usernameClaim; }
    }

    /** SAML 2.0: the identity provider is read from its metadata (URL or file). */
    public static class Saml2 {
        /** the identity provider's metadata: https://... or file:C:/path/idp-metadata.xml */
        private String idpMetadataUri;
        /** this service's entity id; default <address>/saml2/service-provider-metadata/sso */
        private String entityId;
        /** optional, to sign the requests: PEM private key and certificate files */
        private String signingKeyFile;
        private String signingCertificateFile;

        public String getIdpMetadataUri() { return idpMetadataUri; }
        public void setIdpMetadataUri(String idpMetadataUri) { this.idpMetadataUri = idpMetadataUri; }
        public String getEntityId() { return entityId; }
        public void setEntityId(String entityId) { this.entityId = entityId; }
        public String getSigningKeyFile() { return signingKeyFile; }
        public void setSigningKeyFile(String v) { this.signingKeyFile = v; }
        public String getSigningCertificateFile() { return signingCertificateFile; }
        public void setSigningCertificateFile(String v) { this.signingCertificateFile = v; }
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

    public static class Diagnostics {
        /** a log archive is deleted this long after it is ready (downloaded or not) */
        private Duration logArchiveKeep = Duration.ofHours(24);
        /** the longest period one log archive may cover, in days */
        private int logArchiveMaxDays = 31;

        public Duration getLogArchiveKeep() { return logArchiveKeep; }
        public void setLogArchiveKeep(Duration v) { this.logArchiveKeep = v; }
        public int getLogArchiveMaxDays() { return logArchiveMaxDays; }
        public void setLogArchiveMaxDays(int v) { this.logArchiveMaxDays = v; }
    }

    public static class Store {
        private Duration retention = Duration.ofDays(30);
        /** the audit trail (sign-ins and changes) is kept this long, at least as long as the history */
        private Duration auditRetention = Duration.ofDays(365);
        /** raw samples are kept this long, then rolled up to one-minute averages */
        private Duration rawRetention = Duration.ofHours(48);
        /** DuckDB memory ceiling, e.g. 512MB or 2GB */
        private String memoryLimit = "512MB";
        /** buffered rows written in one batch at most every flush interval */
        private Duration flushInterval = Duration.ofSeconds(1);
        /** rows held in memory while waiting for the writer; beyond this the oldest samples are dropped */
        private int maxBuffered = 200_000;

        public Duration getRetention() { return retention; }
        public void setRetention(Duration retention) { this.retention = retention; }
        public Duration getAuditRetention() { return auditRetention; }
        public void setAuditRetention(Duration v) { this.auditRetention = v; }
        public Duration getRawRetention() { return rawRetention; }
        public void setRawRetention(Duration v) { this.rawRetention = v; }
        public String getMemoryLimit() { return memoryLimit; }
        public void setMemoryLimit(String v) { this.memoryLimit = v; }
        public Duration getFlushInterval() { return flushInterval; }
        public void setFlushInterval(Duration v) { this.flushInterval = v; }
        public int getMaxBuffered() { return maxBuffered; }
        public void setMaxBuffered(int v) { this.maxBuffered = v; }
    }

    /** Folders under obs.home, in one place so every part of the service agrees. */
    public Path homeDir() {
        return Path.of(home == null || home.isBlank() ? "./observability-data" : home).toAbsolutePath().normalize();
    }

    public Path dataDir() {
        return homeDir().resolve("data");
    }

    public Path logsDir() {
        return homeDir().resolve("logs");
    }

    public Path secretsDir() {
        return homeDir().resolve("secrets");
    }

    public static class Server {
        /** The path of the dashboard when obs.server.context-path is not set. */
        public static final String DEFAULT_CONTEXT_PATH = "/ebx-observability";
        private int port = 48090;
        /** network address to listen on; blank = all addresses */
        private String address;
        /**
         * The path the dashboard is served under (restart): /ebx-observability by default, so it sits next to EBX's own
         * paths behind a reverse proxy or on a shared host. Blank or / = the root of its port.
         */
        private String contextPath = DEFAULT_CONTEXT_PATH;
        private Http http = new Http();
        private Https https = new Https();
        /**
         * Reverse proxies in front of this service (comma-separated IP addresses, read at start). Only from these is
         * the client address taken from X-Forwarded-For (and https from X-Forwarded-Proto); empty: no proxy is trusted,
         * and a request relayed by one is never taken as coming from this machine.
         */
        private String trustedProxies;
        /**
         * The address people use to open this service (https://observability.company.com), for the links in alert
         * messages; blank = messages have no links.
         */
        private String publicUrl;

        public String getPublicUrl() { return publicUrl; }
        public void setPublicUrl(String publicUrl) { this.publicUrl = publicUrl; }

        /** The trusted proxy addresses; the invalid ones are left out (ConfigValidator reports them). */
        public List<String> trustedProxyList() {
            List<String> out = new ArrayList<>();
            if (trustedProxies != null) {
                for (String s : trustedProxies.split(",")) {
                    String a = s.trim();
                    if (!a.isEmpty() && ipLiteral(a)) {
                        out.add(a);
                    }
                }
            }
            return out;
        }

        /** An IPv4 or IPv6 address written as numbers (no host name: it would be looked up). */
        public static boolean ipLiteral(String a) {
            return a.matches("\\d{1,3}(\\.\\d{1,3}){3}") && Arrays.stream(a.split("\\.")).allMatch(p -> Integer.parseInt(p) <= 255)
                    || a.matches("[0-9A-Fa-f:]+") && a.contains(":");
        }

        public String getTrustedProxies() { return trustedProxies; }
        public void setTrustedProxies(String trustedProxies) { this.trustedProxies = trustedProxies; }
        public int getPort() { return port; }
        public void setPort(int port) { this.port = port; }
        public String getAddress() { return address; }
        public void setAddress(String address) { this.address = address; }
        public String getContextPath() { return contextPath; }
        public void setContextPath(String contextPath) { this.contextPath = contextPath; }

        /** The context path as the web server takes it: "" for the root, else /a or /a/b; null when it is not valid. */
        public static String cleanContextPath(String path) {
            String s = path == null ? "" : path.trim();
            if (!s.startsWith("/")) {
                s = "/" + s;
            }
            while (s.endsWith("/")) {
                s = s.substring(0, s.length() - 1);
            }
            if (s.isEmpty()) {
                return "";
            }
            return s.matches("(/[A-Za-z0-9_~-][A-Za-z0-9._~-]*)+") ? s : null;
        }
        public Http getHttp() { return http; }
        public void setHttp(Http http) { this.http = http; }
        public Https getHttps() { return https; }
        public void setHttps(Https https) { this.https = https; }
    }

    public static class Http {
        /** false = HTTPS only (the dashboard then listens on obs.server.https.port alone) */
        private boolean enabled = true;

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }
    }

    public static class Https {
        private boolean enabled;
        private int port = 8443;
        private String keyStore;
        private String keyStorePassword;
        private String keyStoreType = "PKCS12";
        private String keyAlias;
        /** send browsers that use HTTP to the HTTPS address */
        private boolean redirectHttp;

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }
        public int getPort() { return port; }
        public void setPort(int port) { this.port = port; }
        public String getKeyStore() { return keyStore; }
        public void setKeyStore(String keyStore) { this.keyStore = keyStore; }
        public String getKeyStorePassword() { return keyStorePassword; }
        public void setKeyStorePassword(String v) { this.keyStorePassword = v; }
        public String getKeyStoreType() { return keyStoreType; }
        public void setKeyStoreType(String v) { this.keyStoreType = v; }
        public String getKeyAlias() { return keyAlias; }
        public void setKeyAlias(String keyAlias) { this.keyAlias = keyAlias; }
        public boolean isRedirectHttp() { return redirectHttp; }
        public void setRedirectHttp(boolean redirectHttp) { this.redirectHttp = redirectHttp; }
    }

    /**
     * The service log, one file (obs.home/logs/ebx-data-observability.log) that rolls over at max-file-size.
     * level: off (default: errors only), info (start-up, every alert sent and why, shut-down; warnings) or debug
     * (also each check of each environment).
     */
    public static class Logging {
        private String level = "off";
        private int keepDays = 14;
        private String maxFileSize = "100MB";
        private String maxTotalSize = "1GB";

        public String getLevel() { return level; }
        public void setLevel(String level) { this.level = level; }
        public int getKeepDays() { return keepDays; }
        public void setKeepDays(int keepDays) { this.keepDays = keepDays; }
        public String getMaxFileSize() { return maxFileSize; }
        public void setMaxFileSize(String v) { this.maxFileSize = v; }
        public String getMaxTotalSize() { return maxTotalSize; }
        public void setMaxTotalSize(String v) { this.maxTotalSize = v; }
    }

    /**
     * How passwords are kept in the settings file: always encrypted. A typed password is stored as ENC(...)
     * (AES-256-GCM) with the master key, a plain one found in the file is encrypted at start, and plain text is never
     * used. The master key is never in this file: by default (master-key empty, or env:OBS_MASTER_KEY when that
     * variable is not set) it is obs.home/secrets/master.key, created at the first start, readable by the service's
     * account only.
     */
    public static class Secrets {
        /** The old default of master-key: the OBS_MASTER_KEY variable, else the key file of obs.home. */
        public static final String AUTOMATIC_KEY = "env:OBS_MASTER_KEY";
        /** obs.secrets.mode of an older settings file: no longer used (passwords are always encrypted); the configuration check says so. */
        private String mode;
        private String masterKey;

        /** The master key is the default one: the OBS_MASTER_KEY variable, else obs.home/secrets/master.key. */
        public static boolean automaticKey(String ref) {
            return ref == null || ref.isBlank() || AUTOMATIC_KEY.equals(ref.trim());
        }
        public String getMode() { return mode; }
        public void setMode(String mode) { this.mode = mode; }
        public String getMasterKey() { return masterKey; }
        public void setMasterKey(String masterKey) { this.masterKey = masterKey; }
    }

    public static class Thresholds {
        /**
         * standard: the limits of Configuration > Monitoring at their recommended defaults (the values written below
         * them are kept, unused); advanced: as written. Not set: as written (settings from before the two modes).
         */
        private String mode;
        private Duration dbSlow = Duration.ofMillis(500);
        private long heartbeatSlowMs = 1000;
        private int logErrors = 5;
        private int heapWarningPercent = 85;
        private int heapCriticalPercent = 95;
        private int gcTimePercent = 10;
        private int tomcatThreadsPercent = 90;
        private int http5xxPercent = 5;
        private int httpMinRequests = 20;
        /** a check that takes longer than this is reported (and slow EBX answers are flagged) */
        private Duration slowCheck = Duration.ofSeconds(10);
        /**
         * How long EBX may take to start. While EBX does not answer and its JVM (read over JMX) started less than this
         * ago, the environment shows STARTING instead of a critical "down" alert. Needs JMX; 0 turns it off.
         */
        private Duration startupGrace = Duration.ofMinutes(10);
        /** Disk of the EBX repository or log folder in use: warning, then critical, at this percentage. */
        private int diskWarningPercent = 85;
        private int diskCriticalPercent = 95;
        /** Reading the test file straight from the disk (not from memory) slower than this counts as slow. */
        private Duration diskReadSlow = Duration.ofMillis(2);
        /** Writing the test file and forcing it to the disk slower than this counts as slow. */
        private Duration diskWriteSlow = Duration.ofMillis(10);
        /** How often the disks are checked (not at every check: once a minute is enough for space and latency). */
        private Duration diskInterval = Duration.ofMinutes(1);
        /** An enterprise EBX license with this many days left or fewer raises a warning (read from kernel.log). */
        private int licenseWarningDays = 180;
        /** An enterprise EBX license with this many days left or fewer raises a critical alert (expired: always critical). */
        private int licenseCriticalDays = 60;
        /** An evaluation or trial EBX license with this many days left or fewer raises a warning. */
        private int licenseTrialWarningDays = 15;
        /** An evaluation or trial EBX license with this many days left or fewer raises a critical alert. */
        private int licenseTrialCriticalDays = 7;
        /**
         * A request thread waiting this long for the repository database, a lock or an outside call is stuck: an alert.
         * Requests busy on other work, and EBX's own threads, are shown for information only. Needs JMX.
         */
        private Duration stuckThreadAfter = Duration.ofMinutes(5);
        /**
         * Code expected to keep a request busy for long, as package or class prefixes (comma-separated), on top of the EBX
         * add-ons (com.orchestranetworks.addon., always expected): a request running it is never taken for stuck.
         */
        private String expectedLongWork = "";
        /** A database connection idle in an open transaction for longer than this raises a warning (it holds locks). */
        private Duration idleInTransactionAfter = Duration.ofMinutes(10);
        /** A database connection unused for longer than this is stale: the pool keeps more than EBX needs. */
        private Duration staleConnectionAfter = Duration.ofMinutes(30);

        public Duration getStuckThreadAfter() { return stuckThreadAfter; }
        public void setStuckThreadAfter(Duration stuckThreadAfter) { this.stuckThreadAfter = stuckThreadAfter; }
        public String getExpectedLongWork() { return expectedLongWork; }
        public Duration getIdleInTransactionAfter() { return idleInTransactionAfter; }
        public void setIdleInTransactionAfter(Duration idleInTransactionAfter) { this.idleInTransactionAfter = idleInTransactionAfter; }
        public Duration getStaleConnectionAfter() { return staleConnectionAfter; }
        public void setStaleConnectionAfter(Duration staleConnectionAfter) { this.staleConnectionAfter = staleConnectionAfter; }
        public void setExpectedLongWork(String expectedLongWork) { this.expectedLongWork = expectedLongWork; }

        public Duration getStartupGrace() { return startupGrace; }
        public void setStartupGrace(Duration startupGrace) { this.startupGrace = startupGrace; }
        public int getDiskWarningPercent() { return diskWarningPercent; }
        public void setDiskWarningPercent(int v) { this.diskWarningPercent = v; }
        public int getDiskCriticalPercent() { return diskCriticalPercent; }
        public void setDiskCriticalPercent(int v) { this.diskCriticalPercent = v; }
        public Duration getDiskReadSlow() { return diskReadSlow; }
        public void setDiskReadSlow(Duration v) { this.diskReadSlow = v; }
        public Duration getDiskWriteSlow() { return diskWriteSlow; }
        public void setDiskWriteSlow(Duration v) { this.diskWriteSlow = v; }
        public Duration getDiskInterval() { return diskInterval; }
        public int getLicenseWarningDays() { return licenseWarningDays; }
        public void setLicenseWarningDays(int licenseWarningDays) { this.licenseWarningDays = licenseWarningDays; }
        public int getLicenseCriticalDays() { return licenseCriticalDays; }
        public int getLicenseTrialWarningDays() { return licenseTrialWarningDays; }
        public void setLicenseTrialWarningDays(int v) { this.licenseTrialWarningDays = v; }
        public int getLicenseTrialCriticalDays() { return licenseTrialCriticalDays; }
        public void setLicenseTrialCriticalDays(int v) { this.licenseTrialCriticalDays = v; }
        public void setLicenseCriticalDays(int licenseCriticalDays) { this.licenseCriticalDays = licenseCriticalDays; }
        public void setDiskInterval(Duration v) { this.diskInterval = v; }

        public Duration getSlowCheck() { return slowCheck; }
        public void setSlowCheck(Duration slowCheck) { this.slowCheck = slowCheck; }

        public int getHeapWarningPercent() { return heapWarningPercent; }
        public void setHeapWarningPercent(int v) { this.heapWarningPercent = v; }
        public int getHeapCriticalPercent() { return heapCriticalPercent; }
        public void setHeapCriticalPercent(int v) { this.heapCriticalPercent = v; }
        public int getGcTimePercent() { return gcTimePercent; }
        public void setGcTimePercent(int v) { this.gcTimePercent = v; }
        public int getTomcatThreadsPercent() { return tomcatThreadsPercent; }
        public void setTomcatThreadsPercent(int v) { this.tomcatThreadsPercent = v; }
        public int getHttp5xxPercent() { return http5xxPercent; }
        public void setHttp5xxPercent(int v) { this.http5xxPercent = v; }
        public int getHttpMinRequests() { return httpMinRequests; }
        public void setHttpMinRequests(int v) { this.httpMinRequests = v; }

        public String getMode() { return mode; }
        public void setMode(String mode) { this.mode = mode; }

        /** Whether the standard mode is chosen (the screen's limits at their defaults). */
        public boolean standard() {
            return "standard".equalsIgnoreCase(mode == null ? "" : mode.trim());
        }

        /** These limits with the ones of the Monitoring screen at their defaults, the others as written. */
        public Thresholds withScreenDefaults() {
            Thresholds d = new Thresholds();
            d.mode = mode;
            d.heartbeatSlowMs = heartbeatSlowMs;
            d.logErrors = logErrors;
            d.httpMinRequests = httpMinRequests;
            d.diskInterval = diskInterval;
            d.expectedLongWork = expectedLongWork;
            d.staleConnectionAfter = staleConnectionAfter;
            return d;
        }

        public Duration getDbSlow() { return dbSlow; }
        public void setDbSlow(Duration dbSlow) { this.dbSlow = dbSlow; }
        public long getHeartbeatSlowMs() { return heartbeatSlowMs; }
        public void setHeartbeatSlowMs(long heartbeatSlowMs) { this.heartbeatSlowMs = heartbeatSlowMs; }
        public int getLogErrors() { return logErrors; }
        public void setLogErrors(int logErrors) { this.logErrors = logErrors; }
    }

    // ------------------------------------------------------------------ Full edition
    /** obs.full.* : read only when obs.edition=full. */
    public static class Full {
        private FullDatabase database = new FullDatabase();
        private Archive archive = new Archive();
        private Oncall oncall = new Oncall();
        private FullJmx jmx = new FullJmx();

        public FullJmx getJmx() { return jmx; }
        public void setJmx(FullJmx jmx) { this.jmx = jmx; }
        private Integrations integrations = new Integrations();

        public FullDatabase getDatabase() { return database; }
        public void setDatabase(FullDatabase database) { this.database = database; }
        public Archive getArchive() { return archive; }
        public void setArchive(Archive archive) { this.archive = archive; }
        public Oncall getOncall() { return oncall; }
        public void setOncall(Oncall oncall) { this.oncall = oncall; }
        public Integrations getIntegrations() { return integrations; }
        public void setIntegrations(Integrations integrations) { this.integrations = integrations; }
    }

    /** Deeper repository checks per database type (connections, long queries, blocked sessions, size). */
    public static class FullDatabase {
        private boolean enabled = true;
        private Duration longQuery = Duration.ofMinutes(5);
        private int connectionsPercent = 80;
        private Duration interval = Duration.ofMinutes(5);
        /**
         * Space the database could give back (dead rows, unused pages), estimated from its own statistics with the
         * read-only account: how often, and from what size it is worth a note. The service never cleans anything itself.
         */
        private Duration reclaimInterval = Duration.ofHours(1);
        private int reclaimNoteMb = 1024;

        public Duration getReclaimInterval() { return reclaimInterval; }
        public void setReclaimInterval(Duration reclaimInterval) { this.reclaimInterval = reclaimInterval; }
        public int getReclaimNoteMb() { return reclaimNoteMb; }
        public void setReclaimNoteMb(int reclaimNoteMb) { this.reclaimNoteMb = reclaimNoteMb; }
        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }
        public Duration getLongQuery() { return longQuery; }
        public void setLongQuery(Duration longQuery) { this.longQuery = longQuery; }
        public int getConnectionsPercent() { return connectionsPercent; }
        public void setConnectionsPercent(int connectionsPercent) { this.connectionsPercent = connectionsPercent; }
        public Duration getInterval() { return interval; }
        public void setInterval(Duration interval) { this.interval = interval; }
    }


    /**
     * The disks of an environment (obs.instances[n].storage.*). The EBX repository folder is read from ebx.properties
     * (ebx.repository.directory) unless repository-dir names it; the log folder is log-dir. The disk test (on unless
     * write-test=false) writes, forces to disk, reads back and deletes a small file in a disk-test folder of its own
     * inside each of them, so each disk is timed separately; nothing else in EBX's folders is ever written.
     */
    public static class Storage {
        private String repositoryDir;
        private boolean writeTest = true;

        public String getRepositoryDir() { return repositoryDir; }
        public void setRepositoryDir(String repositoryDir) { this.repositoryDir = repositoryDir == null || repositoryDir.isBlank() ? null : repositoryDir.trim(); }
        public boolean isWriteTest() { return writeTest; }
        public void setWriteTest(boolean writeTest) { this.writeTest = writeTest; }
    }

    /** Copy of metrics, events and alerts in a database of choice (EBX-supported databases). */
    public static class Archive {
        private boolean enabled;
        private String url;
        private String user;
        private String password;
        private String tablePrefix = "OBS_";
        private Duration interval = Duration.ofMinutes(5);

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }
        public String getUrl() { return url; }
        public void setUrl(String url) { this.url = url; }
        public String getUser() { return user; }
        public void setUser(String user) { this.user = user; }
        public String getPassword() { return password; }
        public void setPassword(String password) { this.password = password; }
        public String getTablePrefix() { return tablePrefix; }
        public void setTablePrefix(String tablePrefix) { this.tablePrefix = tablePrefix; }
        public Duration getInterval() { return interval; }
        public void setInterval(Duration interval) { this.interval = interval; }
    }

    /** On-call tool for critical alerts. */
    public static class Oncall {
        /** none | pagerduty | opsgenie | servicenow */
        private String provider = "none";
        /** comma list of environments that page, or * */
        private String environments = "prod";
        private String pagerdutyRoutingKey;
        private String opsgenieApiKey;
        /** us | eu */
        private String opsgenieRegion = "us";
        private String servicenowUrl;
        private String servicenowUser;
        private String servicenowPassword;
        private String servicenowAssignmentGroup;

        public boolean pages(String environment) {
            if (environments == null || environments.isBlank() || environments.trim().equals("*")) {
                return true;
            }
            for (String e : environments.split(",")) {
                if (e.trim().equalsIgnoreCase(environment)) {
                    return true;
                }
            }
            return false;
        }

        public String getProvider() { return provider; }
        public void setProvider(String provider) { this.provider = provider; }
        public String getEnvironments() { return environments; }
        public void setEnvironments(String environments) { this.environments = environments; }
        public String getPagerdutyRoutingKey() { return pagerdutyRoutingKey; }
        public void setPagerdutyRoutingKey(String v) { this.pagerdutyRoutingKey = v; }
        public String getOpsgenieApiKey() { return opsgenieApiKey; }
        public void setOpsgenieApiKey(String v) { this.opsgenieApiKey = v; }
        public String getOpsgenieRegion() { return opsgenieRegion; }
        public void setOpsgenieRegion(String v) { this.opsgenieRegion = v; }
        public String getServicenowUrl() { return servicenowUrl; }
        public void setServicenowUrl(String v) { this.servicenowUrl = v; }
        public String getServicenowUser() { return servicenowUser; }
        public void setServicenowUser(String v) { this.servicenowUser = v; }
        public String getServicenowPassword() { return servicenowPassword; }
        public void setServicenowPassword(String v) { this.servicenowPassword = v; }
        public String getServicenowAssignmentGroup() { return servicenowAssignmentGroup; }
        public void setServicenowAssignmentGroup(String v) { this.servicenowAssignmentGroup = v; }
    }

    /** Full edition: detailed JMX (memory pools, collectors, classes, server requests, sessions, connection pools). */
    public static class FullJmx {
        private boolean enabled = true;
        private Duration interval = Duration.ofSeconds(30);

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }
        public Duration getInterval() { return interval; }
        public void setInterval(Duration interval) { this.interval = interval; }
    }

    /** Starts a standby EBX when the main one stays down (both editions). Never stops anything. */
    /**
     * Failover rules for all environments. Each environment's standby is in obs.instances[n].standby.*.
     */
    public static class Failover {
        private int afterFailures = 5;
        private Duration cooldown = Duration.ofMinutes(30);
        /** how long an activated standby has to own the repository before an alert says it did not */
        private Duration activationTimeout = Duration.ofMinutes(5);

        public int getAfterFailures() { return afterFailures; }
        public void setAfterFailures(int afterFailures) { this.afterFailures = afterFailures; }
        public Duration getCooldown() { return cooldown; }
        public void setCooldown(Duration cooldown) { this.cooldown = cooldown; }
        public Duration getActivationTimeout() { return activationTimeout; }
        public void setActivationTimeout(Duration activationTimeout) { this.activationTimeout = activationTimeout; }
    }

    /** Companion mode: send alerts as events to tools the customer already has. */
    public static class Integrations {
        private String datadogApiKey;
        private String datadogSite = "datadoghq.com";
        private String splunkHecUrl;
        private String splunkHecToken;

        public String getDatadogApiKey() { return datadogApiKey; }
        public void setDatadogApiKey(String v) { this.datadogApiKey = v; }
        public String getDatadogSite() { return datadogSite; }
        public void setDatadogSite(String v) { this.datadogSite = v; }
        public String getSplunkHecUrl() { return splunkHecUrl; }
        public void setSplunkHecUrl(String v) { this.splunkHecUrl = v; }
        public String getSplunkHecToken() { return splunkHecToken; }
        public void setSplunkHecToken(String v) { this.splunkHecToken = v; }
    }

    // ------------------------------------------------------------------
    public Full getFull() { return full; }
    public void setFull(Full full) { this.full = full; }
    public String getEdition() { return edition; }
    public void setEdition(String edition) { this.edition = edition; }
    public String getHome() { return home; }
    public void setHome(String home) { this.home = home; }
    public Duration getInterval() { return interval; }
    public Duration getDataInterval() { return dataInterval; }

    /** How often data health may run: these choices only (Configuration > Monitoring). */
    public static final List<Duration> DATA_INTERVALS = List.of(Duration.ofMinutes(1), Duration.ofMinutes(5), Duration.ofMinutes(30),
            Duration.ofHours(1), Duration.ofHours(6), Duration.ofHours(24));

    /** The choice as written in the settings file: 1m, 5m, 30m, 1h, 6h, 24h. */
    public static String dataIntervalText(Duration d) {
        long s = d.getSeconds();
        return s % 3600 == 0 ? (s / 3600) + "h" : (s / 60) + "m";
    }
    public void setDataInterval(Duration dataInterval) { this.dataInterval = dataInterval; }
    public Failover getFailover() { return failover; }
    public void setFailover(Failover failover) { this.failover = failover; }
    public void setInterval(Duration interval) { this.interval = interval; }
    public List<Instance> getInstances() { return instances; }
    public void setInstances(List<Instance> instances) { this.instances = instances; }
    public List<Check> getChecks() { return checks; }
    public void setChecks(List<Check> checks) { this.checks = checks; }
    public Map<String, EnvironmentPolicy> getEnvironments() { return environments; }
    public void setEnvironments(Map<String, EnvironmentPolicy> environments) { this.environments = environments; }
    public Alerts getAlerts() { return alerts; }
    public Notify getNotify() { return notify; }
    public List<NotifyOptions.Person> getPeople() { return people; }
    /** The people the sending uses: none in the standard notification settings. */
    public List<NotifyOptions.Person> peopleInUse() { return notify.advanced() ? people : List.of(); }
    public void setPeople(List<NotifyOptions.Person> people) { this.people = people; }
    public void setNotify(Notify notify) { this.notify = notify; }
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
    public ControlOptions getControl() { return control; }
    public void setControl(ControlOptions control) { this.control = control; }
    public void setSecurity(Security security) { this.security = security; }
    public Server getServer() { return server; }
    public void setServer(Server server) { this.server = server; }
    public Logging getLogging() { return logging; }
    public void setLogging(Logging logging) { this.logging = logging; }
    public Secrets getSecrets() { return secrets; }
    public void setSecrets(Secrets secrets) { this.secrets = secrets; }
    public int getWorkers() { return workers; }
    public void setWorkers(int workers) { this.workers = workers; }
    public Diagnostics getDiagnostics() { return diagnostics; }
    public void setDiagnostics(Diagnostics diagnostics) { this.diagnostics = diagnostics; }
    public Store getStore() { return store; }
    public void setStore(Store store) { this.store = store; }
    /** The limits as written in the settings file (Configuration > Monitoring shows and saves these). */
    public Thresholds getThresholds() { return thresholds; }

    /**
     * The limits the checks use: as written, or in standard mode the limits of the Monitoring screen at their defaults
     * (the settings that are not on that screen, such as expected-long-work, keep their values).
     */
    public Thresholds thresholdsInUse() {
        return thresholds.standard() ? thresholds.withScreenDefaults() : thresholds;
    }
    public void setThresholds(Thresholds thresholds) { this.thresholds = thresholds; }
}
