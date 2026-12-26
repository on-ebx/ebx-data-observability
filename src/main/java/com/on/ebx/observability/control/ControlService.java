package com.on.ebx.observability.control;

import com.on.ebx.observability.access.AuditNote;
import com.on.ebx.observability.alert.AlertEngine;
import com.on.ebx.observability.collect.CollectorService;
import com.on.ebx.observability.collect.Snapshot;
import com.on.ebx.observability.config.ConfigService;
import com.on.ebx.observability.config.ControlChecks;
import com.on.ebx.observability.config.ControlOptions;
import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.config.SecretResolver;
import com.on.ebx.observability.store.ObsStore;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Function;

/**
 * The control plane: runs the actions an administrator defined, when an operator asks, one at a time per environment,
 * off the request thread and within a time limit. Starting, stopping or restarting EBX pauses its alerts (it is
 * expected to go down) and, after a start or restart, waits for EBX to answer again before saying it is done, so the
 * operator sees "EBX is up again after 94 s" rather than a false alarm. Every run is recorded in Events and the audit
 * trail, with who ran it and why.
 */
@Service
public class ControlService {

    private static final Logger LOG = LoggerFactory.getLogger(ControlService.class);
    /** Runs kept for the screen, newest first. */
    static final int KEEP = 50;
    /** After a stop, alerts stay paused until the environment is started again, at most this long. */
    static final Duration STOPPED_PAUSE = Duration.ofHours(24);
    /** How often EBX's health is looked at while waiting for it; tests shorten it. */
    static volatile long healthPollMs = 5000;

    /** What the health check last saw: its status (UP, DOWN, STARTING...) and when. */
    record Seen(String status, Instant at) { }

    /** An action as operators see it (never a secret, a host or a command). */
    public record ActionView(String id, String label, String environment, String environmentName, String environmentType,
                             String kind, String type, String confirm, List<String> problems, boolean busy) { }

    private final ConfigService config;
    private final SecretResolver secrets;
    private final AlertEngine alerts;
    private final ObsStore store;
    private final ApplicationEventPublisher events;
    private final Function<String, Seen> health;
    private final Map<String, Runner> runners;
    private final Deque<ControlRun> runs = new ArrayDeque<>();
    private final ExecutorService workers = Executors.newFixedThreadPool(4, r -> {
        Thread t = new Thread(r, "obs-control");
        t.setDaemon(true);
        return t;
    });

    @Autowired
    public ControlService(ConfigService config, SecretResolver secrets, AlertEngine alerts, ObsStore store, CollectorService collector,
                          ApplicationEventPublisher events) {
        this(config, secrets, alerts, store, events, id -> seen(collector.latest(id)), Runners.all());
    }

    ControlService(ConfigService config, SecretResolver secrets, AlertEngine alerts, ObsStore store, ApplicationEventPublisher events,
                   Function<String, Seen> health, Map<String, Runner> runners) {
        this.config = config;
        this.secrets = secrets;
        this.alerts = alerts;
        this.store = store;
        this.events = events;
        this.health = health;
        this.runners = runners;
    }

    private static Seen seen(Snapshot s) {
        return s == null || s.getHealth() == null ? null : new Seen(s.getHealth().status(), s.getCollectedAt());
    }

    /** The actions, for operators; refused when the control plane is switched off. */
    public List<ActionView> actions() {
        ControlOptions c = enabled();
        Set<String> busy = busyEnvironments();
        Set<String> envs = environmentIds();
        return c.getActions().stream().map(a -> view(a, envs, busy)).toList();
    }

    /** The last runs, newest first, without their output (the terminal asks for it: {@link #output}). */
    public List<ControlRun.View> runs() {
        enabled();
        synchronized (runs) {
            return runs.stream().map(ControlRun::summary).toList();
        }
    }

    public ControlRun.View run(String id) {
        enabled();
        synchronized (runs) {
            return runs.stream().filter(r -> r.id().equals(id)).findFirst().map(ControlRun::view)
                    .orElseThrow(() -> new NoSuchElementException("No run " + id + " (only the last " + KEEP + " are kept)."));
        }
    }

    /** The terminal lines of a run after the first {@code since}, for the screen to follow it as it runs. */
    public ControlRun.Output output(String id, long since) {
        enabled();
        synchronized (runs) {
            return runs.stream().filter(r -> r.id().equals(id)).findFirst().map(r -> r.output(Math.max(0, since)))
                    .orElseThrow(() -> new NoSuchElementException("No run " + id + " (only the last " + KEEP + " are kept)."));
        }
    }

    /**
     * Starts an action for an operator. The reason is required; the confirmation is the environment's name when the
     * action asks for it to be typed. Refused (409) while another action runs on the same environment.
     */
    public ControlRun.View start(String actionId, String by, String reason, String confirmation) {
        ControlOptions c = enabled();
        ControlOptions.Action a = c.action(actionId);
        if (a == null) {
            throw new NoSuchElementException("No action " + actionId + ".");
        }
        List<String> problems = ControlChecks.problems(a, environmentIds());
        if (!problems.isEmpty()) {
            throw new IllegalStateException("This action cannot run: " + String.join(" ", problems) + " An administrator fixes it in Configuration, Control plane.");
        }
        String why = reason == null ? "" : reason.trim().replaceAll("[\\r\\n]+", " ");
        if (why.length() < 3 || why.length() > 300) {
            throw new IllegalArgumentException("Say why you run it (3 to 300 characters): it is kept in the audit trail.");
        }
        ObsConfig.Instance env = config.get().findInstance(a.getEnvironment());
        if ("type-name".equals(confirm(a, env)) && !confirmed(confirmation, env)) {
            throw new IllegalArgumentException("Type the name of the environment, " + env.displayName() + ", to confirm.");
        }
        ControlRun run;
        synchronized (runs) {
            ControlRun other = runs.stream().filter(r -> r.active() && r.environment().equals(env.getId())).findFirst().orElse(null);
            if (other != null) {
                throw new IllegalStateException(other.label() + " of " + env.displayName() + ", started by " + other.by()
                        + ", is still running: wait for it to end.");
            }
            run = new ControlRun(a.getId(), label(a), env.getId(), a.effectiveKind(), by, why);
            runs.addFirst(run);
            while (runs.size() > KEEP) {
                runs.removeLast();
            }
        }
        record(run, "INFO", by + " started " + run.label() + " of " + env.displayName() + " (reason: " + why + ")");
        Duration limit = a.getTimeout() != null ? a.getTimeout() : c.getTimeout();
        workers.submit(() -> execute(run, a, env, limit, c.getHealthWait()));
        return run.view();
    }

    /** Runs the action, then follows EBX's health; never throws (the run says what happened). */
    void execute(ControlRun run, ControlOptions.Action a, ObsConfig.Instance env, Duration limit, Duration healthWait) {
        String kind = a.effectiveKind();
        if (a.changesEbx()) {
            Duration pause = "stop".equals(kind) ? STOPPED_PAUSE : limit.plus(healthWait);
            alerts.pause(env.getId(), run.by(), "Planned " + kind + " (control plane): " + run.reason(), Instant.now().plus(pause), "stop".equals(kind));
        }
        try {
            runners.get(a.effectiveType()).run(a, step(run, Instant.now().plus(limit)));
            if ("stop".equals(kind)) {
                finish(run, env, ControlRun.State.DONE, "EBX of " + env.displayName() + " is stopped. Its alerts stay paused until it answers again "
                        + "(started by the control plane or otherwise), at most 24 h, or until an administrator turns them on.");
            } else if (a.changesEbx()) {
                run.waiting("Waiting for EBX to answer again.");
                waitHealthy(run, env, healthWait);
            } else {
                finish(run, env, ControlRun.State.DONE, run.label() + " succeeded.");
            }
        } catch (Runner.TimedOut e) {
            finish(run, env, ControlRun.State.TIMED_OUT, e.getMessage());
        } catch (Runner.Failed | IllegalArgumentException e) {
            finish(run, env, ControlRun.State.FAILED, e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            finish(run, env, ControlRun.State.FAILED, "Stopped: EBX Observability is shutting down.");
        } catch (Exception | LinkageError e) {
            LOG.warn("Control action {} failed", a.getId(), e);
            finish(run, env, ControlRun.State.FAILED, "Could not run: " + e.getMessage());
        }
    }

    /** Waits until a check after now sees EBX UP, or the wait is over. */
    private void waitHealthy(ControlRun run, ObsConfig.Instance env, Duration wait) throws InterruptedException {
        Instant since = Instant.now();
        Instant until = since.plus(wait);
        while (Instant.now().isBefore(until)) {
            Seen s = health.apply(env.getId());
            if (s != null && s.at() != null && s.at().isAfter(since) && "UP".equals(s.status())) {
                long sec = Duration.between(since, s.at()).toSeconds();
                finish(run, env, ControlRun.State.DONE, run.label() + " done: EBX of " + env.displayName() + " answers again after " + sec + " s.");
                return;
            }
            Thread.sleep(Math.min(healthPollMs, Math.max(1, Duration.between(Instant.now(), until).toMillis())));
        }
        finish(run, env, ControlRun.State.FAILED, "EBX of " + env.displayName() + " did not answer within " + wait.toMinutes()
                + " min after the " + run.kind() + ": look at its server log (Diagnostics), then try again.");
    }

    /** Ends a run: alerts back on unless EBX was stopped on purpose, one event and one audit entry. */
    private void finish(ControlRun run, ObsConfig.Instance env, ControlRun.State state, String message) {
        boolean stopped = state == ControlRun.State.DONE && "stop".equals(run.kind());
        if (!stopped) {
            alerts.resume(env.getId());
        }
        run.end(state, message);
        String level = state == ControlRun.State.DONE ? "INFO" : "WARN";
        record(run, level, run.label() + " of " + env.displayName() + " by " + run.by() + ": "
                + state.name().toLowerCase(Locale.ROOT).replace('_', ' ') + " after " + run.view().seconds() + " s. " + message);
    }

    private void record(ControlRun run, String level, String message) {
        run.log(message);
        events.publishEvent(new AuditNote(level, "Control plane: " + message));
        try {
            store.event(run.environment(), "control", "control", level, message, null, Instant.now());
        } catch (Exception e) {
            LOG.warn("Control event not recorded ({}): {}", e.getMessage(), message);
        }
    }

    private Runner.Step step(ControlRun run, Instant deadline) {
        return new Runner.Step() {
            @Override public void log(String line) { run.log(line); }
            @Override public void link(String url) { run.link(url); }
            @Override public Instant deadline() { return deadline; }
            @Override public String secret(String reference) throws Runner.Failed {
                String v = reference == null ? null : secrets.resolve(reference);
                if (v == null || v.isBlank()) {
                    throw new Runner.Failed("The token of this action is missing or cannot be read: set it in Configuration, Control plane.");
                }
                return v;
            }
        };
    }

    private ActionView view(ControlOptions.Action a, Set<String> envs, Set<String> busy) {
        ObsConfig.Instance env = config.get().findInstance(a.getEnvironment());
        return new ActionView(a.getId(), label(a), a.getEnvironment(), env == null ? a.getEnvironment() : env.displayName(),
                env == null ? null : env.getEnvironment(), a.effectiveKind(), a.effectiveType(), confirm(a, env),
                ControlChecks.problems(a, envs), busy.contains(a.getEnvironment()));
    }

    /** How the operator confirms: as set, else typing the name for production and a click elsewhere. */
    static String confirm(ControlOptions.Action a, ObsConfig.Instance env) {
        if (a.getConfirm() != null && !a.getConfirm().isBlank()) {
            return a.getConfirm().trim();
        }
        return env != null && "prod".equalsIgnoreCase(env.getEnvironment()) ? "type-name" : "click";
    }

    private static boolean confirmed(String typed, ObsConfig.Instance env) {
        String t = typed == null ? "" : typed.trim();
        return t.equalsIgnoreCase(env.displayName()) || t.equalsIgnoreCase(env.getId());
    }

    /** "Restart prod" when the action has no label. */
    static String label(ControlOptions.Action a) {
        if (a.getLabel() != null && !a.getLabel().isBlank()) {
            return a.getLabel().trim();
        }
        String k = a.effectiveKind();
        return k.isEmpty() ? a.getId() : Character.toUpperCase(k.charAt(0)) + k.substring(1) + " (" + a.getId() + ")";
    }

    private ControlOptions enabled() {
        ControlOptions c = config.get().getControl();
        if (!c.isEnabled()) {
            throw new NoSuchElementException("The control plane is switched off (obs.control.enabled=false).");
        }
        return c;
    }

    private Set<String> environmentIds() {
        Set<String> ids = new HashSet<>();
        config.get().getInstances().forEach(i -> ids.add(i.getId()));
        return ids;
    }

    private Set<String> busyEnvironments() {
        Set<String> out = new HashSet<>();
        synchronized (runs) {
            runs.stream().filter(ControlRun::active).forEach(r -> out.add(r.environment()));
        }
        return out;
    }

    @PreDestroy
    void stop() {
        workers.shutdownNow();
    }
}
