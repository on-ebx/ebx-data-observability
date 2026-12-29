package com.on.ebx.observability.alert;

import com.on.ebx.observability.collect.DiskProbe;
import com.on.ebx.observability.collect.Probes;
import com.on.ebx.observability.collect.Snapshot;
import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.notify.NotificationService;
import com.on.ebx.observability.notify.Repeats;
import com.on.ebx.observability.store.ObsStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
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

    /**
     * What a message says about an alert: it opened, turned critical, is still open, cleared; and, from the
     * notifications: someone acknowledged it, it keeps opening and clearing (flapping), or the person on call did not
     * acknowledge it in time (escalation to the next person).
     */
    public enum Kind { OPENED, ESCALATED, REPEAT, RESOLVED, ACKNOWLEDGED, FLAPPING, ESCALATION }

    public record Candidate(String ruleKey, Alert.Severity severity, String title, String detail) { }

    private final ObsStore store;
    private final IgnoreRuleService ignore;
    private final NotificationService notifier;
    private final Map<String, Alert> active = new ConcurrentHashMap<>();
    /** Alerts paused by the control plane during a planned start, stop or restart, by environment id. */
    private final Map<String, ObsConfig.Alerting> pauses = new ConcurrentHashMap<>();
    /**
     * The pauses that end once EBX answers again after a planned stop, by environment id: false until a check saw it
     * stopped (a stop command may return while EBX still answers), then true.
     */
    private final Map<String, Boolean> untilUp = new ConcurrentHashMap<>();

    public AlertEngine(ObsStore store, IgnoreRuleService ignore, NotificationService notifier) {
        this.store = store;
        this.ignore = ignore;
        this.notifier = notifier;
        for (String status : List.of("OPEN", "DISMISSED")) {
            for (Alert a : store.alerts(status, null, 1000)) {
                active.put(a.key(), a);
            }
        }
        LOG.info("{} open alerts restored", active.size());
        notifier.restored(new ArrayList<>(active.values()));
    }

    /**
     * Acknowledges an open alert: someone is on it, so it is no longer repeated or escalated to the next person on
     * call. The people who got it are told who took it. Acknowledging twice keeps the first name.
     */
    public synchronized Alert acknowledge(ObsConfig cfg, String id, String by) {
        Alert a = activeById(id);
        if (a.getAckBy() != null) {
            return a;
        }
        Instant now = Instant.now();
        a.setAckBy(by);
        a.setAckAt(now);
        store.saveAlert(a);
        store.event(a.getInstance(), "alert:" + a.getRuleKey(), "alert", "INFO", "Alert acknowledged by " + by + ": " + a.getTitle(), null, now);
        LOG.info("ALERT ACKNOWLEDGED {} {} by {}", a.getInstance(), a.getRuleKey(), by);
        ObsConfig.Instance in = cfg.findInstance(a.getInstance());
        if (in != null) {
            notifier.send(cfg, in, a, Kind.ACKNOWLEDGED);
        }
        return a;
    }

    /** The open alerts (dismissed warnings left out). */
    public List<Alert> open() {
        return active.values().stream().filter(a -> a.getStatus() == Alert.Status.OPEN).toList();
    }

    /**
     * Dismisses an open warning: it stays quiet (no message, not counted in the environment's status) while its problem
     * lasts, and is resolved as usual when the problem clears. It opens again if the problem turns critical. Critical
     * alerts cannot be dismissed: a known-issue rule or switching the environment's alerts off are the ways for those.
     */
    public synchronized Alert dismiss(String id, String by) {
        Alert a = activeById(id);
        if (a.getStatus() == Alert.Status.DISMISSED) {
            return a;
        }
        if (a.getSeverity() != Alert.Severity.WARNING) {
            throw new IllegalStateException("Only warnings can be dismissed. For a critical alert, add a known issue or turn the environment's alerts off.");
        }
        Instant now = Instant.now();
        a.setStatus(Alert.Status.DISMISSED);
        a.setDismissedBy(by);
        a.setDismissedAt(now);
        store.saveAlert(a);
        store.event(a.getInstance(), "alert:" + a.getRuleKey(), "alert", "INFO", "Warning dismissed by " + by + ": " + a.getTitle(), null, now);
        LOG.info("ALERT DISMISSED {} {} by {}", a.getInstance(), a.getRuleKey(), by);
        return a;
    }

    /** Opens a dismissed warning again (no message is sent: it was already sent when the warning opened). */
    public synchronized Alert reopen(String id, String by) {
        Alert a = activeById(id);
        if (a.getStatus() != Alert.Status.DISMISSED) {
            return a;
        }
        Instant now = Instant.now();
        a.setStatus(Alert.Status.OPEN);
        a.setDismissedBy(null);
        a.setDismissedAt(null);
        store.saveAlert(a);
        store.event(a.getInstance(), "alert:" + a.getRuleKey(), "alert", "INFO", "Warning opened again by " + by + ": " + a.getTitle(), null, now);
        return a;
    }

    private Alert activeById(String id) {
        for (Alert a : active.values()) {
            if (a.getId().equals(id)) {
                return a;
            }
        }
        throw new IllegalStateException("This alert is no longer open: it was resolved, or the environment's alerts were turned off.");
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
        } else if ("UP".equals(db.status()) && db.latencyMs() > cfg.thresholdsInUse().getDbSlow().toMillis()) {
            c.add(new Candidate("db-slow", Alert.Severity.WARNING, "Repository database of " + id + " is slow",
                    "Connect and query took " + db.latencyMs() + " ms (limit " + cfg.thresholdsInUse().getDbSlow().toMillis() + " ms)"));
        }
        Snapshot.Jvm j = s.getJvm();
        ObsConfig.Thresholds th = cfg.thresholdsInUse();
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
            c.addAll(threadCandidates(id, s.getThreads(), j.tomcatMaxThreads(), th));
            if (j.tomcatBusyThreads() != null && j.tomcatMaxThreads() != null && j.tomcatMaxThreads() > 0
                    && 100d * j.tomcatBusyThreads() / j.tomcatMaxThreads() >= th.getTomcatThreadsPercent()) {
                c.add(new Candidate("tomcat-threads", Alert.Severity.WARNING, s.getAppServerName() + " of " + id + " is close to its request thread limit",
                        j.tomcatBusyThreads() + " of " + j.tomcatMaxThreads() + " request threads busy"));
            }
        } else if (j != null && "ERROR".equals(j.status()) && !down) {
            c.add(new Candidate("jmx-unreachable", Alert.Severity.WARNING, "Cannot read memory and threads of " + id + " over JMX", j.error()));
        }

        c.addAll(idleTransactionCandidates(id, s.getConnections(), th));
        for (Snapshot.Disk disk : s.getDisks()) {
            c.addAll(diskCandidates(id, disk, th));
        }
        if (s.getEbx() != null) {
            c.addAll(licenseCandidates(id, s.getEbx().license()));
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
        if (hb != null && hb > cfg.thresholdsInUse().getHeartbeatSlowMs()) {
            c.add(new Candidate("db-heartbeat", Alert.Severity.WARNING, "EBX " + id + " reports slow repository heartbeats",
                    "Longest heartbeat update " + hb + " ms (limit " + cfg.thresholdsInUse().getHeartbeatSlowMs() + " ms)"));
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
                            t.label() + " in " + t.dataspace() + " on " + id + " has not changed for " + human(t.ageSeconds()),
                            "Freshness limit " + human(t.freshnessLimitSeconds()) + (t.ageApproximate() ? " (age estimated from a sample of records)" : "")));
                    case "LOW", "HIGH", "DEVIATION" -> c.add(new Candidate("table-volume:" + t.subject(), Alert.Severity.WARNING,
                            t.label() + " in " + t.dataspace() + " on " + id + " has an unusual row count",
                            t.rows() + " rows" + (t.baseline() != null ? String.format(" (24 h average %.0f)", t.baseline()) : "") + ", status " + t.status()));
                    case "ERROR" -> c.add(new Candidate("table-check:" + t.subject(), Alert.Severity.WARNING,
                            "Cannot check " + t.label() + " in " + t.dataspace() + " on " + id, t.error()));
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
        if (stoppedAndBack(in.getId(), s) && pauses.remove(in.getId()) != null) {
            untilUp.remove(in.getId());
            store.event(in.getId(), "control", "alerting", "INFO", "EBX of " + in.displayName()
                    + " answers again: its alerts, paused after the planned stop, apply again.", null, now);
        }
        ObsConfig.Alerting al = alertingOf(in, now);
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
                    notifier.closed(existing);   // nothing kept for it in the notifications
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
            if (escalated && a.getStatus() == Alert.Status.DISMISSED) {
                // a dismissed warning that turns critical is open again, and said
                a.setStatus(Alert.Status.OPEN);
            }
            a.setSeverity(sev);
            a.setTitle(c.title());
            a.setDetail(c.detail());
            a.setLastSeen(now);
            a.setOccurrences(a.getOccurrences() + 1);
            if (escalated) {
                a.setLastNotified(now);
                notifier.send(cfg, in, a, Kind.ESCALATED);
            } else if (sev == Alert.Severity.CRITICAL && a.getAckBy() == null && a.getStatus() == Alert.Status.OPEN
                    && Repeats.due(cfg.getAlerts().getRenotify(), cfg.getNotify().inUse().isRepeatBackoff(), a.getFirstSeen(), a.getLastNotified(), now)) {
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
            if (a.getInstance().equals(in.getId()) && a.getStatus() != Alert.Status.DISMISSED) {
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
     * The EBX license (from kernel.log): a warning when its end is near (obs.thresholds.license-warning-days), critical
     * in its last days (license-critical-days), once expired, or when EBX has no license key.
     */
    static List<Candidate> licenseCandidates(String envName, Snapshot.License l) {
        if (l == null) {
            return List.of();
        }
        String detail = (l.text() == null || l.text().isEmpty() ? "" : l.text() + ". ") + (l.expires() == null ? "" : "End date " + l.expires() + ". ")
                + "As written by EBX in kernel.log on " + l.seenAt().toString().substring(0, 10) + "."
                + (l.warningDays() == null ? "" : " " + (l.trial() ? "Evaluation or trial license" : "Enterprise license") + ": warning from "
                + l.warningDays() + " days left, critical from " + l.criticalDays() + ".");
        String days = l.daysLeft() == null ? "" : l.daysLeft() == 1 ? " in 1 day" : l.daysLeft() == 0 ? " today" : " in " + l.daysLeft() + " days";
        return switch (l.status()) {
            case "WARNING" -> List.of(new Candidate("ebx-license", Alert.Severity.WARNING, "The EBX license of " + envName + " expires" + days, detail));
            case "CRITICAL" -> List.of(new Candidate("ebx-license", Alert.Severity.CRITICAL, "The EBX license of " + envName + " expires" + days, detail));
            case "EXPIRED" -> List.of(new Candidate("ebx-license", Alert.Severity.CRITICAL, "The EBX license of " + envName + " has expired", detail));
            case "MISSING" -> List.of(new Candidate("ebx-license", Alert.Severity.CRITICAL, "EBX of " + envName + " has no license key", detail));
            default -> List.of();
        };
    }

    /** What a disk of EBX is called in alerts and advice. */
    public static String diskName(String kind) {
        return DiskProbe.LOGS.equals(kind) ? "EBX log folder" : "EBX repository folder";
    }

    /**
     * Alerts for one disk: almost full (warning, then critical), slow or not answering three checks in a row (warning),
     * not readable (warning). Keys per kind of folder, so the repository and log disks have their own alerts.
     */
    static List<Candidate> diskCandidates(String envName, Snapshot.Disk d, ObsConfig.Thresholds th) {
        List<Candidate> c = new ArrayList<>();
        String what = diskName(d.kind());
        if ("ERROR".equals(d.status())) {
            if (d.slowInARow() >= 3) {
                c.add(new Candidate("disk-slow:" + d.kind(), Alert.Severity.WARNING, "The disk of the " + what + " of " + envName + " does not answer", d.error()));
            } else {
                c.add(new Candidate("disk-unreadable:" + d.kind(), Alert.Severity.WARNING, "Cannot check the " + what + " of " + envName, d.error()));
            }
            return c;
        }
        if (d.usedPercent() != null) {
            String detail = String.format("%.0f %% used, %s free of %s", d.usedPercent(), size(d.freeMb()), size(d.totalMb()))
                    + (d.fillMbPerHour() != null && d.fillMbPerHour() > 0 && d.freeMb() != null
                    ? String.format("; at the last hour's pace it is full in about %s", hours(d.freeMb() / d.fillMbPerHour())) : "");
            if (d.usedPercent() >= th.getDiskCriticalPercent()) {
                c.add(new Candidate("disk-full:" + d.kind(), Alert.Severity.CRITICAL, "The disk of the " + what + " of " + envName + " is almost full", detail));
            } else if (d.usedPercent() >= th.getDiskWarningPercent()) {
                c.add(new Candidate("disk-full:" + d.kind(), Alert.Severity.WARNING, "The disk of the " + what + " of " + envName + " is filling up", detail));
            }
        }
        if (d.slowInARow() >= 3) {
            c.add(new Candidate("disk-slow:" + d.kind(), Alert.Severity.WARNING, "The disk of the " + what + " of " + envName + " is slow",
                    "Read " + ms(d.readMs()) + (d.writeMs() == null ? "" : ", write " + ms(d.writeMs()))
                            + " (limits " + th.getDiskReadSlow().toMillis() + " ms read, " + th.getDiskWriteSlow().toMillis()
                            + " ms write), " + d.slowInARow() + " checks in a row"));
        }
        return c;
    }

    /** A disk time: 0.42 ms, 3.1 ms, 45 ms. */
    static String ms(Double v) {
        if (v == null) {
            return "-";
        }
        return (v < 1 ? String.format(Locale.ROOT, "%.2f", v) : v < 10 ? String.format(Locale.ROOT, "%.1f", v) : String.valueOf(Math.round(v))) + " ms";
    }

    private static String size(Long mb) {
        if (mb == null) {
            return "-";
        }
        return mb >= 1024 ? String.format("%.1f GB", mb / 1024d) : mb + " MB";
    }

    private static String hours(double h) {
        return h < 48 ? Math.round(h) + " h" : Math.round(h / 24) + " days";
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

    /**
     * Pauses the alerts of one environment while it is started, stopped or restarted on purpose (the control plane):
     * it is still checked and shown, but nothing is opened or sent until {@link #resume} or the given time. Kept in
     * memory only: a restart of this service ends the pause.
     */
    public void pause(String instanceId, String by, String reason, Instant until) {
        pause(instanceId, by, reason, until, false);
    }

    /**
     * As {@link #pause(String, String, String, Instant)}; endsWhenUp: the pause also ends at the first check that sees
     * EBX up (a planned stop: EBX was started again, by the control plane or otherwise).
     */
    public void pause(String instanceId, String by, String reason, Instant until, boolean endsWhenUp) {
        if (endsWhenUp) {
            untilUp.put(instanceId, false);
        } else {
            untilUp.remove(instanceId);
        }
        ObsConfig.Alerting al = new ObsConfig.Alerting();
        al.setEnabled(false);
        al.setOffBy(by);
        al.setOffAt(Instant.now().truncatedTo(ChronoUnit.SECONDS).toString());
        al.setOffUntil(until.truncatedTo(ChronoUnit.SECONDS).toString());
        al.setOffReason(reason);
        pauses.put(instanceId, al);
    }

    /** Ends a pause of {@link #pause}; alerts apply again from the next check. */
    public void resume(String instanceId) {
        pauses.remove(instanceId);
        untilUp.remove(instanceId);
    }

    /** After a planned stop: EBX was seen stopped since, and answers again now. */
    private boolean stoppedAndBack(String id, Snapshot s) {
        Boolean sawStopped = untilUp.get(id);
        if (sawStopped == null || s.getHealth() == null) {
            return false;
        }
        boolean up = "UP".equals(s.getHealth().status());
        if (!up && !sawStopped) {
            untilUp.put(id, true);
        }
        return up && sawStopped;
    }

    /** A pause of the control plane is on for this environment (for the alerts switch of the screens). */
    public boolean paused(String instanceId) {
        return pauses.containsKey(instanceId);
    }

    /** The alert switch of an environment: a pause of the control plane first, then the settings. */
    private ObsConfig.Alerting alertingOf(ObsConfig.Instance in, Instant now) {
        ObsConfig.Alerting paused = pauses.get(in.getId());
        if (paused != null && !paused.active(now)) {
            return paused;
        }
        if (paused != null) {
            pauses.remove(in.getId(), paused);
        }
        return in.getAlerting();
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
                notifier.closed(a);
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
                notifier.closed(a);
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
        } else {
            notifier.closed(a);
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

    /**
     * Stuck request threads (waiting for the database, a lock or an outside call; ThreadWatch leaves out busy and expected
     * work): a warning, critical when they are many (half the server's request threads, or 10), since EBX then stops
     * answering soon. The detail names the longest one and what it waits for.
     */
    static List<Candidate> threadCandidates(String id, Snapshot.Threads t, Integer maxThreads, ObsConfig.Thresholds th) {
        List<Candidate> out = new ArrayList<>();
        if (t == null || t.stuck() == null || t.stuck().isEmpty()) {
            return out;
        }
        int n = t.stuck().size();
        boolean many = n >= 10 || maxThreads != null && maxThreads > 0 && n * 2 >= maxThreads;
        Snapshot.Stuck first = t.stuck().get(0);
        out.add(new Candidate("jvm-stuck-threads", many ? Alert.Severity.CRITICAL : Alert.Severity.WARNING,
                (n == 1 ? "1 request thread of EBX " + id + " is stuck" : n + " request threads of EBX " + id + " are stuck"),
                "Waiting for more than " + human(th.getStuckThreadAfter().toSeconds()) + ". The longest, " + first.thread() + ", for "
                        + human(first.seconds()) + ": " + causeText(first) + (first.where() != null ? " in " + first.where() : "")
                        + ". Take a thread dump before restarting EBX."));
        return out;
    }

    /** What a stuck thread waits for, in words. */
    static String causeText(Snapshot.Stuck s) {
        return switch (s.cause()) {
            case "lock" -> "waiting for a lock" + (s.detail() != null ? " held by " + s.detail() : "");
            case "database" -> "waiting for the repository database";
            case "network" -> "waiting for an outside call";
            default -> "waiting";
        };
    }

    /**
     * A database connection of EBX idle in an open transaction for longer than obs.thresholds.idle-in-transaction-after
     * (10 min): a warning per data source. Such a transaction holds its locks (other requests wait for them) and, on
     * PostgreSQL, keeps the database from cleaning up; it is almost always code that did not end its transaction.
     */
    static List<Candidate> idleTransactionCandidates(String id, Snapshot.Connections cs, ObsConfig.Thresholds th) {
        List<Candidate> out = new ArrayList<>();
        if (cs == null || th.getIdleInTransactionAfter() == null) {
            return out;
        }
        long limit = th.getIdleInTransactionAfter().toSeconds();
        for (Snapshot.DataSourceUse d : cs.dataSources()) {
            Snapshot.Sessions ss = d.sessions();
            if (d.sharedWith() != null || ss == null || !"OK".equals(ss.status()) || ss.oldestIdleInTransactionSeconds() == null
                    || ss.oldestIdleInTransactionSeconds() < limit) {
                continue;
            }
            out.add(new Candidate("db-idle-in-transaction:" + d.name(), Alert.Severity.WARNING,
                    "A database connection of EBX " + id + " (" + d.name() + ") has been idle in a transaction for " + human(ss.oldestIdleInTransactionSeconds()),
                    (ss.idleInTransaction() == 1 ? "1 connection" : ss.idleInTransaction() + " connections") + " idle in an open transaction"
                            + (ss.idleInTransactionHost() != null ? ", the oldest from " + ss.idleInTransactionHost() : "")
                            + ". It holds its locks, so other requests wait. Take a thread dump to see which code left it open; if it stays, end that session in the database."));
        }
        return out;
    }
}
