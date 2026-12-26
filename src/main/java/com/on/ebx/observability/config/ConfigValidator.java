package com.on.ebx.observability.config;

import com.on.ebx.observability.access.PasswordRules;
import com.on.ebx.observability.access.Permissions;
import com.on.ebx.observability.ebx.EbxTls;
import com.on.ebx.observability.logging.ServiceLog;
import com.on.ebx.observability.security.SsoState;
import com.on.ebx.observability.web.WebServerConfig;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * Checks the configuration and returns the warnings shown on every screen.
 * Nothing here stops the service; it tells people what will not work.
 */
@Component
public class ConfigValidator {

    public enum Level { ERROR, WARNING, INFO }

    public record Warning(Level level, String key, String message) { }

    private static final Set<String> ENVIRONMENTS = Set.of("dev", "test", "stage", "uat", "prod", "custom");

    private final SecretResolver secrets;
    private final SsoState sso;

    /** Outside the running service (the setup, tests): no identity provider loaded yet. */
    public ConfigValidator(SecretResolver secrets) {
        this(secrets, new SsoState());
    }

    @Autowired
    public ConfigValidator(SecretResolver secrets, SsoState sso) {
        this.secrets = secrets;
        this.sso = sso;
    }

    private record Memo(ObsConfig cfg, String loadError, long at, List<Warning> warnings) { }

    private volatile Memo memo;
    private volatile boolean encryptedMode;

    /**
     * Same as {@link #validate} for the live configuration, reused for a few seconds: the dashboard
     * asks for the warnings on every refresh of every open browser.
     */
    public List<Warning> validateCached(ObsConfig c, String loadError) {
        Memo m = memo;
        long now = System.currentTimeMillis();
        if (m != null && m.cfg() == c && Objects.equals(m.loadError(), loadError) && now - m.at() < 10_000) {
            return m.warnings();
        }
        List<Warning> w = List.copyOf(validate(c, loadError));
        memo = new Memo(c, loadError, now, w);
        return w;
    }

    /** Sites allowed to show the dashboard in a frame (obs.security.embed.*). */
    private static void embed(ObsConfig c, List<Warning> w) {
        ObsConfig.Embed e = c.getSecurity().getEmbed();
        String p = "obs.security.embed";
        for (String bad : e.invalidSites()) {
            w.add(new Warning(Level.WARNING, p + ".allowed-sites", "'" + bad + "' is not a site (for example https://ebx.mycompany.com:8443"
                    + " or https://*.mycompany.com); it is left out, so it cannot show the dashboard in a frame."));
        }
        if (e.isCrossSite() && e.sites().isEmpty()) {
            w.add(new Warning(Level.WARNING, p + ".cross-site", "Frames from another domain are on, but no site is allowed to show the dashboard "
                    + "in a frame: list it in " + p + ".allowed-sites."));
        }
        if (e.isCrossSite() && !c.getServer().getHttps().isEnabled()) {
            w.add(new Warning(Level.WARNING, p + ".cross-site", "A frame on another domain needs HTTPS: browsers send the sign-in cookie there "
                    + "only over HTTPS. Switch HTTPS on (Configuration > Server and storage) or serve the dashboard through an HTTPS proxy, or keep the sites on this service's domain."));
        }
    }

    public synchronized List<Warning> validate(ObsConfig c, String loadError) {
        encryptedMode = c.getSecrets().encrypted();
        List<Warning> w = new ArrayList<>();
        if (loadError != null) {
            w.add(new Warning(Level.ERROR, "file", loadError));
        }
        if (!ServiceLog.known(c.getLogging().getLevel())) {
            w.add(new Warning(Level.WARNING, "obs.logging.level", "Unknown service log level '" + c.getLogging().getLevel()
                    + "': use off (errors only), info or debug. Errors only until it is fixed."));
        }
        embed(c, w);
        if (!"lite".equalsIgnoreCase(c.getEdition()) && !"full".equalsIgnoreCase(c.getEdition())) {
            w.add(new Warning(Level.WARNING, "obs.edition", "Unknown edition '" + c.getEdition() + "'; use lite or full."));
        }
        if (c.getInstances().isEmpty()) {
            w.add(new Warning(Level.ERROR, "obs.instances", "No EBX environment is configured. Add one on the Configuration screen."));
        }

        Set<String> ids = new HashSet<>();
        for (int i = 0; i < c.getInstances().size(); i++) {
            ObsConfig.Instance in = c.getInstances().get(i);
            String p = "obs.instances[" + i + "]";
            if (in.getId() == null || in.getId().isBlank()) {
                w.add(new Warning(Level.ERROR, p + ".id", "Environment " + i + " has no id."));
            } else if (!ids.add(in.getId().toLowerCase())) {
                w.add(new Warning(Level.ERROR, p + ".id", "Duplicate environment id '" + in.getId() + "'."));
            }
            if (in.getEnvironment() == null || in.getEnvironment().isBlank()) {
                w.add(new Warning(Level.WARNING, p + ".environment", "Environment has no type; use dev, test, stage, uat, prod or your own label."));
            } else if (!ENVIRONMENTS.contains(in.getEnvironment().toLowerCase())) {
                w.add(new Warning(Level.INFO, p + ".environment", "'" + in.getEnvironment() + "' is a custom environment label; alert routing uses obs.environments."
                        + in.getEnvironment() + ".* if present, otherwise email."));
            }
            if (!validUrl(in.getBaseUrl())) {
                w.add(new Warning(Level.ERROR, p + ".base-url", "'" + in.getBaseUrl() + "' is not a valid http(s) URL."));
            }
            if (!in.isEnabled()) {
                w.add(new Warning(Level.INFO, p + ".enabled", "Environment '" + in.getId() + "' is disabled and not checked."));
                continue;
            }
            if (!in.getAlerting().active(Instant.now())) {
                ObsConfig.Alerting al = in.getAlerting();
                w.add(new Warning(Level.INFO, p + ".alerting.enabled", "Alerts of '" + in.displayName() + "' are switched off"
                        + (al.getOffBy() == null ? "" : " by " + al.getOffBy())
                        + (al.until() == null ? " until switched on again" : " until " + al.getOffUntil()) + "; it is still checked."));
            }
            // the EBX user is used by data health (EBX Data Observability) only
            checkSecret(w, p + ".password", in.getPassword(), in.getUser() != null && c.isFullEdition());
            if ("shared-folder".equalsIgnoreCase(in.getLogs())) {
                if (in.getLogDir() == null || !Files.isDirectory(Path.of(in.getLogDir()))) {
                    w.add(new Warning(Level.WARNING, p + ".log-dir", "Log folder not found: " + in.getLogDir() + ". Log checks are off for " + in.getId() + "."));
                }
            }
            ObsConfig.Database db = in.getDatabase();
            if (!ObsConfig.databaseMonitored(in)) {
                w.add(new Warning(Level.INFO, p + ".database.enabled", "Repository database of '" + in.getId() + "' is not monitored."));
                db = null;
            }
            if (db != null && "auto".equalsIgnoreCase(db.getSource())) {
                if (in.getEbxProperties() == null && db.getUrl() == null) {
                    w.add(new Warning(Level.INFO, p + ".database", "No ebx-properties path or database.url; the repository database ping is off for " + in.getId() + "."));
                } else if (in.getEbxProperties() != null) {
                    if (!Files.isReadable(Path.of(in.getEbxProperties()))) {
                        w.add(new Warning(Level.WARNING, p + ".ebx-properties", "Cannot read " + in.getEbxProperties() + "."));
                    } else {
                        try {
                            EbxPropertiesReader.Repository r = EbxPropertiesReader.read(in.getEbxProperties());
                            if (r.unsupported()) {
                                w.add(new Warning(Level.ERROR, p + ".database", "SAP HANA is not supported by this module."));
                            }
                        } catch (Exception e) {
                            w.add(new Warning(Level.WARNING, p + ".ebx-properties", "Cannot parse ebx.properties: " + e.getMessage()));
                        }
                    }
                }
            }
            if (db != null && !blank(db.getUrl()) && ConnectionRules.jdbcProblem(db.getUrl()) != null) {
                w.add(new Warning(Level.ERROR, p + ".database.url", ConnectionRules.jdbcProblem(db.getUrl())));
            }
            if (in.getServer() != null && in.getServer().getLogDir() != null && !Files.isDirectory(Path.of(in.getServer().getLogDir()))) {
                w.add(new Warning(Level.WARNING, p + ".server.log-dir", "Application server log folder not found: " + in.getServer().getLogDir() + "."));
            }
            storage(w, p, in);
            ObsConfig.Jmx jmx = in.getJmx();
            if (jmx != null && jmx.isEnabled()) {
                if (jmx.isLocal()) {
                    // local attach: nothing to validate here; the Test button and the dashboard show whether the JVM was found
                } else if (jmx.serviceUrl() == null) {
                    w.add(new Warning(Level.ERROR, p + ".jmx", "JMX is on but neither jmx.local=true, jmx.url nor jmx.port is set."));
                } else if (!jmx.serviceUrl().startsWith("service:jmx:")) {
                    w.add(new Warning(Level.ERROR, p + ".jmx.url", "JMX URL must look like service:jmx:rmi:///jndi/rmi://host:9010/jmxrmi (or service:jmx:remote+http://host:9990 for JBoss EAP / WildFly)."));
                }
                String jmxUrl = jmx.serviceUrl();
                if (jmxUrl != null && jmxUrl.startsWith("service:jmx:remote") && (jmx.getClientJar() == null || jmx.getClientJar().isBlank())) {
                    w.add(new Warning(Level.ERROR, p + ".jmx.client-jar", "A JBoss EAP / WildFly JMX URL (" + jmxUrl.substring(0, jmxUrl.indexOf("://") < 0 ? jmxUrl.length() : jmxUrl.indexOf("://"))
                            + ") needs jmx.client-jar: the server's bin/client/jboss-client.jar."));
                } else if (ConnectionRules.clientJarProblem(jmx.getClientJar()) != null) {
                    w.add(new Warning(Level.ERROR, p + ".jmx.client-jar", ConnectionRules.clientJarProblem(jmx.getClientJar())));
                }
                if (jmx.getPassword() != null) {
                    checkSecret(w, p + ".jmx.password", jmx.getPassword(), false);
                }
            } else if (jmx == null || !jmx.isEnabled()) {
                w.add(new Warning(Level.INFO, p + ".jmx.enabled", "Memory, GC and thread monitoring (JMX) is off for '" + in.getId() + "'."));
            }
            if (db != null && db.getPassword() != null) {
                checkSecret(w, p + ".database.password", db.getPassword(), false);
            }
            if ("prod".equalsIgnoreCase(in.getEnvironment()) && in.getBaseUrl() != null && in.getBaseUrl().startsWith("http://")
                    && !in.getBaseUrl().contains("localhost")) {
                w.add(new Warning(Level.WARNING, p + ".base-url", "Production environment '" + in.getId() + "' uses plain http; credentials travel unencrypted."));
            }
        }

        for (int i = 0; i < c.getChecks().size(); i++) {
            ObsConfig.Check ch = c.getChecks().get(i);
            String p = "obs.checks[" + i + "]";
            if (blank(ch.getDataspace()) || blank(ch.getDataset()) || blank(ch.getTable())) {
                w.add(new Warning(Level.ERROR, p, "Table check needs dataspace, dataset and table."));
            } else if (!ch.getTable().startsWith("/")) {
                w.add(new Warning(Level.WARNING, p + ".table", "Table path should start with /, for example /root/Customer."));
            }
            if (ch.getFreshness() == null && ch.getVolumeDeviation() == null && ch.getMaxRows() == null && ch.getMinRows() == null) {
                w.add(new Warning(Level.WARNING, p, "Table check has no freshness, volume-deviation, min-rows or max-rows; only the row count is recorded."));
            }
            if (ch.getInstances() != null && !ch.getInstances().trim().equals("*")) {
                for (String id : ch.getInstances().split(",")) {
                    if (!id.isBlank() && c.findInstance(id.trim()) == null) {
                        w.add(new Warning(Level.WARNING, p + ".instances", "Unknown environment '" + id.trim() + "'."));
                    }
                }
            }
        }

        // where alerts go: obs.notify when it has a destination, otherwise the older settings
        if (c.getNotify() == null || c.getNotify().getDestinations().isEmpty() && c.getNotify().getRoutes().isEmpty()) {
            boolean emailUsed = false;
            boolean webhookUsed = false;
            for (ObsConfig.Instance in : c.getInstances()) {
                if (!in.isEnabled()) {
                    continue;
                }
                ObsConfig.Channels ch = c.policyFor(in.getEnvironment()).getAlerts();
                String all = (ch.getCritical() + "," + ch.getWarning()).toLowerCase();
                emailUsed |= all.contains("email");
                webhookUsed |= all.contains("webhook");
            }
            if (emailUsed) {
                if (blank(c.getMail().getHost())) {
                    w.add(new Warning(Level.WARNING, "obs.mail.host", "Email alerts are on but no SMTP host is set."));
                }
                if (blank(c.getAlerts().getCritical().getEmail())) {
                    w.add(new Warning(Level.WARNING, "obs.alerts.critical.email", "No recipient for critical alerts."));
                }
                if (c.getMail().getPassword() != null && c.getMail().getUser() != null && !c.getMail().getUser().isBlank()) {
                    checkSecret(w, "obs.mail.password", c.getMail().getPassword(), false);
                }
            }
            if (webhookUsed) {
                String url = c.getAlerts().getWebhook().getUrl();
                if (blank(url)) {
                    w.add(new Warning(Level.WARNING, "obs.alerts.webhook.url", "Webhook alerts are on but no webhook URL is set."));
                } else if (SecretResolver.isReference(url) && !secrets.canResolve(url)) {
                    w.add(new Warning(Level.WARNING, "obs.alerts.webhook.url", "Cannot resolve " + url + "."));
                }
            }
        } else {
            validateNotify(c, w);
        }

        LocalDate today = LocalDate.now();
        for (int i = 0; i < c.getIgnore().size(); i++) {
            ObsConfig.IgnoreRule r = c.getIgnore().get(i);
            String p = "obs.ignore[" + i + "]";
            if (r.getMatch() == null || blank(r.getMatch().getText())) {
                w.add(new Warning(Level.ERROR, p + ".match.text", "Ignore rule has no text to match."));
                continue;
            }
            if ("regex".equalsIgnoreCase(r.getMatch().getType())) {
                try {
                    Pattern.compile(r.getMatch().getText());
                } catch (PatternSyntaxException e) {
                    w.add(new Warning(Level.ERROR, p + ".match.text", "Invalid regular expression: " + e.getDescription()));
                }
            }
            if (blank(r.getOwner()) || blank(r.getReason())) {
                w.add(new Warning(Level.WARNING, p, "Ignore rule needs an owner and a reason."));
            }
            if (blank(r.getExpires())) {
                w.add(new Warning(Level.WARNING, p + ".expires", "Ignore rule has no expiry date; it is not applied."));
            } else {
                try {
                    LocalDate exp = LocalDate.parse(r.getExpires().trim());
                    if (exp.isBefore(today)) {
                        w.add(new Warning(Level.WARNING, p + ".expires", "Ignore rule '" + r.getMatch().getText() + "' expired on " + exp + "; matching messages alert again."));
                    } else if (!exp.isAfter(today.plusDays(7))) {
                        w.add(new Warning(Level.INFO, p + ".expires", "Ignore rule '" + r.getMatch().getText() + "' expires on " + exp + "."));
                    }
                } catch (DateTimeParseException e) {
                    w.add(new Warning(Level.ERROR, p + ".expires", "Expiry must be a date like 2027-01-31."));
                }
            }
        }

        ObsConfig.Mcp mcp = c.getAi().getMcp();
        if (mcp.isEnabled()) {
            if (mcp.getTokens().isEmpty()) {
                // on by default: without a token it answers no one, which is not a problem to report loudly
                w.add(new Warning(Level.INFO, "obs.ai.mcp.tokens", "The MCP server is on, but no assistant has a token yet: add obs.ai.mcp.tokens[0].client and"
                        + " .token to let one connect (see AI assistants in the README)."));
            }
            for (int i = 0; i < mcp.getTokens().size(); i++) {
                checkToken(w, "obs.ai.mcp.tokens[" + i + "].token", mcp.getTokens().get(i).getToken(), "this assistant cannot connect");
            }
        }
        ObsConfig.Prometheus prom = c.getMetrics().getPrometheus();
        if (prom.isEnabled() && !prom.isPublic()) {
            if (blank(prom.getToken())) {
                w.add(new Warning(Level.INFO, "obs.metrics.prometheus.token", "Prometheus scraping needs a sign-in: set obs.metrics.prometheus.token "
                        + "(sent by the scraper as Authorization: Bearer), or let it sign in as a viewer."));
            } else {
                checkToken(w, "obs.metrics.prometheus.token", prom.getToken(), "Prometheus cannot scrape with it");
            }
        }
        validateLlm(w, "obs.ai.llm", c.getAi().getLlm());
        validateLlm(w, "obs.ai.backup", c.getAi().getBackup());
        if (c.getMetrics().getOtlp().isEnabled() && blank(c.getMetrics().getOtlp().getEndpoint())) {
            w.add(new Warning(Level.WARNING, "obs.metrics.otlp.endpoint", "OTLP export is on but no endpoint is set."));
        }
        validateFailover(c, w);
        validateFull(c, w);
        ObsConfig.Thresholds th = c.getThresholds();
        if (th.getDiskWarningPercent() <= 0 || th.getDiskCriticalPercent() > 100 || th.getDiskWarningPercent() > th.getDiskCriticalPercent()) {
            w.add(new Warning(Level.WARNING, "obs.thresholds.disk-warning-percent", "Disk limits must be 1 to 100 with the warning "
                    + "at or below the critical one (default 85 and 95)."));
        }
        if (th.getDiskReadSlow() == null || th.getDiskReadSlow().isNegative() || th.getDiskReadSlow().isZero()) {
            w.add(new Warning(Level.WARNING, "obs.thresholds.disk-read-slow", "The disk read limit must be above 0 (default 2ms)."));
        }
        if (th.getDiskWriteSlow() == null || th.getDiskWriteSlow().isNegative() || th.getDiskWriteSlow().isZero()) {
            w.add(new Warning(Level.WARNING, "obs.thresholds.disk-write-slow", "The disk write limit must be above 0 (default 10ms)."));
        }
        if (th.getMode() != null && !th.getMode().isBlank() && !List.of("standard", "advanced").contains(th.getMode().trim().toLowerCase(Locale.ROOT))) {
            w.add(new Warning(Level.WARNING, "obs.thresholds.mode", "Use standard or advanced; the limits are used as written."));
        }
        licenseDays(w, "obs.thresholds.license-warning-days", "Enterprise license", th.getLicenseWarningDays(), th.getLicenseCriticalDays(), "180 and 60");
        licenseDays(w, "obs.thresholds.license-trial-warning-days", "Evaluation or trial license", th.getLicenseTrialWarningDays(),
                th.getLicenseTrialCriticalDays(), "15 and 7");
        for (ObsConfig.Instance in : c.getInstances()) {
            LicenseLimits l = in.getLicense();
            if (l != null && l.configured()) {
                int[] ent = l.effective(th, false);
                int[] tri = l.effective(th, true);
                String p = "obs.instances[" + c.getInstances().indexOf(in) + "].license.";
                licenseDays(w, p + "warning-days", "Enterprise license of " + in.getId(), ent[0], ent[1], "the general limits");
                licenseDays(w, p + "trial-warning-days", "Evaluation or trial license of " + in.getId(), tri[0], tri[1], "the general limits");
            }
        }
        if (th.getStuckThreadAfter() == null || th.getStuckThreadAfter().toSeconds() < 60) {
            w.add(new Warning(Level.WARNING, "obs.thresholds.stuck-thread-after", "Stuck threads: the limit must be at least 1 minute (default 5m); "
                    + "threads are looked at once a minute."));
        }
        if (th.getIdleInTransactionAfter() == null || th.getIdleInTransactionAfter().toSeconds() < 60) {
            w.add(new Warning(Level.WARNING, "obs.thresholds.idle-in-transaction-after", "Idle transactions: the limit must be at least 1 minute (default 10m); "
                    + "connections are looked at once a minute."));
        }
        if (th.getStaleConnectionAfter() == null || th.getStaleConnectionAfter().toSeconds() < 60) {
            w.add(new Warning(Level.WARNING, "obs.thresholds.stale-connection-after", "Stale connections: the limit must be at least 1 minute (default 30m)."));
        }
        if (th.getDiskInterval() != null && th.getDiskInterval().toSeconds() < 10) {
            w.add(new Warning(Level.WARNING, "obs.thresholds.disk-interval", "The disks are checked more often than every 10 s; "
                    + "once a minute (1m) is enough for space and speed."));
        }
        Duration grace = c.getThresholds().getStartupGrace();
        if (grace != null && grace.isNegative()) {
            w.add(new Warning(Level.WARNING, "obs.thresholds.startup-grace", "The time allowed to start cannot be negative; "
                    + "use for example 10m, or 0 to turn Starting off."));
        } else if (grace != null && grace.compareTo(Duration.ofHours(1)) > 0) {
            w.add(new Warning(Level.WARNING, "obs.thresholds.startup-grace", "EBX is allowed " + grace.toMinutes()
                    + " minutes to start: an EBX that never finishes starting is reported that late. 10m to 30m is usual."));
        }
        if (c.getInterval() != null && c.getInterval().toMillis() < 2000) {
            w.add(new Warning(Level.WARNING, "obs.interval", "Platform checks run more often than every 2 s; this adds load on EBX."));
        }
        if (c.isFullEdition() && c.getDataInterval() != null && !ObsConfig.DATA_INTERVALS.contains(c.getDataInterval())) {
            w.add(new Warning(Level.WARNING, "obs.data-interval", "Data health every " + c.getDataInterval().toSeconds()
                    + " s is not one of the choices: use 1m, 5m, 30m, 1h, 6h or 24h (Configuration > Monitoring)."));
        }
        if (c.isFullEdition() && c.getDataInterval() != null) {
            // a freshness limit shorter than the interval is only noticed at the next check
            for (ObsConfig.Check k : c.getChecks()) {
                if (k.getFreshness() != null && k.getFreshness().compareTo(c.getDataInterval()) < 0) {
                    w.add(new Warning(Level.INFO, "obs.checks", "Data health runs every " + c.getDataInterval().toSeconds()
                            + " s, longer than the freshness limit of " + k.getTable() + ": a table that stops changing is noticed only at the next check."));
                    break;
                }
            }
        }
        if (!c.isFullEdition() && !c.getChecks().isEmpty()) {
            w.add(new Warning(Level.INFO, "obs.checks", "Business-critical data checks run only in EBX Data Observability (obs.edition=full)."));
        }
        for (Map.Entry<String, ObsConfig.EnvironmentPolicy> e : c.getEnvironments().entrySet()) {
            ObsConfig.Channels ch = e.getValue().getAlerts();
            for (String[] r : new String[][] {{"critical-email", ch.getCriticalEmail()}, {"warning-email", ch.getWarningEmail()}}) {
                if (!blank(r[1])) {
                    for (String addr : r[1].split(",")) {
                        if (!addr.trim().matches("[^@\\s]+@[^@\\s]+\\.[^@\\s]+")) {
                            w.add(new Warning(Level.ERROR, "obs.environments." + e.getKey() + ".alerts." + r[0], "'" + addr.trim() + "' is not an email address."));
                        }
                    }
                }
            }
        }
        String adminPwd = c.getSecurity().getAdmin().getPassword();
        if (adminPwd == null) {
            w.add(new Warning(Level.INFO, "obs.security.admin.password", "No admin password is configured; a one-time password was printed in the service log."));
        } else {
            checkSecret(w, "obs.security.admin.password", adminPwd, false);
            String pwd = secrets.resolve(adminPwd);
            String user = c.getSecurity().getAdmin().getUser() == null ? "admin" : c.getSecurity().getAdmin().getUser();
            if (pwd != null && (pwd.length() < 8 || pwd.equalsIgnoreCase(user))) {
                w.add(new Warning(Level.INFO, "obs.security.admin.password", "The admin password is simple, which is fine for testing; "
                        + "choose a longer one before others can reach this machine."));
            }
        }
        if (c.getSecurity().getViewer().getPassword() != null) {
            checkSecret(w, "obs.security.viewer.password", c.getSecurity().getViewer().getPassword(), false);
        }
        if (c.getSecurity().getOperator().getPassword() != null) {
            checkSecret(w, "obs.security.operator.password", c.getSecurity().getOperator().getPassword(), false);
        }
        String policy = c.getSecurity().getPasswordPolicy();
        if (policy != null && !ObsConfig.Security.PASSWORD_POLICIES.contains(policy.trim().toLowerCase(Locale.ROOT))) {
            w.add(new Warning(Level.WARNING, "obs.security.password-policy", "Unknown password rules '" + policy + "': use lite, secure or sso; lite is used."));
        } else if ("sso".equals(c.getSecurity().effectivePasswordPolicy()) && !c.getSecurity().getSso().active()) {
            w.add(new Warning(Level.WARNING, "obs.security.password-policy", "Password rules are single sign-on, but single sign-on is not on: "
                    + "named users cannot sign in until it is (the built-in accounts still can)."));
        }
        if (PasswordRules.SECURE.equals(c.getSecurity().effectivePasswordPolicy())) {
            ObsConfig.Security s = c.getSecurity();
            builtInRules(w, "obs.security.admin.password", s.getAdmin(), "admin");
            builtInRules(w, "obs.security.operator.password", s.getOperator(), "operator");
            builtInRules(w, "obs.security.viewer.password", s.getViewer(), "viewer");
        }
        Permissions.problems(c.getSecurity().getPermissions()).forEach((key, why) -> w.add(new Warning(Level.WARNING, key, why)));
        ControlChecks.validate(c, w);
        for (int i = 0; i < c.getControl().getActions().size(); i++) {
            checkSecret(w, "obs.control.actions[" + i + "].token", c.getControl().getActions().get(i).getToken(), false);
        }
        validateSecrets(c, w);
        validateServer(c, w);
        validateSso(c, w);
        return w;
    }

    /** Single sign-on: what each kind needs, and that someone can still administer the service. */
    private void validateSso(ObsConfig c, List<Warning> w) {
        ObsConfig.Sso s = c.getSecurity().getSso();
        String p = "obs.security.sso";
        String t = s.getType() == null ? "" : s.getType().trim().toLowerCase(Locale.ROOT);
        if (!t.isEmpty() && "none".equals(s.effectiveType()) && !t.equals("none")) {
            w.add(new Warning(Level.ERROR, p + ".type", "Unknown single sign-on '" + s.getType() + "': use none, oidc or saml2."));
            return;
        }
        if (!s.configured()) {
            return;
        }
        if ("oidc".equals(s.effectiveType())) {
            ObsConfig.Oidc o = s.getOidc();
            if (blank(o.getIssuerUri()) || !o.getIssuerUri().trim().matches("(?i)https?://\\S+")) {
                w.add(new Warning(Level.ERROR, p + ".oidc.issuer-uri", "OIDC needs the identity provider's issuer URL (https://...), for example "
                        + "https://login.microsoftonline.com/<tenant id>/v2.0. The service does not start without it."));
            }
            if (blank(o.getClientId())) {
                w.add(new Warning(Level.ERROR, p + ".oidc.client-id", "OIDC needs the client id this service was registered with."));
            }
            if (blank(o.getClientSecret())) {
                w.add(new Warning(Level.WARNING, p + ".oidc.client-secret", "No OIDC client secret: most identity providers require one for a web application."));
            } else {
                checkSecret(w, p + ".oidc.client-secret", o.getClientSecret(), false);
            }
        } else {
            ObsConfig.Saml2 sa = s.getSaml2();
            if (blank(sa.getIdpMetadataUri())) {
                w.add(new Warning(Level.ERROR, p + ".saml2.idp-metadata-uri", "SAML needs the identity provider's metadata: its URL, or the path of the "
                        + "downloaded XML file. The service does not start without it."));
            } else if (!sa.getIdpMetadataUri().trim().matches("(?i)(https?|classpath):.*")) {
                String path = sa.getIdpMetadataUri().trim().replaceFirst("(?i)^file:", "");
                if (!Files.isRegularFile(Path.of(path))) {
                    w.add(new Warning(Level.ERROR, p + ".saml2.idp-metadata-uri", "The identity provider metadata file was not found: " + path));
                }
            }
            if (blank(sa.getSigningKeyFile()) != blank(sa.getSigningCertificateFile())) {
                w.add(new Warning(Level.ERROR, p + ".saml2.signing-key-file", "To sign SAML requests, set both signing-key-file and signing-certificate-file."));
            }
            if (!c.getServer().getHttps().isEnabled()) {
                w.add(new Warning(Level.WARNING, p + ".type", "SAML sign-in needs HTTPS (the identity provider posts its answer back, and the session "
                        + "cookie is then Secure): turn HTTPS on in Server and storage, or put the service behind an HTTPS proxy. Plain HTTP works on localhost only."));
            }
        }
        String out = s.getLogoutUrl();
        if (out != null && !out.matches("(?i)https://[^\\s]+|http://(localhost|127\\.0\\.0\\.1)([:/][^\\s]*)?")) {
            w.add(new Warning(Level.WARNING, p + ".logout-url", "The identity provider's sign-out address must start with https:// "
                    + "(http:// only on localhost); Sign out ends only this service's session until it is fixed."));
        }
        boolean direct = !"off".equals(s.effectiveDirectAccess());
        if (blank(s.getAdminGroups()) && blank(s.getAdminUsers())) {
            w.add(new Warning(direct || !s.isEnabled() ? Level.WARNING : Level.ERROR, p + ".admin-users",
                    "No single sign-on login id is mapped to the admin role (admin-users, or admin-groups)"
                            + (direct ? ": only the built-in admin account can change settings." : ", and direct sign-in is off: nobody could change settings.")));
        }
        if (blank(s.getViewerUsers()) && blank(s.getViewerGroups()) && blank(s.getAdminUsers()) && blank(s.getAdminGroups())
                && blank(s.getOperatorUsers()) && blank(s.getOperatorGroups())) {
            w.add(new Warning(Level.WARNING, p + ".viewer-users", "No login id is mapped to the admin, operator or viewer role: everyone who signs in "
                    + "with single sign-on is told they are not authorized. List login ids in admin-users, operator-users or viewer-users (* = everyone may view)."));
        }
        if (!sso.loaded(s)) {
            w.add(new Warning(Level.INFO, p + ".type", "The identity provider settings changed: restart the service to load them, then test a sign-in "
                    + "(Configuration > Sign-in) before switching single sign-on on."));
        } else if (s.isEnabled() && !sso.tested()) {
            w.add(new Warning(Level.INFO, p + ".enabled", "Single sign-on is on without a test sign-in since this start."));
        }
    }

    private void validateFailover(ObsConfig c, List<Warning> w) {
        // each environment's own hot standby
        for (int i = 0; i < c.getInstances().size(); i++) {
            ObsConfig.Instance in = c.getInstances().get(i);
            ObsConfig.Standby sb = in.getStandby();
            String p = "obs.instances[" + i + "].standby";
            if (sb == null || sb.getMode() == null || sb.getMode().isBlank()) {
                continue;
            }
            if (!ObsConfig.Standby.MODES.contains(sb.getMode().trim().toLowerCase(Locale.ROOT))) {
                w.add(new Warning(Level.ERROR, p + ".mode", "Unknown standby mode '" + sb.getMode() + "' for " + in.getId() + ": use none or activate."));
                continue;
            }
            if (!sb.configured()) {
                continue;
            }
            checkStandby(w, p, in.getId(), sb.getUrl(), sb.getActivationKey());
            if (EbxTls.ANY.equalsIgnoreCase(String.valueOf(sb.getTlsCertificate()))) {
                w.add(new Warning(Level.WARNING, p + ".tls-certificate", "The standby of " + in.getId() + " is called over HTTPS without checking its certificate"
                        + " (tls-certificate=any): the activation key could reach whoever answers at that address. Trust its certificate instead"
                        + " (Failover > Test > Trust this certificate), or add it to Java's trust store."));
            } else if (sb.getTlsCertificate() != null && EbxTls.normalise(sb.getTlsCertificate()) == null) {
                w.add(new Warning(Level.ERROR, p + ".tls-certificate", "Standby of " + in.getId() + ": tls-certificate must be a SHA-256 fingerprint or any."));
            }
            String trig = sb.getTrigger() == null ? "" : sb.getTrigger().trim().toLowerCase(Locale.ROOT);
            if (!trig.isEmpty() && !trig.equals("auto") && !ObsConfig.Standby.TRIGGERS.contains(trig)) {
                w.add(new Warning(Level.ERROR, p + ".trigger", "Unknown failover trigger '" + sb.getTrigger() + "' for " + in.getId() + ": use manual or automatic."));
            }
            if (sb.automatic() && !ObsConfig.databaseMonitored(in)) {
                w.add(new Warning(Level.ERROR, p + ".trigger", "Automatic failover of " + in.getId() + " never starts: it needs the repository database "
                        + "(to see that it answers and that no EBX still holds the repository), which is not monitored. Monitor it, or choose Manual."));
            }
        }
    }

    private void checkStandby(List<Warning> w, String p, String id, String url, String key) {
        if (blank(url) || !url.trim().matches("(?i)https?://\\S+")) {
            w.add(new Warning(Level.ERROR, p + ".url", "The standby of " + id + " needs its activation URL (http:// or https://)."));
        }
        if (blank(key)) {
            w.add(new Warning(Level.ERROR, p + ".activation-key",
                    "The standby of " + id + " needs the activation key (ebx.repository.ownership.activationkey of its main EBX)."));
        } else {
            checkSecret(w, p + ".activation-key", key, false);
        }
    }

    private void validateFull(ObsConfig c, List<Warning> w) {
        ObsConfig.Full f = c.getFull();
        boolean anyFull = f.getArchive().isEnabled()
                || !"none".equalsIgnoreCase(f.getOncall().getProvider())
                || !blank(f.getIntegrations().getDatadogApiKey()) || !blank(f.getIntegrations().getSplunkHecUrl());
        if (!c.isFullEdition()) {
            if (anyFull) {
                w.add(new Warning(Level.INFO, "obs.edition", "Full-edition settings (obs.full.*) are present but ignored: obs.edition=lite."));
            }
            return;
        }
        ObsConfig.Archive a = f.getArchive();
        if (a.isEnabled()) {
            if (blank(a.getUrl()) || !a.getUrl().startsWith("jdbc:")) {
                w.add(new Warning(Level.ERROR, "obs.full.archive.url", "Archive is on but obs.full.archive.url is not a JDBC URL."));
            } else if (a.getUrl().toLowerCase().contains("sap")) {
                w.add(new Warning(Level.ERROR, "obs.full.archive.url", "SAP HANA is not supported."));
            } else if (ConnectionRules.jdbcProblem(a.getUrl()) != null) {
                w.add(new Warning(Level.ERROR, "obs.full.archive.url", ConnectionRules.jdbcProblem(a.getUrl())));
            }
            if (a.getPassword() != null) {
                checkSecret(w, "obs.full.archive.password", a.getPassword(), false);
            }
        }
        ObsConfig.Oncall oc = f.getOncall();
        String prov = oc.getProvider() == null ? "none" : oc.getProvider().toLowerCase();
        switch (prov) {
            case "none" -> { }
            case "pagerduty" -> requireSecret(w, "obs.full.oncall.pagerduty-routing-key", oc.getPagerdutyRoutingKey());
            case "opsgenie" -> requireSecret(w, "obs.full.oncall.opsgenie-api-key", oc.getOpsgenieApiKey());
            case "servicenow" -> {
                if (blank(oc.getServicenowUrl()) || blank(oc.getServicenowUser())) {
                    w.add(new Warning(Level.ERROR, "obs.full.oncall.servicenow-url", "ServiceNow needs servicenow-url and servicenow-user."));
                }
                requireSecret(w, "obs.full.oncall.servicenow-password", oc.getServicenowPassword());
            }
            default -> w.add(new Warning(Level.ERROR, "obs.full.oncall.provider", "On-call provider must be none, pagerduty, opsgenie or servicenow."));
        }
        if (!blank(f.getIntegrations().getDatadogApiKey())) {
            requireSecret(w, "obs.full.integrations.datadog-api-key", f.getIntegrations().getDatadogApiKey());
        }
        if (!blank(f.getIntegrations().getSplunkHecUrl())) {
            requireSecret(w, "obs.full.integrations.splunk-hec-token", f.getIntegrations().getSplunkHecToken());
        }
    }

    private void requireSecret(List<Warning> w, String key, String value) {
        if (blank(value)) {
            w.add(new Warning(Level.ERROR, key, key + " is required."));
        } else {
            checkSecret(w, key, value, true);
        }
    }

    /** A bearer token: set, resolvable and long enough ({@link ObsConfig#MIN_TOKEN_LENGTH}); a shorter one is not accepted. */
    private void checkToken(List<Warning> w, String key, String value, String effect) {
        if (blank(value)) {
            w.add(new Warning(Level.WARNING, key, "No token is set: " + effect + "."));
            return;
        }
        checkSecret(w, key, value, false);
        String t = secrets.resolve(value);
        if (t != null && t.trim().length() < ObsConfig.MIN_TOKEN_LENGTH) {
            w.add(new Warning(Level.ERROR, key, "Too short (" + t.trim().length() + " characters): a token needs at least " + ObsConfig.MIN_TOKEN_LENGTH
                    + " random characters, so " + effect + ". Make one with: openssl rand -base64 32"));
        }
    }

    /** One AI model's settings (the main one, obs.ai.llm, or the backup, obs.ai.backup). */
    private void validateLlm(List<Warning> w, String p, ObsConfig.Llm llm) {
        String provider = llm.getProvider() == null ? "none" : llm.getProvider().toLowerCase();
        if (!Set.of("anthropic", "openai", "azure-openai", "openai-compatible", "ollama", "none").contains(provider)) {
            w.add(new Warning(Level.ERROR, p + ".provider", "Unknown AI provider '" + llm.getProvider() + "'."));
        } else if (!provider.equals("none")) {
            if (blank(llm.getModel())) {
                w.add(new Warning(Level.WARNING, p + ".model", "AI provider is set but no model is named."));
            }
            if (!provider.equals("ollama") && !secrets.canResolve(llm.getApiKey())) {
                w.add(new Warning(Level.WARNING, p + ".api-key", p.equals("obs.ai.llm")
                        ? "Cannot resolve the AI API key; summaries fall back to the built-in text." : "Cannot resolve the API key of the backup model; it is not used."));
            }
            if ((provider.equals("azure-openai") || provider.equals("openai-compatible")) && blank(llm.getEndpoint())) {
                w.add(new Warning(Level.WARNING, p + ".endpoint", "This AI provider needs an endpoint (the enterprise gateway or Azure resource URL)."));
            }
            if (!blank(llm.getReasoningEffort()) && !ObsConfig.Llm.EFFORTS.contains(llm.getReasoningEffort().trim().toLowerCase())) {
                w.add(new Warning(Level.ERROR, p + ".reasoning-effort", "Unknown reasoning effort '" + llm.getReasoningEffort()
                        + "': use none, minimal, low, medium or high, or leave it empty."));
            }
            for (Map.Entry<String, String> h : llm.getHeaders().entrySet()) {
                if (SecretResolver.isReference(h.getValue()) && !secrets.canResolve(h.getValue())) {
                    w.add(new Warning(Level.WARNING, p + ".headers." + h.getKey(), "Cannot resolve " + h.getValue() + "."));
                }
            }
        }
    }

    /** The kinds of destination of obs.notify (notify/NotifyPlan.TYPES). */
    private static final Set<String> NOTIFY_TYPES = Set.of("email", "teams", "teams-legacy", "slack", "webhook");

    /**
     * obs.notify: each destination has a unique name without commas, a known type, and its addresses or its webhook;
     * the routes name destinations that exist. Email destinations need the mail server. No destination at all is fine
     * (alerts on the dashboard only), so it is not reported.
     */
    private void validateNotify(ObsConfig c, List<Warning> w) {
        Set<String> names = new HashSet<>();
        boolean emailUsed = false;
        List<ObsConfig.Destination> ds = c.getNotify().getDestinations();
        for (int i = 0; i < ds.size(); i++) {
            ObsConfig.Destination d = ds.get(i);
            String p = "obs.notify.destinations[" + i + "]";
            if (d == null || blank(d.getName())) {
                w.add(new Warning(Level.ERROR, p + ".name", "Give this destination a name; the routes use it."));
                continue;
            }
            if (d.getName().contains(",")) {
                w.add(new Warning(Level.ERROR, p + ".name", "'" + d.getName() + "': a name cannot hold a comma (commas separate names in the routes)."));
            }
            if (!names.add(d.getName().trim().toLowerCase(Locale.ROOT))) {
                w.add(new Warning(Level.ERROR, p + ".name", "Two destinations are named '" + d.getName().trim() + "': give each its own name."));
            }
            String type = blank(d.getType()) ? (blank(d.getTo()) ? "webhook" : "email") : d.getType().trim().toLowerCase(Locale.ROOT);
            if (!NOTIFY_TYPES.contains(type)) {
                w.add(new Warning(Level.ERROR, p + ".type", "Unknown type '" + d.getType() + "'; use email, teams, slack, webhook or teams-legacy."));
                continue;
            }
            if (type.equals("email")) {
                emailUsed = true;
                if (blank(d.getTo())) {
                    w.add(new Warning(Level.WARNING, p + ".to", "'" + d.getName() + "' has no address, so nothing is sent to it."));
                } else {
                    for (String addr : d.getTo().split(",")) {
                        if (!addr.isBlank() && !addr.trim().matches("[^@\\s]+@[^@\\s]+\\.[^@\\s]+")) {
                            w.add(new Warning(Level.ERROR, p + ".to", "'" + addr.trim() + "' is not an email address."));
                        }
                    }
                }
            } else if (blank(d.getWebhookUrl())) {
                w.add(new Warning(Level.WARNING, p + ".webhook-url", "'" + d.getName() + "' has no webhook address, so nothing is sent to it."));
            } else {
                checkSecret(w, p + ".webhook-url", d.getWebhookUrl(), false);
                if (d.getWebhookUrl().trim().toLowerCase(Locale.ROOT).startsWith("http://")) {
                    w.add(new Warning(Level.WARNING, p + ".webhook-url", "'" + d.getName() + "' uses http://: its messages travel unencrypted. Use https:// when the tool offers it."));
                }
            }
        }
        if (emailUsed) {
            if (blank(c.getMail().getHost())) {
                w.add(new Warning(Level.WARNING, "obs.mail.host", "Email destinations are set but no mail server (SMTP host)."));
            }
            if (c.getMail().getPassword() != null && c.getMail().getUser() != null && !c.getMail().getUser().isBlank()) {
                checkSecret(w, "obs.mail.password", c.getMail().getPassword(), false);
            }
        }
        Set<String> routable = new HashSet<>(names);
        routable.addAll(NotifyChecks.check(c, w));
        Set<String> types = new HashSet<>();
        List<ObsConfig.Route> rs = c.getNotify().getRoutes();
        for (int i = 0; i < rs.size(); i++) {
            ObsConfig.Route r = rs.get(i);
            if (r == null) {
                continue;
            }
            String p = "obs.notify.routes[" + i + "]";
            String type = blank(r.getEnvironmentType()) ? "*" : r.getEnvironmentType().trim().toLowerCase(Locale.ROOT);
            if (!types.add(type)) {
                w.add(new Warning(Level.WARNING, p + ".environment-type", "Two routes for environment type '" + type + "': only the first is used."));
            }
            for (String[] list : new String[][] {{"critical", r.getCritical()}, {"warning", r.getWarning()}}) {
                for (String n : (list[1] == null ? "" : list[1]).split(",")) {
                    if (!n.isBlank() && !"none".equalsIgnoreCase(n.trim()) && !routable.contains(n.trim().toLowerCase(Locale.ROOT))) {
                        w.add(new Warning(Level.ERROR, p + "." + list[0], "No destination, rota or person is named '" + n.trim() + "': add it, or remove it from this route."));
                    }
                }
            }
        }
    }

    /** A built-in account whose password does not follow the password rules: changed at its next sign-in. */
    private void builtInRules(List<Warning> w, String key, ObsConfig.Account a, String defaultName) {
        String pwd = a.getPassword() == null || a.getPassword().isBlank() ? null : secrets.resolve(a.getPassword());
        String user = a.getUser() == null || a.getUser().isBlank() ? defaultName : a.getUser();
        if (pwd != null && !PasswordRules.accepts(PasswordRules.SECURE, user, pwd)) {
            w.add(new Warning(Level.WARNING, key, "This password does not follow the password rules (Secure): " + user
                    + " chooses a new one at the next sign-in, and scripts or tools signing in as " + user + " get 403 until then."));
        }
    }

    private void checkSecret(List<Warning> w, String key, String value, boolean required) {
        if (value == null || value.isBlank()) {
            if (required) {
                w.add(new Warning(Level.WARNING, key, "No password is set; the data health checks (tables) will fail."));
            }
            return;
        }
        if (SecretResolver.isPlain(value)) {
            if (encryptedMode) {
                w.add(new Warning(Level.ERROR, key, "Written in plain text, so it is not used until it is encrypted: restart the service "
                        + "(it encrypts plain passwords at start), click Encrypt all plain passwords on Configuration > Passwords, or use env:, file: or vault:."));
            }
            return;
        }
        if (!secrets.canResolve(value)) {
            w.add(new Warning(Level.WARNING, key, SecretResolver.isEncrypted(value)
                    ? "Cannot decrypt this ENC(...) value: the master key is missing or different from the one used to encrypt it."
                    : "Cannot resolve " + value + " on this host."));
        }
    }

    private void validateServer(ObsConfig c, List<Warning> w) {
        ObsConfig.Server srv = c.getServer();
        ObsConfig.Https https = srv.getHttps();
        if (srv.getTrustedProxies() != null) {
            for (String a : srv.getTrustedProxies().split(",")) {
                if (!a.isBlank() && !ObsConfig.Server.ipLiteral(a.trim())) {
                    w.add(new Warning(Level.ERROR, "obs.server.trusted-proxies", "'" + a.trim() + "' is not an IP address (for example 10.0.0.5 or "
                            + "::1); it is ignored. Host names are not accepted."));
                }
            }
        }
        if (ObsConfig.Server.cleanContextPath(srv.getContextPath()) == null) {
            w.add(new Warning(Level.ERROR, "obs.server.context-path", "'" + srv.getContextPath() + "' is not a path such as /ebx-observability "
                    + "(letters, digits, - _ . ~, parts separated by /); the dashboard stays at the root of its port."));
        }
        if (srv.getPort() < 1 || srv.getPort() > 65535) {
            w.add(new Warning(Level.ERROR, "obs.server.port", "Port " + srv.getPort() + " is not between 1 and 65535."));
        }
        if (!https.isEnabled()) {
            if (!srv.getHttp().isEnabled()) {
                w.add(new Warning(Level.ERROR, "obs.server.http.enabled", "HTTP is off but HTTPS is not on; the dashboard would not be reachable, so HTTP stays on."));
            }
            return;
        }
        if (https.getPort() < 1 || https.getPort() > 65535) {
            w.add(new Warning(Level.ERROR, "obs.server.https.port", "Port " + https.getPort() + " is not between 1 and 65535."));
        } else if (srv.getHttp().isEnabled() && https.getPort() == srv.getPort()) {
            w.add(new Warning(Level.ERROR, "obs.server.https.port", "HTTP and HTTPS cannot share port " + srv.getPort() + "."));
        }
        String problem = WebServerConfig.checkKeyStore(https, secrets);
        if (problem != null) {
            w.add(new Warning(Level.ERROR, "obs.server.https.key-store", problem + " HTTPS stays off until this is fixed and the service is restarted."));
        }
        checkSecret(w, "obs.server.https.key-store-password", https.getKeyStorePassword(), false);
    }

    /** Every secret value in the configuration, by key (for counting and for the Passwords screen). */
    public static Map<String, String> secretValues(ObsConfig c) {
        Map<String, String> m = new LinkedHashMap<>();
        for (int i = 0; i < c.getInstances().size(); i++) {
            ObsConfig.Instance in = c.getInstances().get(i);
            String p = "obs.instances[" + i + "]";
            m.put(p + ".password", in.getPassword());
            if (in.getJmx() != null) {
                m.put(p + ".jmx.password", in.getJmx().getPassword());
            }
            if (in.getDatabase() != null) {
                m.put(p + ".database.password", in.getDatabase().getPassword());
            }
        }
        m.put("obs.mail.password", c.getMail().getPassword());
        m.put("obs.alerts.webhook.url", c.getAlerts().getWebhook().getUrl());
        for (int i = 0; i < c.getNotify().getDestinations().size(); i++) {
            ObsConfig.Destination d = c.getNotify().getDestinations().get(i);
            if (d != null) {
                m.put("obs.notify.destinations[" + i + "].webhook-url", d.getWebhookUrl());
            }
        }
        m.put("obs.ai.llm.api-key", c.getAi().getLlm().getApiKey());
        c.getAi().getLlm().getHeaders().forEach((k, v) -> m.put("obs.ai.llm.headers." + k, v));
        m.put("obs.ai.backup.api-key", c.getAi().getBackup().getApiKey());
        for (int i = 0; i < c.getAi().getMcp().getTokens().size(); i++) {
            m.put("obs.ai.mcp.tokens[" + i + "].token", c.getAi().getMcp().getTokens().get(i).getToken());
        }
        m.put("obs.server.https.key-store-password", c.getServer().getHttps().getKeyStorePassword());
        m.put("obs.security.admin.password", c.getSecurity().getAdmin().getPassword());
        m.put("obs.security.viewer.password", c.getSecurity().getViewer().getPassword());
        m.put("obs.security.operator.password", c.getSecurity().getOperator().getPassword());
        for (int i = 0; i < c.getControl().getActions().size(); i++) {
            m.put("obs.control.actions[" + i + "].token", c.getControl().getActions().get(i).getToken());
        }
        m.put("obs.security.sso.oidc.client-secret", c.getSecurity().getSso().getOidc().getClientSecret());
        ObsConfig.Full f = c.getFull();
        m.put("obs.full.archive.password", f.getArchive().getPassword());
        m.put("obs.full.oncall.pagerduty-routing-key", f.getOncall().getPagerdutyRoutingKey());
        m.put("obs.full.oncall.opsgenie-api-key", f.getOncall().getOpsgenieApiKey());
        m.put("obs.full.oncall.servicenow-password", f.getOncall().getServicenowPassword());
        m.put("obs.full.integrations.datadog-api-key", f.getIntegrations().getDatadogApiKey());
        m.put("obs.full.integrations.splunk-hec-token", f.getIntegrations().getSplunkHecToken());
        m.values().removeIf(v -> v == null || v.isBlank());
        return m;
    }

    private void validateSecrets(ObsConfig c, List<Warning> w) {
        ObsConfig.Secrets s = c.getSecrets();
        String mode = s.getMode() == null ? "encrypted" : s.getMode().trim().toLowerCase();
        if (!mode.equals("plain") && !mode.equals("encrypted")) {
            w.add(new Warning(Level.ERROR, "obs.secrets.mode", "Unknown mode '" + s.getMode() + "'; use plain or encrypted."));
        }
        Map<String, String> all = secretValues(c);
        long plain = all.entrySet().stream().filter(e -> !e.getKey().equals("obs.alerts.webhook.url") && SecretResolver.isPlain(e.getValue())).count();
        long enc = all.values().stream().filter(SecretResolver::isEncrypted).count();
        String keyRef = s.getMasterKey();
        boolean needKey = enc > 0 || s.encrypted() && !ObsConfig.Secrets.automaticKey(keyRef);
        // with the default key and nothing encrypted yet, the key file is made at the next start: nothing to report
        if (needKey && secrets.masterKey(keyRef, c) == null) {
            String where = ObsConfig.Secrets.automaticKey(keyRef) ? "(OBS_MASTER_KEY, or " + c.secretsDir().resolve(SecretResolver.DEFAULT_KEY_FILE) + ")"
                    : SecretResolver.describe(keyRef);
            w.add(new Warning(Level.ERROR, "obs.secrets.master-key", "The master key " + where + " is not available on this host, so ENC(...) "
                    + "passwords cannot be decrypted. Restore the key file from its backup, or set the OBS_MASTER_KEY environment variable."));
        }
        if (keyRef != null && !keyRef.isBlank() && !SecretResolver.isReference(keyRef.trim())) {
            w.add(new Warning(Level.WARNING, "obs.secrets.master-key", "The master key is written in this file, next to what it protects. Use env:OBS_MASTER_KEY or file:/path instead."));
        }
        if (!s.encrypted() && plain > 0) {
            w.add(new Warning(Level.WARNING, "obs.secrets.mode", plain + " password(s) are readable in the settings file (obs.secrets.mode=plain). "
                    + "Use plain on test machines only: switch to Encrypted on Configuration > Passwords, or use env:, file: or vault:."));
        }
    }

    private static boolean validUrl(String s) {
        if (s == null) {
            return false;
        }
        try {
            URI u = URI.create(s);
            return ("http".equalsIgnoreCase(u.getScheme()) || "https".equalsIgnoreCase(u.getScheme())) && u.getHost() != null;
        } catch (Exception e) {
            return false;
        }
    }

    /** The disk checks of an environment: a repository folder that is set must exist. */
    static void storage(List<Warning> w, String p, ObsConfig.Instance in) {
        ObsConfig.Storage st = in.getStorage();
        if (st != null && st.getRepositoryDir() != null && !Files.isDirectory(Path.of(st.getRepositoryDir()))) {
            w.add(new Warning(Level.WARNING, p + ".storage.repository-dir", "EBX repository folder not found: " + st.getRepositoryDir() + "."));
        }
    }

    /** A license limit pair: days 0 or more, the warning at least the critical level. */
    private static void licenseDays(List<Warning> w, String key, String what, int warn, int crit, String defaults) {
        if (crit < 0 || warn < crit) {
            w.add(new Warning(Level.WARNING, key, what + ": the warning (" + warn + " days) must be at least the critical level ("
                    + crit + " days), and both 0 or more (default " + defaults + ")."));
        }
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
