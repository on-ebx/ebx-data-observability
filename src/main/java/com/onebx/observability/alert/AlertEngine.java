package com.onebx.observability.alert;

import com.onebx.observability.collect.Snapshot;
import com.onebx.observability.config.ObsConfig;
import com.onebx.observability.notify.NotificationService;
import com.onebx.observability.store.ObsStore;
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
        String id = in.getId();
        Snapshot.Health h = s.getHealth();
        boolean down = "UNREACHABLE".equals(h.status()) || "DOWN".equals(h.status());
        if (down) {
            c.add(new Candidate("ebx-down", Alert.Severity.CRITICAL, "EBX " + id + " is down",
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
        Long hb = s.getLogs().heartbeatMs();
        if (hb != null && hb > cfg.getThresholds().getHeartbeatSlowMs()) {
            c.add(new Candidate("db-heartbeat", Alert.Severity.WARNING, "EBX " + id + " reports slow repository heartbeats",
                    "Longest heartbeat update " + hb + " ms (limit " + cfg.getThresholds().getHeartbeatSlowMs() + " ms)"));
        }

        if (!down) {
            Snapshot.Scheduler sc = s.getScheduler();
            if ("ATTENTION".equals(sc.status())) {
                c.add(new Candidate("scheduler-state", Alert.Severity.WARNING, "EBX scheduler on " + id + " is " + sc.state(),
                        "Scheduled tasks do not run while the scheduler is not STARTED."));
            }
            if (sc.failedExecutions() > 0) {
                c.add(new Candidate("scheduler-failures", Alert.Severity.WARNING, sc.failedExecutions() + " failed scheduled task runs on " + id,
                        "Recent scheduler executions report errors."));
            }
            if ("AUTH".equals(sc.status()) || "AUTH".equals(s.getWorkflow().status())) {
                c.add(new Candidate("ebx-auth", Alert.Severity.WARNING, "EBX " + id + " refused the monitoring user",
                        "Check user '" + in.getUser() + "' and its password reference."));
            }
            if ("ERROR".equals(s.getWorkflow().status())) {
                c.add(new Candidate("workflow-api", Alert.Severity.WARNING, "Workflow service on " + id + " is failing", s.getWorkflow().error()));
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
        for (Alert a : new ArrayList<>(active.values())) {
            if (!a.getInstance().equals(in.getId()) || seen.contains(a.key())) {
                continue;
            }
            boolean logBased = a.getRuleKey().startsWith("log-") || a.getRuleKey().equals("ebx-memory");
            if (logBased && a.getLastSeen().plus(quiet).isAfter(now)) {
                continue;
            }
            resolve(cfg, in, a, now);
        }

        int crit = 0;
        int warn = 0;
        for (Alert a : active.values()) {
            if (a.getInstance().equals(in.getId())) {
                if (a.getSeverity() == Alert.Severity.CRITICAL) {
                    crit++;
                } else {
                    warn++;
                }
            }
        }
        s.setOpenCritical(crit);
        s.setOpenWarning(warn);
        s.setOverall(crit > 0 ? "CRITICAL" : warn > 0 ? "WARNING" : "OK");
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
