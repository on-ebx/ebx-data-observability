package com.on.ebx.observability.failover;

import com.on.ebx.observability.alert.Alert;
import com.on.ebx.observability.alert.AlertEngine;
import com.on.ebx.observability.collect.Snapshot;
import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.config.SecretResolver;
import com.on.ebx.observability.notify.NotificationService;
import com.on.ebx.observability.store.ObsStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Both editions: failover of each environment to its own hot standby (EBX "failover with hot standby").
 *
 * <p>The standby EBX already runs with ebx.repository.ownership.mode=failoverstandby and waits (state S). Each
 * environment chooses how it is activated (obs.instances[n].standby.trigger):
 * <ul>
 *   <li><b>manual</b> (default): only when an administrator clicks Activate now.</li>
 *   <li><b>automatic</b>: when the main EBX stays down for a number of checks (default 5), its repository database
 *       answers, and no live EBX holds the repository any more (see {@link RepositoryOwnership}: an EBX that still
 *       holds it with a moving heartbeat is running, only unreachable from here, and is not failed over).</li>
 * </ul>
 * The standby is sent the activation request, the same as
 * {@code curl "http://standby/ebx/?activationKeyFromStandbyMode=KEY"}, then read with
 * {@code ?repositoryInformationRequest} until it owns the repository (state O).
 *
 * <p>EBX makes the hand-over safe: the activated standby asks the main EBX (if it still runs) to shut down cleanly
 * and uses the repository only after that. This service never starts, stops or restarts anything, acts at most
 * once per cooldown and environment, and tells everyone what it did.
 */
@Component
public class FailoverService {

    private static final Logger LOG = LoggerFactory.getLogger(FailoverService.class);

    enum Phase { IDLE, ACTIVATING }

    /** Failover progress of one environment. */
    static final class Tracker {
        int consecutiveFailures;
        long lastAttempt;
        Phase phase = Phase.IDLE;
        long phaseSince;
        volatile String state = "idle";
        // the repository holder's heartbeat, followed while the main is down (automatic failover)
        String holder;
        long holderBeats = -1;
        long holderStillSince;
        String holderText = "";
    }

    /** A holder whose heartbeat count has not moved for this long (or 3 heartbeat intervals, if longer) has stopped. Tests shorten it. */
    public static volatile long heartbeatStoppedMs = 15_000;

    private final ObsStore store;
    private final NotificationService notifier;
    private final StandbyClient standby;
    /** null: ownership cannot be read, so automatic failover never starts */
    private final RepositoryOwnership ownership;
    private final Map<String, Tracker> trackers = new ConcurrentHashMap<>();

    @Autowired
    public FailoverService(ObsStore store, NotificationService notifier, StandbyClient standby, RepositoryOwnership ownership) {
        this.store = store;
        this.notifier = notifier;
        this.standby = standby;
        this.ownership = ownership;
    }

    public FailoverService(ObsStore store, NotificationService notifier, StandbyClient standby) {
        this(store, notifier, standby, null);
    }

    /** One line per environment that has a standby (or "off"). */
    public String state() {
        if (trackers.isEmpty()) {
            return "idle";
        }
        StringBuilder sb = new StringBuilder();
        trackers.forEach((id, t) -> sb.append(sb.length() == 0 ? "" : " · ").append(id).append(": ").append(t.state));
        return sb.toString();
    }

    public String state(String mainId) {
        Tracker t = mainId == null ? null : trackers.get(key(mainId));
        return t == null ? "idle" : t.state;
    }

    private Tracker tracker(String mainId) {
        return trackers.computeIfAbsent(key(mainId), k -> new Tracker());
    }

    private static String key(String id) {
        return id.toLowerCase(Locale.ROOT);
    }

    // ---------------------------------------------------------------- automatic
    /** Called after each check of an environment. */
    public void evaluate(ObsConfig cfg, String mainId, Map<String, Snapshot> latest) {
        FailoverPlan plan = FailoverPlan.of(cfg, mainId);
        if (plan == null) {
            trackers.remove(key(mainId));
            return;
        }
        Tracker t = tracker(mainId);
        synchronized (t) {
            evaluate(cfg, plan, t, latest);
        }
    }

    /** Older entry point: evaluates every environment that has a standby. */
    public void evaluate(ObsConfig cfg, Map<String, Snapshot> latest) {
        for (FailoverPlan p : FailoverPlan.all(cfg)) {
            evaluate(cfg, p.mainId(), latest);
        }
    }

    private void evaluate(ObsConfig cfg, FailoverPlan plan, Tracker t, Map<String, Snapshot> latest) {
        ObsConfig.Failover f = cfg.getFailover();
        if (t.phase != Phase.IDLE) {
            // an activation is under way (automatic, or Activate now): follow it until the standby is up,
            // whatever the main does and even when automatic failover is off
            progress(cfg, plan, t);
            return;
        }
        String main = plan.mainId();
        Snapshot s = latest.get(main);
        if (s == null || s.getCollectedAt() == null) {
            t.state = "waiting for the first check";
            return;
        }
        String h = s.getHealth().status();
        boolean down = "DOWN".equals(h) || "UNREACHABLE".equals(h);
        t.consecutiveFailures = down ? t.consecutiveFailures + 1 : 0;
        if (!plan.automatic()) {
            t.state = down ? "manual: the main EBX is down; use Activate now to fail over" : "manual (Activate now); main is up";
            return;
        }
        if (!down) {
            t.holder = null;
            t.holderBeats = -1;
            t.state = "automatic; main is up, standby ready";
            return;
        }
        // automatic: the repository database must answer, and no live EBX may hold the repository
        if (!"UP".equals(s.getDatabase().status())) {
            t.state = "automatic, not acting: the repository database is " + s.getDatabase().status()
                    + ("OFF".equals(s.getDatabase().status()) ? " (not monitored)" : "");
            return;
        }
        String held = liveHolder(cfg, plan, t);
        if (held != null) {
            t.state = "automatic, not acting: " + held;
            return;
        }
        t.state = "automatic: main down for " + t.consecutiveFailures + " of " + f.getAfterFailures() + " checks; " + t.holderText;
        if (t.consecutiveFailures < Math.max(1, f.getAfterFailures())) {
            return;
        }
        StandbyClient.Info info = standby.info(plan);
        if (info.owner()) {
            t.state = "the standby already owns the repository";
            return;
        }
        if (System.currentTimeMillis() - t.lastAttempt < f.getCooldown().toMillis()) {
            t.state = "failover already attempted; waiting for the cooldown";
            return;
        }
        t.lastAttempt = System.currentTimeMillis();
        sendActivation(cfg, plan, t, s.getLabel() + " has been down for " + t.consecutiveFailures + " checks (" + s.getHealth().error() + "); "
                + "its repository database answers and " + t.holderText);
    }

    /**
     * Reads who holds the repository. Returns why failover must wait (a live EBX holds it, or it cannot be told),
     * or null when the repository is free or its holder's heartbeat has stopped (then t.holderText says which).
     */
    private String liveHolder(ObsConfig cfg, FailoverPlan plan, Tracker t) {
        ObsConfig.Instance in = cfg.findInstance(plan.mainId());
        if (ownership == null || in == null) {
            return "the repository holder cannot be read";
        }
        RepositoryOwnership.Reading r = ownership.read(in);
        if (!r.ok()) {
            t.holder = null;
            t.holderBeats = -1;
            return "who holds the repository cannot be read (" + r.error() + ")";
        }
        if (r.holders().isEmpty()) {
            t.holder = null;
            t.holderBeats = -1;
            t.holderText = "no EBX holds the repository";
            return null;
        }
        long now = System.currentTimeMillis();
        RepositoryOwnership.Holder hold = r.holders().get(0);
        String key = hold.id() + "|" + hold.who();
        if (!key.equals(t.holder) || hold.heartBeats() != t.holderBeats) {
            boolean first = !key.equals(t.holder);
            t.holder = key;
            t.holderBeats = hold.heartBeats();
            t.holderStillSince = now;
            return first ? hold.who() + " holds the repository; reading its heartbeat"
                    : hold.who() + " still holds the repository and its heartbeat is live (" + hold.heartBeats() + "): it runs, only unreachable from here";
        }
        long still = now - t.holderStillSince;
        long limit = Math.max(heartbeatStoppedMs, 3 * Math.max(0, hold.intervalMs()));
        if (still < limit) {
            return hold.who() + " holds the repository; its heartbeat has not moved for " + still / 1000 + " s (stopped after " + limit / 1000 + " s)";
        }
        t.holderText = "the repository holder " + hold.who() + " has had no heartbeat for " + still / 1000 + " s";
        return null;
    }

    /**
     * After the activation request: read ?repositoryInformationRequest=state until the standby owns the repository
     * (O), then its EBX health check until it answers. Then the platform admins of the environment are told it is up.
     */
    private void progress(ObsConfig cfg, FailoverPlan plan, Tracker t) {
        ObsConfig.Failover f = cfg.getFailover();
        StandbyClient.Info info = standby.info(plan);
        long waited = System.currentTimeMillis() - t.phaseSince;
        boolean late = waited > f.getActivationTimeout().toMillis();
        String minutes = f.getActivationTimeout().toMinutes() + " min";
        if (info.owner() && standby.healthy(plan)) {
            finished(cfg, plan, t, "Failover done: the standby of " + name(cfg, plan) + " is up",
                    "The standby at " + plan.address() + " owns the repository (state O"
                            + (info.heartBeats() == null ? "" : ", " + info.heartBeats() + " heartbeats") + ") and its EBX answers. "
                            + "Users can work on it now. Bring the main EBX back as a standby before switching again."
                            + (info.details() == null ? "" : "\nStandby details: " + info.details()));
        } else if (info.owner() && late) {
            t.phase = Phase.IDLE;
            t.state = "the standby owns the repository, but its EBX health check does not answer";
            event(plan, "ERROR", t.state);
            announce(cfg, plan, "Failover: the standby of " + name(cfg, plan) + " owns the repository but EBX does not answer",
                    "The standby at " + plan.address() + " took the repository (state O) but its health check did not answer within "
                            + minutes + ". Check the standby Tomcat and its EBX logs."
                            + (info.details() == null ? "" : "\nStandby details: " + info.details()));
        } else if (info.owner()) {
            t.state = "the standby owns the repository; waiting for its EBX to answer (" + waited / 1000 + " s)";
        } else if ("N".equals(info.state()) && late) {
            t.phase = Phase.IDLE;
            t.state = "the standby could not take the repository: another EBX still holds it";
            event(plan, "ERROR", t.state);
            announce(cfg, plan, "Failover stopped: the main EBX of " + name(cfg, plan) + " did not hand over the repository",
                    "The standby was activated but another EBX still holds the repository. Check whether the main EBX is still running "
                            + "(it hands over only after a clean shutdown), and the 'Repository connection log' in EBX Administration."
                            + (info.details() == null ? "" : "\nStandby details: " + info.details()));
        } else if (late) {
            t.phase = Phase.IDLE;
            t.state = "the standby did not take over within " + minutes + ": " + info.describe();
            event(plan, "ERROR", "the standby did not take over within " + minutes + ": " + info.describeWithDetails());
            announce(cfg, plan, "Failover: the standby of " + name(cfg, plan) + " did not take over", info.describeWithDetails().equals(info.describe())
                    ? t.state + "." : "The standby did not take over within " + minutes + ": " + info.describeWithDetails());
        } else {
            t.state = "activation sent " + waited / 1000 + " s ago; standby " + info.describe();
        }
    }

    // ---------------------------------------------------------------- manual (Configuration > Failover)
    /** Reads the standby's repository state and checks the key, without changing anything. */
    public Map<String, Object> test(ObsConfig cfg, String mainId, SecretResolver secrets) {
        Map<String, Object> out = new LinkedHashMap<>();
        FailoverPlan plan = FailoverPlan.of(cfg, mainId);
        if (plan == null) {
            out.put("error", "This environment has no standby. Choose Remote activation, then Save.");
            return out;
        }
        out.put("standbyAddress", plan.address());
        out.put("tlsCertificate", plan.tlsCertificate());
        out.put("certificateNotChecked", plan.anyCertificate());
        StandbyClient.Info info = standby.info(plan);
        out.put("answered", info.answered());
        out.put("state", info.state());
        out.put("standby", info.describe());
        out.put("heartBeats", info.heartBeats());
        out.put("details", info.details());
        String keyText;
        boolean keyOk = false;
        try {
            String p = StandbyClient.keyProblem(secrets.resolve(plan.activationKey()));
            keyOk = p == null;
            keyText = keyOk ? "set (" + SecretResolver.describe(plan.activationKey()) + ")" : p;
        } catch (Exception e) {
            keyText = "cannot be read: " + e.getMessage();
        }
        out.put("key", keyText);
        out.put("keyOk", keyOk);
        out.put("ready", info.waiting() && keyOk);
        out.put("trigger", plan.automatic() ? "automatic" : "manual");
        ObsConfig.Instance in = cfg.findInstance(mainId);
        if (ownership != null && in != null) {
            RepositoryOwnership.Reading r = ownership.read(in);
            out.put("ownershipOk", r.ok());
            out.put("ownership", !r.ok() ? r.error() : r.holders().isEmpty() ? "free: no EBX holds it (" + r.table() + ")"
                    : "held by " + r.holders().get(0).who() + ", " + r.holders().get(0).heartBeats() + " heartbeats (" + r.table() + ")");
        }
        return out;
    }

    /** Activates the standby of an environment now (an administrator asked), whatever the state of its main EBX. */
    public StandbyClient.Activation activateNow(ObsConfig cfg, String mainId, String who) {
        FailoverPlan plan = FailoverPlan.of(cfg, mainId);
        if (plan == null) {
            return new StandbyClient.Activation(false, 0, "This environment has no standby to activate.");
        }
        Tracker t = tracker(mainId);
        synchronized (t) {
            StandbyClient.Info info = standby.info(plan);
            if (info.owner()) {
                return new StandbyClient.Activation(false, info.httpStatus(), "The standby already owns the repository; nothing to do.");
            }
            t.lastAttempt = System.currentTimeMillis();
            return sendActivation(cfg, plan, t, "requested by " + (who == null ? "an administrator" : who) + " from the Configuration page");
        }
    }

    // ---------------------------------------------------------------- steps
    private StandbyClient.Activation sendActivation(ObsConfig cfg, FailoverPlan plan, Tracker t, String why) {
        StandbyClient.Info before = standby.info(plan);   // state, heartbeats and details just before the hand-over
        String beforeText = "\nStandby before activation: " + before.describeWithDetails()
                + (before.heartBeats() == null ? "" : " (" + before.heartBeats() + " heartbeats)")
                + (plan.anyCertificate() ? "\nNote: the standby's HTTPS certificate was not checked (tls-certificate=any)." : "");
        StandbyClient.Activation a = standby.activate(plan);
        if (a.accepted()) {
            enter(t, Phase.ACTIVATING);
            t.state = a.message() + "; waiting for the standby to own the repository";
            LOG.warn("FAILOVER {}: activation request sent to {} ({})", plan.mainId(), plan.address(), why);
            event(plan, "WARN", "Activation request sent to the standby (" + why + "): " + a.message() + beforeText.replace('\n', ' '));
            announce(cfg, plan, "Failover: the standby of " + name(cfg, plan) + " is being activated",
                    "Reason: " + why + ". The standby was sent the activation request; the main EBX, if it still runs, is asked by EBX "
                            + "to shut down cleanly and hand over the repository. A second message follows when the standby is up." + beforeText);
        } else {
            t.phase = Phase.IDLE;
            t.state = "activation failed: " + a.message();
            LOG.error("FAILOVER {}: activation failed: {}", plan.mainId(), a.message());
            event(plan, "ERROR", "Standby activation failed: " + a.message());
            announce(cfg, plan, "Failover could not activate the standby of " + name(cfg, plan), "Reason for failing over: " + why + ". " + a.message() + beforeText);
        }
        return a;
    }

    private void finished(ObsConfig cfg, FailoverPlan plan, Tracker t, String title, String detail) {
        t.phase = Phase.IDLE;
        t.state = "the standby is up and owns the repository";
        LOG.warn("FAILOVER {}: {}", plan.mainId(), title);
        event(plan, "WARN", title);
        announce(cfg, plan, title, detail);
    }

    private static void enter(Tracker t, Phase p) {
        t.phase = p;
        t.phaseSince = System.currentTimeMillis();
    }

    private static String name(ObsConfig cfg, FailoverPlan plan) {
        ObsConfig.Instance in = cfg.findInstance(plan.mainId());
        return in == null ? plan.mainId() : in.displayName();
    }

    private void event(FailoverPlan plan, String level, String text) {
        store.event(plan.mainId(), "failover", "failover", level, text, null, Instant.now());
    }

    private void announce(ObsConfig cfg, FailoverPlan plan, String title, String detail) {
        ObsConfig.Instance in = cfg.findInstance(plan.mainId());
        if (in == null) {
            return;
        }
        Alert a = new Alert();
        a.setId(UUID.randomUUID().toString().substring(0, 8));
        a.setInstance(in.getId());
        a.setEnvironment(in.getEnvironment());
        a.setRuleKey("failover");
        a.setSeverity(Alert.Severity.CRITICAL);
        a.setStatus(Alert.Status.OPEN);
        a.setTitle(title);
        a.setDetail(detail);
        a.setFirstSeen(Instant.now());
        a.setLastSeen(Instant.now());
        a.setOccurrences(1);
        notifier.send(cfg, in, a, AlertEngine.Kind.OPENED);
    }
}
