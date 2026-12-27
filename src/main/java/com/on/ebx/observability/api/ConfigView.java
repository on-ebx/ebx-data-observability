package com.on.ebx.observability.api;

import com.on.ebx.observability.access.Area;
import com.on.ebx.observability.collect.DiskProbe;
import com.on.ebx.observability.config.ConfigService;
import com.on.ebx.observability.config.ConfigValidator;
import com.on.ebx.observability.config.LicenseLimits;
import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.config.SecretResolver;
import com.on.ebx.observability.failover.FailoverPlan;
import com.on.ebx.observability.failover.FailoverService;
import com.on.ebx.observability.failover.StandbyClient;
import com.on.ebx.observability.full.FullEdition;
import com.on.ebx.observability.security.SsoState;
import com.on.ebx.observability.store.ObsStore;
import org.springframework.stereotype.Component;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The configuration as the Configuration screens show it (GET /api/v1/config): typed, with secrets described rather
 * than shown ({@link SecretResolver#describe}). A viewer gets {@link Overview#forViewer()}: the settings that shape the
 * dashboard, without where things are or how this service signs in to them.
 */
@Component
public class ConfigView {

    public record Overview(String file, String store, String edition, String interval, String dataInterval, String appName,
                           SsoView sso, Thresholds thresholds, FailoverSummary failover, List<InstanceView> instances,
                           List<CheckView> checks, AiView ai, AlertsView alerts, Map<String, Boolean> metrics, Map<String, Object> full,
                           List<ConfigValidator.Warning> warnings) {

        /** The same settings without addresses, accounts, folders, secret references, sign-in settings or recipients. */
        public Overview forViewer() {
            return new Overview(null, null, edition, interval, dataInterval, appName, sso.forViewer(), thresholds, failover,
                    instances.stream().map(InstanceView::forViewer).toList(), checks, ai.forViewer(), alerts.forViewer(), metrics, full,
                    List.of());
        }

        /**
         * The same settings without the parts of the Configuration panes this person may not see (Users and
         * permissions): a hidden pane gives nothing away through the shared summary either. The environment names
         * stay, because every screen shows them.
         */
        public Overview without(Set<Area> hidden) {
            if (hidden.isEmpty()) {
                return this;
            }
            boolean envs = !hidden.contains(Area.CONFIG_ENVS);
            boolean standbys = !hidden.contains(Area.CONFIG_FAILOVER);
            boolean data = !hidden.contains(Area.CONFIG_DATA);
            boolean monitoring = !hidden.contains(Area.CONFIG_MONITORING);
            boolean server = !hidden.contains(Area.CONFIG_SERVER);
            return new Overview(server ? file : null, server ? store : null, edition, monitoring ? interval : null,
                    data ? dataInterval : null, appName, hidden.contains(Area.CONFIG_SIGNIN) ? SsoView.NONE : sso,
                    monitoring ? thresholds : null, standbys ? failover : null,
                    instances.stream().map(i -> i.without(envs, standbys)).toList(), data ? checks : List.of(),
                    hidden.contains(Area.CONFIG_AI) ? AiView.NONE : ai, hidden.contains(Area.CONFIG_ALERTING) ? AlertsView.NONE : alerts,
                    monitoring ? metrics : Map.of(), monitoring ? full : Map.of(), warnings);
        }
    }

    public record Thresholds(String slowCheck, String dbSlow, int heapWarningPercent, int heapCriticalPercent, int gcTimePercent,
                             int tomcatThreadsPercent, int http5xxPercent, int logErrors, String startupGrace,
                             int diskWarningPercent, int diskCriticalPercent, String diskReadSlow, String diskWriteSlow,
                             int licenseWarningDays, int licenseCriticalDays, String stuckThreadAfter, String idleInTransactionAfter,
                             int licenseTrialWarningDays, int licenseTrialCriticalDays, String mode, boolean custom) { }

    public record FailoverSummary(long automatic, int afterFailures, String cooldown, String activationTimeout, String state) { }

    public record PathView(String what, String path, boolean reachable) { }

    public record StandbyView(String mode, String url, String trigger, boolean databaseMonitored, String activationKey, String curl,
                              String tlsCertificate, String state) {

        /** No standby shown (the Failover pane is hidden). */
        static final StandbyView NONE = new StandbyView("none", null, "manual", false, null, null, null, null);

        StandbyView forViewer() {
            return new StandbyView(mode, null, trigger, databaseMonitored, null, null, null, state);
        }
    }

    public record InstanceView(String id, String label, StandbyView standby, String environment, String baseUrl, String tlsCertificate,
                               String user, String password, String logs, String logDir, String ebxProperties, boolean enabled,
                               boolean databaseMonitored, String serverType, String serverLogDir, String jmxClientJar, boolean alertsOn,
                               ObsConfig.Alerting alerting, boolean jmxEnabled, boolean jmxLocal, String jmxLocalMatch,
                               Integer jmxLocalHttpPort, String jmxUrl, String jmxHost, Integer jmxPort, String jmxUser, String jmxPassword,
                               String databaseSource, String databaseUrl, String databaseUser, String databasePassword,
                               List<PathView> paths, String repositoryDir, boolean diskTest, LicenseLimits license) {

        InstanceView forViewer() {
            return new InstanceView(id, label, standby.forViewer(), environment, baseUrl, null, null, null, logs, null, null, enabled,
                    databaseMonitored, serverType, null, null, alertsOn, alerting, jmxEnabled, jmxLocal, null, null, null, null, null,
                    null, null, databaseSource, null, null, null, List.of(), null, diskTest, license);
        }

        /**
         * This environment with only its name, kind and alert state when the Environments pane is hidden
         * (details false), and without its standby when the Failover pane is hidden (standbyShown false).
         */
        InstanceView without(boolean details, boolean standbyShown) {
            StandbyView sb = standbyShown ? standby : StandbyView.NONE;
            if (!details) {
                return new InstanceView(id, label, sb, environment, null, null, null, null, null, null, null, enabled,
                        databaseMonitored, null, null, null, alertsOn, alerting, false, false, null, null, null, null, null,
                        null, null, null, null, null, null, List.of(), null, false, null);
            }
            return standbyShown ? this : new InstanceView(id, label, sb, environment, baseUrl, tlsCertificate, user, password,
                    logs, logDir, ebxProperties, enabled, databaseMonitored, serverType, serverLogDir, jmxClientJar, alertsOn,
                    alerting, jmxEnabled, jmxLocal, jmxLocalMatch, jmxLocalHttpPort, jmxUrl, jmxHost, jmxPort, jmxUser,
                    jmxPassword, databaseSource, databaseUrl, databaseUser, databasePassword, paths, repositoryDir, diskTest, license);
        }
    }

    public record CheckView(int index, String instances, String dataspace, String dataset, String table, String freshness,
                            Double volumeDeviation, Long minRows, Long maxRows, String dateField, String label) { }

    public record OidcView(String issuerUri, String clientId, String clientSecret, String scopes, String usernameClaim) { }

    public record Saml2View(String idpMetadataUri, String entityId, String signingKeyFile, String signingCertificateFile) { }

    public record SsoView(String type, String running, String label, String groupsAttribute, String defaultGroupsAttribute,
                          String adminGroups, String viewerGroups, String adminUsers, boolean enabled, String directAccess,
                          String viewerUsers, String operatorUsers, String operatorGroups, String logoutUrl, OidcView oidc, Saml2View saml2) {

        /** Nothing about sign-in (the Sign-in pane is hidden). */
        static final SsoView NONE = new SsoView(null, null, null, null, null, null, null, null, false, null, null, null, null, null,
                new OidcView(null, null, null, null, null), new Saml2View(null, null, null, null));

        SsoView forViewer() {
            return new SsoView(type, running, label, groupsAttribute, defaultGroupsAttribute, null, null, null, enabled, directAccess,
                    null, null, null, null, new OidcView(null, null, null, oidc.scopes(), oidc.usernameClaim()), new Saml2View(null, null, null, null));
        }
    }

    public record AiView(boolean mcpEnabled, String mcpPath, List<String> mcpClients, boolean writeTools, String provider, String model,
                         String endpoint, String apiKey, String apiVersion, String proxy, String timeout, int maxTokens,
                         String reasoningEffort, Set<String> headers, boolean allowLogText, boolean summaryEnabled,
                         long dailyTokenBudget, BackupView backup) {

        /** Nothing about AI (the AI pane is hidden). */
        static final AiView NONE = new AiView(false, null, List.of(), false, null, null, null, null, null, null, null, 0, null,
                Set.of(), false, false, 0, null);

        AiView forViewer() {
            return new AiView(mcpEnabled, mcpPath, List.of(), writeTools, provider, model, null, null, apiVersion, null, timeout,
                    maxTokens, reasoningEffort, Set.of(), allowLogText, summaryEnabled, dailyTokenBudget,
                    backup == null ? null : new BackupView(backup.provider(), backup.model(), null, null));
        }
    }

    /** The backup AI model (obs.ai.backup); null when there is none. Endpoint and key for administrators only. */
    public record BackupView(String provider, String model, String endpoint, String apiKey) { }

    public record Route(String environment, List<String> instances, String critical, String warning, String criticalEmail,
                        String warningEmail) {

        Route forViewer() {
            return new Route(environment, instances, critical, warning, null, null);
        }
    }

    public record AlertsView(String criticalEmail, String warningEmail, String webhook, String smtpHost, Integer smtpPort,
                             String smtpFrom, String smtpUser, String smtpPassword, String digest, List<Route> routing,
                             Map<String, ObsConfig.Channels> environments) {

        /** Nothing about alert delivery (the Alerts and Notifications pane is hidden). */
        static final AlertsView NONE = new AlertsView(null, null, null, null, null, null, null, null, null, List.of(), Map.of());

        AlertsView forViewer() {
            return new AlertsView(null, null, null, null, null, null, null, null, digest,
                    routing.stream().map(Route::forViewer).toList(), environments);
        }
    }

    private final ConfigService config;
    private final ConfigValidator validator;
    private final ObsStore store;
    private final FullEdition full;
    private final FailoverService failover;
    private final SsoState sso;

    public ConfigView(ConfigService config, ConfigValidator validator, ObsStore store, FullEdition full, FailoverService failover,
                      SsoState sso) {
        this.config = config;
        this.validator = validator;
        this.store = store;
        this.full = full;
        this.failover = failover;
        this.sso = sso;
    }

    /** The problems of the current settings (cached until they change), shown in the amber banner. */
    public List<ConfigValidator.Warning> warnings() {
        return validator.validateCached(config.get(), config.loadError());
    }

    /**
     * The limits of the Monitoring screen as written, and its mode: as chosen; not chosen yet, advanced when a limit
     * differs from its default (so nothing written is hidden), else standard. custom: some limit differs from its default.
     */
    static Thresholds thresholds(ObsConfig.Thresholds t) {
        boolean custom = !view(t, null, false).equals(view(new ObsConfig.Thresholds(), null, false));
        String mode = t.getMode() != null && !t.getMode().isBlank() ? (t.standard() ? "standard" : "advanced") : custom ? "advanced" : "standard";
        return view(t, mode, custom);
    }

    private static Thresholds view(ObsConfig.Thresholds t, String mode, boolean custom) {
        return new Thresholds(Durations.text(t.getSlowCheck()), t.getDbSlow() == null ? null : t.getDbSlow().toMillis() + "ms",
                t.getHeapWarningPercent(), t.getHeapCriticalPercent(), t.getGcTimePercent(), t.getTomcatThreadsPercent(),
                t.getHttp5xxPercent(), t.getLogErrors(), Durations.text(t.getStartupGrace()), t.getDiskWarningPercent(),
                t.getDiskCriticalPercent(), msText(t.getDiskReadSlow()), msText(t.getDiskWriteSlow()), t.getLicenseWarningDays(),
                t.getLicenseCriticalDays(), Durations.text(t.getStuckThreadAfter()), Durations.text(t.getIdleInTransactionAfter()),
                t.getLicenseTrialWarningDays(), t.getLicenseTrialCriticalDays(), mode, custom);
    }

    public Overview overview() {
        ObsConfig c = config.get();
        Thresholds th = thresholds(c.getThresholds());
        ObsConfig.Failover fo = c.getFailover();
        long automatic = c.getInstances().stream().filter(i -> {
            FailoverPlan p = FailoverPlan.of(c, i.getId());
            return p != null && p.automatic();
        }).count();
        FailoverSummary fs = new FailoverSummary(automatic, fo.getAfterFailures(), Durations.text(fo.getCooldown()),
                Durations.text(fo.getActivationTimeout()), failover.state());
        List<CheckView> checks = new ArrayList<>();
        for (int i = 0; i < c.getChecks().size(); i++) {
            ObsConfig.Check ch = c.getChecks().get(i);
            checks.add(new CheckView(i, ch.getInstances(), ch.getDataspace(), ch.getDataset(), ch.getTable(), Durations.text(ch.getFreshness()),
                    ch.getVolumeDeviation(), ch.getMinRows(), ch.getMaxRows(), ch.getDateField(), ch.getLabel()));
        }
        return new Overview(config.file().toString(), store.file().toString(), c.getEdition(), Durations.text(c.getInterval()),
                Durations.text(c.getDataInterval()), c.appName(), ssoView(c.getSecurity().getSso()), th, fs,
                c.getInstances().stream().map(in -> instanceView(c, in)).toList(), checks, aiView(c), alertsView(c),
                Map.of("prometheus", c.getMetrics().getPrometheus().isEnabled(), "otlp", c.getMetrics().getOtlp().isEnabled()),
                full.status(c), validator.validate(c, config.loadError()));
    }

    /** A short limit as typed in the settings: 2ms, 500ms. */
    private static String msText(Duration d) {
        return d == null ? null : d.toMillis() + "ms";
    }

    private InstanceView instanceView(ObsConfig c, ObsConfig.Instance in) {
        ObsConfig.Jmx j = in.getJmx();
        ObsConfig.Database db = in.getDatabase();
        ObsConfig.AppServer srv = in.getServer();
        List<PathView> paths = new ArrayList<>();
        path(paths, "EBX log folder", in.getLogDir(), true);
        path(paths, "ebx.properties", in.getEbxProperties(), false);
        path(paths, "Application server log folder", srv == null ? null : srv.getLogDir(), true);
        ObsConfig.Storage st = in.getStorage();
        path(paths, "EBX repository folder", DiskProbe.repositoryDir(in), true);
        return new InstanceView(in.getId(), in.displayName(), standbyView(c, in), in.getEnvironment(), in.getBaseUrl(),
                in.getTlsCertificate(), in.getUser(), SecretResolver.describe(in.getPassword()), in.getLogs(), in.getLogDir(),
                in.getEbxProperties(), in.isEnabled(), ObsConfig.databaseMonitored(in), srv == null ? "auto" : srv.effectiveType(),
                srv == null ? null : srv.getLogDir(), j == null ? null : j.getClientJar(), in.getAlerting().active(Instant.now()),
                in.getAlerting(), j != null && j.isEnabled(), j != null && j.isLocal(), j == null ? null : j.getLocalMatch(),
                j == null ? null : j.getLocalHttpPort(), j == null ? null : j.getUrl(), j == null ? null : j.getHost(),
                j == null ? null : j.getPort(), j == null ? null : j.getUser(), j == null ? null : SecretResolver.describe(j.getPassword()),
                db == null ? "auto" : db.getSource(), db == null ? null : db.getUrl(), db == null ? null : db.getUser(),
                db == null ? null : SecretResolver.describe(db.getPassword()), paths,
                st == null ? null : st.getRepositoryDir(), st == null || st.isWriteTest(), in.getLicense());
    }

    /** The standby of one environment as the Failover tab shows it. */
    private StandbyView standbyView(ObsConfig c, ObsConfig.Instance in) {
        FailoverPlan plan = FailoverPlan.of(c, in.getId());
        return new StandbyView(plan == null ? "none" : "activate", plan == null ? null : plan.address(),
                plan != null && plan.automatic() ? "automatic" : "manual", ObsConfig.databaseMonitored(in),
                SecretResolver.describe(plan == null ? null : plan.activationKey()), plan == null ? null : StandbyClient.curlCommands(plan.address()),
                plan == null ? null : plan.tlsCertificate(), failover.state(in.getId()));
    }

    private SsoView ssoView(ObsConfig.Sso s) {
        ObsConfig.Oidc o = s.getOidc();
        ObsConfig.Saml2 sa = s.getSaml2();
        return new SsoView(s.effectiveType(), sso.running(), s.getLabel(), s.getGroupsAttribute(), ObsConfig.Sso.DEFAULT_GROUP_ATTRIBUTES,
                s.getAdminGroups(), s.getViewerGroups(), s.getAdminUsers(), s.isEnabled(), s.effectiveDirectAccess(), s.getViewerUsers(),
                s.getOperatorUsers(), s.getOperatorGroups(), s.getLogoutUrl(), new OidcView(o.getIssuerUri(), o.getClientId(), SecretResolver.describe(o.getClientSecret()), o.getScopes(), o.getUsernameClaim()),
                new Saml2View(sa.getIdpMetadataUri(), sa.getEntityId(), sa.getSigningKeyFile(), sa.getSigningCertificateFile()));
    }

    private static AiView aiView(ObsConfig c) {
        ObsConfig.Mcp mcp = c.getAi().getMcp();
        ObsConfig.Llm llm = c.getAi().getLlm();
        return new AiView(mcp.isEnabled(), mcp.getPath(), mcp.getTokens().stream().map(ObsConfig.McpToken::getClient).toList(),
                mcp.isWriteTools(), llm.getProvider(), llm.getModel(), llm.getEndpoint(), SecretResolver.describe(llm.getApiKey()),
                llm.getApiVersion(), llm.getProxy(), Durations.text(llm.getTimeout()), llm.getMaxTokens(), llm.getReasoningEffort(),
                llm.getHeaders().keySet(), llm.isAllowLogText(), c.getAi().getSummary().isEnabled(), c.getAi().getSummary().getDailyTokenBudget(),
                backupView(c.getAi().getBackup()));
    }

    private static BackupView backupView(ObsConfig.Llm b) {
        if (b == null || b.getProvider() == null || "none".equalsIgnoreCase(b.getProvider())) {
            return null;
        }
        return new BackupView(b.getProvider(), b.getModel(), b.getEndpoint(), SecretResolver.describe(b.getApiKey()));
    }

    private static AlertsView alertsView(ObsConfig c) {
        Set<String> labels = new LinkedHashSet<>();
        c.getInstances().forEach(i -> labels.add(i.getEnvironment() == null ? "custom" : i.getEnvironment().toLowerCase(Locale.ROOT)));
        labels.addAll(c.getEnvironments().keySet());
        List<Route> routing = new ArrayList<>();
        for (String label : labels) {
            ObsConfig.Channels ch = c.policyFor(label).getAlerts();
            routing.add(new Route(label, c.getInstances().stream().filter(i -> label.equalsIgnoreCase(i.getEnvironment()))
                    .map(ObsConfig.Instance::getId).toList(), ch.getCritical(), ch.getWarning(), ch.getCriticalEmail(), ch.getWarningEmail()));
        }
        Map<String, ObsConfig.Channels> envs = new LinkedHashMap<>();
        c.getEnvironments().forEach((k, v) -> envs.put(k, v.getAlerts()));
        return new AlertsView(c.getAlerts().getCritical().getEmail(), c.getAlerts().getWarning().getEmail(),
                SecretResolver.describe(c.getAlerts().getWebhook().getUrl()), c.getMail().getHost(), c.getMail().getPort(),
                c.getMail().getFrom(), c.getMail().getUser(), SecretResolver.describe(c.getMail().getPassword()),
                Durations.text(c.getAlerts().getWarning().getDigest()), routing, envs);
    }

    private static void path(List<PathView> out, String what, String value, boolean folder) {
        if (value == null || value.isBlank()) {
            return;
        }
        boolean ok;
        try {
            ok = folder ? Files.isDirectory(Path.of(value)) : Files.isReadable(Path.of(value));
        } catch (Exception e) {
            ok = false;
        }
        out.add(new PathView(what, value, ok));
    }
}
