package com.on.ebx.observability.alert;

import com.on.ebx.observability.collect.Probes;
import com.on.ebx.observability.collect.Snapshot;
import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.notify.NotificationService;
import com.on.ebx.observability.store.ObsStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Turns collected state into alerts: opens, de-duplicates, re-notifies,
 * escalates and resolves them, after applying the known-issue rules.
 */
@Service
public class AlertEngine {

    private static final Logger LOG = LoggerFactory.getLogger(AlertEngine.class);

    /** Rule key of the "EBX is down" alert. */
    public static final String EBX_DOWN = "ebx-down";

    public enum Kind { OPENED, ESCALATED, REPEAT, RESOLVED }

    public record Candidate(String ruleKey, Alert.Severity severity, String title, String detail) { }

    private final ObsStore store;
    private final IgnoreRuleService ignore;
    private final NotificationService notifier;
    private final Map<String, Alert> active = new ConcurrentHashMap<>();

    public AlertEngine(ObsStore store, IgnoreRuleService ignore, NotificationService notifier) {
        this.store = store;
        this.ignore = ignore;
        this.notifier = notifier;
        for (Alert a : store.alerts("OPEN", null, 1000)) {
            active.put(a.key(), a);
        }
        LOG.info("{} open alerts restored", active.size());
    }

    public List<Alert> open() {
        return new ArrayList<>(active.values());
    }

    public List<Candidate> candidates(ObsConfig cfg, ObsConfig.Instance in, Snapshot s) {
        List<Candidate> c = new ArrayList<>();
        String id = in.displayName();   // for the alert texts; the key below uses in.getId()
        Snapshot.Health h = s.getHealth();
        boolean down = "UNREACHABLE".equals(h.status()) || "DOWN".equals(h.status());
        if (down) {
            c.add(new Candidate(EBX_DOWN, Alert.Severity.CRITICAL, "EBX " + id + " is down",
                    (h.error() != null ? h.error() : "Health check failed") + " (" + in.getBaseUrl() + ")"));
        } else if ("UP".equals(h.status()) && in.getSlowThreshold() != null && h.latencyMs() > in.getSlowThreshold().toMillis()) {
            c.add(new Candidate("ebx-slow", Alert.Severity.WARNING, "EBX " + id + " is slow",
                    "Health check took " + h.latencyMs() + " ms (limit " + in.getSlowThreshold().toMillis() + " ms)"));
        }

        Snapshot.Database db = s.getDatabase();
        if ("DOWN".equals(db.status())) {
            c.add(new Candidate("db-down", Alert.Severity.CRITICAL, "Repository database of " + id + " is not answering", db.error()));
        } else if ("ERROR".equals(db.status())) {
            c.add(new Candidate("db-config", Alert.Severity.WARNING, "Repository database check for " + id + " is misconfigured", db.error()));
        } else if ("UP".equals(db.status()) && db.latencyMs() > cfg.getThresholds().getDbSlow().toMillis()) {
            c.add(new Candidate("db-slow", Alert.Severity.WARNING, "Repository database of " + id + " is slow",
                    "Connect and query took " + db.latencyMs() + " ms (limit " + cfg.getThresholds().getDbSlow().toMillis() + " ms)"));
        }
        Snapshot.Jvm j = s.getJvm();
        ObsConfig.Thresholds th = cfg.getThresholds();
        if (j != null && "OK".equals(j.status())) {
            Double pressure = j.oldGenAfterGcPercent() != null ? j.oldGenAfterGcPercent() : j.heapPercent();
            String basis = j.oldGenAfterGcPercent() != null ? "old generation after the last GC" : "heap in use";
            if (pressure != null && pressure >= th.getHeapCriticalPercent() && j.oldGenAfterGcPercent() != null) {
                c.add(new Candidate("jvm-heap", Alert.Severity.CRITICAL, "EBX " + id + " is running out of heap memory",
                        String.format("%.0f %% of %s (%.0f of %.0f MB heap used)", pressure, basis, j.heapUsedMb(), j.heapMaxMb())));
            } else if (pressure != null && pressure >= th.getHeapWarningPercent()) {
                c.add(new Candidate("jvm-heap", Alert.Severity.WARNING, "EBX " + id + " heap memory is high",
                        String.format("%.0f %% of %s (%.0f of %.0f MB heap used)", pressure, basis, j.heapUsedMb(), j.heapMaxMb())));
            }
            if (j.gcTimePercent() != null && j.gcTimePercent() >= th.getGcTimePercent()) {
                c.add(new Candidate("jvm-gc", Alert.Severity.WARNING, "EBX " + id + " spends too much time in garbage collection",
                        String.format("%.0f %% of the last interval was GC time (limit %d %%)", j.gcTimePercent(), th.getGcTimePercent())));
            }
            if (j.deadlocked() != null && j.deadlocked() > 0) {
                c.add(new Candidate("jvm-deadlock", Alert.Severity.CRITICAL, "EBX " + id + " has deadlocked threads",
                        j.deadlocked() + " threads are deadlocked; take a thread dump before restarting."));
            }
            if (j.tomcatBusyThreads() != null && j.tomcatMaxThreads() != null && j.tomcatMaxThreads() > 0
                    && 100d * j.tomcatBusyThreads() / j.tomcatMaxThreads() >= th.getTomcatThreadsPercent()) {
                c.add(new Candidate("tomcat-threads", Alert.Severity.WARNING, s.getAppServerName() + " of " + id + " is close to its request thread limit",
                        j.tomcatBusyThreads() + " of " + j.tomcatMaxThreads() + " request threads busy"));
            }
        } else if (j != null && "ERROR".equals(j.status()) && !down) {
            c.add(new Candidate("jmx-unreachable", Alert.Severity.WARNING, "Cannot read memory and threads of " + id + " over JMX", j.error()));
        }

        Snapshot.DeepDatabase dd = s.getDeepDatabase();
        if (dd != null && "OK".equals(dd.status())) {
            if (dd.maxConnections() != null && dd.maxConnections() > 0 && dd.connections() != null
                    && 100d * dd.connections() / dd.maxConnections() >= cfg.getFull().getDatabase().getConnectionsPercent()) {
                c.add(new Candidate("db-connections", Alert.Severity.WARNING, "Repository database of " + id + " is close to its connection limit",
                        dd.connections() + " of " + dd.maxConnections() + " connections in use"));
            }
            if (dd.longQueries() != null && dd.longQueries() > 0) {
                c.add(new Candidate("db-long-queries", Alert.Severity.WARNING, dd.longQueries() + " long-running queries on the repository database of " + id,
                        "Queries running longer than " + human(cfg.getFull().getDatabase().getLongQuery().getSeconds())));
            }
            if (dd.blockedSessions() != null && dd.blockedSessions() > 0) {
                c.add(new Candidate("db-blocking", Alert.Severity.WARNING, dd.blockedSessions() + " blocked sessions on the repository database of " + id,
                        "Sessions are waiting on locks held by other sessions."));
            }
        } else if (dd != null && "ERROR".equals(dd.status())) {
            c.add(new Candidate("db-deep-check", Alert.Severity.WARNING, "Detailed database checks failed on " + id, dd.error()));
        }

        Long hb = s.getLogs().heartbeatMs();
        if (hb != null && hb > cfg.getThresholds().getHeartbeatSlowMs()) {
            c.add(new Candidate("db-heartbeat", Alert.Severity.WARNING, "EBX " + id + " reports slow repository heartbeats",
                    "Longest heartbeat update " + hb + " ms (limit " + cfg.getThresholds().getHeartbeatSlowMs() + " ms)"));
        }

        if (!down) {
            // the EBX user is used by data health only: one alert when EBX refuses it, not one per table
            if (s.getChecks() != null && s.getChecks().stream().anyMatch(Probes::refused)) {
                c.add(new Candidate("ebx-auth", Alert.Severity.WARNING, "EBX " + id + " refused the monitoring user",
                        "Check user '" + in.getUser() + "' and its password reference; the data health checks cannot read the tables."));
            }
            for (Snapshot.TableCheck t : s.getChecks()) {
                switch (t.status()) {
                    case "STALE" -> c.add(new Candidate("table-stale:" + t.subject(),
                            t.ageApproximate() ? Alert.Severity.WARNING : Alert.Severity.CRITICAL,
                            t.table() + " in " + t.dataspace() + " on " + id + " has not changed for " + human(t.ageSeconds()),
                            "Freshness limit " + human(t.freshnessLimitSeconds()) + (t.ageApproximate() ? " (age estimated from a sample of records)" : "")));
                    case "LOW", "HIGH", "DEVIATION" -> c.add(new Candidate("table-volume:" + t.subject(), Alert.Severity.WARNING,
                            t.table() + " in " + t.dataspace() + " on " + id + " has an unusual row count",
                            t.rows() + " rows" + (t.baseline() != null ? String.format(" (24 h average %.0f)", t.baseline()) : "") + ", status " + t.status()));
                    case "ERROR" -> c.add(new Candidate("table-check:" + t.subject(), Alert.Severity.WARNING,
                            "Cannot check " + t.table() + " in " + t.dataspace() + " on " + id, t.error()));
                    default -> { }
                }
            }
        }
        return c;
    }

    public synchronized void evaluate(ObsConfig cfg, ObsConfig.Instance in, Snapshot s, List<Candidate> extra) {
        Instant now = Instant.now();
        List<Candidate> all = new ArrayList<>(candidates(cfg, in, s));
        all.addAll(extra);
        ObsConfig.Alerting al = in.getAlerting();
        if (al != null && !al.active(now)) {
            silenced(in, s, all, al, now);
            return;
        }
        if (switchedOff.remove(in.getId()) && al != null && !al.isEnabled()) {
            // switched back on by the clock (an administrator switching them on writes its own event)
            store.event(in.getId(), "service", "alerting", "INFO", "Alerts of " + in.displayName() + " are on again: the time they were switched off for has passed.", null, now);
            LOG.info("ALERTS ON {} the time they were switched off for has passed", in.logTag());
        }
        s.setAlertsOff(null);
        Map<String, Candidate> byKey = new LinkedHashMap<>();
        for (Candidate c : all) {
            byKey.putIfAbsent(c.ruleKey(), c);
        }

        Set<String> seen = new HashSet<>();
        for (Candidate c : byKey.values()) {
            Alert.Severity sev = c.severity();
            IgnoreRuleService.Match m = ignore.match(in.getId(), in.getEnvironment(), "alert:" + c.ruleKey(), c.ruleKey(),
                    c.title() + " " + (c.detail() == null ? "" : c.detail()));
            String key = in.getId() + "|" + c.ruleKey();
            if (m != null && (m.ignore() || m.countOnly())) {
                Alert existing = active.remove(key);
                if (existing != null) {
                    existing.setStatus(Alert.Status.SUPPRESSED);
                    existing.setSuppressedBy(m.ruleId());
                    existing.setResolvedAt(now);
                    store.saveAlert(existing);
                }
                store.event(in.getId(), "alert:" + c.ruleKey(), "alert", "ALERT", c.title(), m.ruleId(), now);
                continue;
            }
            if (m != null && m.downgrade()) {
                sev = Alert.Severity.WARNING;
            }
            seen.add(key);
            Alert a = active.get(key);
            if (a == null) {
                a = new Alert();
                a.setId(UUID.randomUUID().toString().substring(0, 8));
                a.setInstance(in.getId());
                a.setEnvironment(in.getEnvironment());
                a.setRuleKey(c.ruleKey());
                a.setSeverity(sev);
                a.setStatus(Alert.Status.OPEN);
                a.setTitle(c.title());
                a.setDetail(c.detail());
                a.setFirstSeen(now);
                a.setLastSeen(now);
                a.setOccurrences(1);
                a.setLastNotified(now);
                active.put(key, a);
                store.saveAlert(a);
                notifier.send(cfg, in, a, Kind.OPENED);
                continue;
            }
            boolean escalated = a.getSeverity() == Alert.Severity.WARNING && sev == Alert.Severity.CRITICAL;
            a.setSeverity(sev);
            a.setTitle(c.title());
            a.setDetail(c.detail());
            a.setLastSeen(now);
            a.setOccurrences(a.getOccurrences() + 1);
            if (escalated) {
                a.setLastNotified(now);
                notifier.send(cfg, in, a, Kind.ESCALATED);
            } else if (sev == Alert.Severity.CRITICAL && cfg.getAlerts().getRenotify() != null
                    && a.getLastNotified() != null && a.getLastNotified().plus(cfg.getAlerts().getRenotify()).isBefore(now)) {
                a.setLastNotified(now);
                notifier.send(cfg, in, a, Kind.REPEAT);
            }
            store.saveAlert(a);
        }

        Duration quiet = cfg.getAlerts().getLogQuietPeriod() == null ? Duration.ofMinutes(15) : cfg.getAlerts().getLogQuietPeriod();
        boolean starting = Probes.STARTING.equals(s.getHealth().status());
        for (Alert a : new ArrayList<>(active.values())) {
            if (!a.getInstance().equals(in.getId()) || seen.contains(a.key())) {
                continue;
            }
            if (starting && EBX_DOWN.equals(a.getRuleKey())) {
                // EBX was down and is now starting: the alert is closed when EBX answers, not before
                continue;
            }
            boolean logBased = a.getRuleKey().startsWith("log-") || a.getRuleKey().startsWith("tomcat-errors:")
                    || a.getRuleKey().startsWith("tomcat-fatal:") || a.getRuleKey().equals("ebx-memory") || a.getRuleKey().equals("http-5xx");
            if (logBased && a.getLastSeen().plus(quiet).isAfter(now)) {
                continue;
            }
            resolve(cfg, in, a, now);
        }

        int crit = 0;
        int warn = 0;
        int beforeStart = 0;
        for (Alert a : active.values()) {
            if (a.getInstance().equals(in.getId())) {
                if (a.getSeverity() == Alert.Severity.CRITICAL) {
                    crit++;
                    if (starting && EBX_DOWN.equals(a.getRuleKey())) {
                        beforeStart++;
                    }
                } else {
                    warn++;
                }
            }
        }
        s.setOpenCritical(crit);
        s.setOpenWarning(warn);
        s.setOverall(overall(starting, crit - beforeStart, warn));
    }

    /**
     * The status of an environment: CRITICAL, WARNING or OK from its alerts, and STARTING while EBX starts with
     * nothing else critical (the "down" alert raised before the restart does not count then).
     */
    static String overall(boolean starting, int critical, int warning) {
        if (critical > 0) {
            return "CRITICAL";
        }
        return starting ? Probes.STARTING : warning > 0 ? "WARNING" : "OK";
    }

    /** environments whose alerts are switched off now (to note when they come back on) */
    private final Set<String> switchedOff = new HashSet<>();

    /**
     * Alerts switched off for this environment: nothing is opened or sent, alerts already open are closed (without
     * a message), and the status still shows what the checks found, with what would have been raised.
     */
    private void silenced(ObsConfig.Instance in, Snapshot s, List<Candidate> all, ObsConfig.Alerting al, Instant now) {
        switchedOff.add(in.getId());
        silence(in.getId(), now);
        Map<String, Alert.Severity> would = new LinkedHashMap<>();
        for (Candidate c : all) {
            IgnoreRuleService.Match m = ignore.match(in.getId(), in.getEnvironment(), "alert:" + c.ruleKey(), c.ruleKey(),
                    c.title() + " " + (c.detail() == null ? "" : c.detail()));
            if (m != null && (m.ignore() || m.countOnly())) {
                continue;
            }
            would.putIfAbsent(c.ruleKey(), m != null && m.downgrade() ? Alert.Severity.WARNING : c.severity());
        }
        int crit = (int) would.values().stream().filter(v -> v == Alert.Severity.CRITICAL).count();
        int warn = would.size() - crit;
        s.setOpenCritical(0);
        s.setOpenWarning(0);
        s.setOverall(overall(Probes.STARTING.equals(s.getHealth().status()), crit, warn));
        s.setAlertsOff(new Snapshot.AlertsOff(al.getOffBy(), al.getOffAt(), al.getOffUntil(), al.getOffReason(), crit, warn));
    }

    /** Closes the open alerts of an environment whose alerts were switched off; nobody is notified. */
    public synchronized void silence(String instanceId, Instant now) {
        for (Alert a : new ArrayList<>(active.values())) {
            if (a.getInstance().equals(instanceId)) {
                a.setStatus(Alert.Status.SUPPRESSED);
                a.setSuppressedBy("alerts-off");
                a.setResolvedAt(now);
                active.remove(a.key());
                store.saveAlert(a);
            }
        }
    }

    /** Resolves alerts of environments that were removed from the configuration. */
    public synchronized void retire(Set<String> knownIds) {
        Instant now = Instant.now();
        for (Alert a : new ArrayList<>(active.values())) {
            if (!knownIds.contains(a.getInstance())) {
                a.setStatus(Alert.Status.RESOLVED);
                a.setResolvedAt(now);
                a.setDetail("Environment removed from the configuration");
                active.remove(a.key());
                store.saveAlert(a);
            }
        }
    }

    private void resolve(ObsConfig cfg, ObsConfig.Instance in, Alert a, Instant now) {
        a.setStatus(Alert.Status.RESOLVED);
        a.setResolvedAt(now);
        active.remove(a.key());
        store.saveAlert(a);
        if (cfg.getAlerts().isSendResolved()) {
            notifier.send(cfg, in, a, Kind.RESOLVED);
        }
    }

    public static String human(Long seconds) {
        if (seconds == null) {
            return "an unknown time";
        }
        long s = seconds;
        if (s < 120) {
            return s + " s";
        }
        if (s < 7200) {
            return (s / 60) + " min";
        }
        if (s < 172800) {
            return (s / 3600) + " h";
        }
        return (s / 86400) + " days";
    }
}
