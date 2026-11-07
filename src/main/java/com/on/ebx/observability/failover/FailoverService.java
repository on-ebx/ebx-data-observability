package com.on.ebx.observability.failover;

import com.on.ebx.observability.alert.Alert;
import com.on.ebx.observability.alert.AlertEngine;
import com.on.ebx.observability.collect.Snapshot;
import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.notify.NotificationService;
import com.on.ebx.observability.store.ObsStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Both editions: when the main EBX stays down for a number of checks (default 5)
 * and its repository database still answers, runs the
 * configured command that starts the standby EBX (Tomcat started with
 * ebx.repository.ownership.mode=failoverstandby). It never stops or restarts
 * anything, runs at most once per cooldown, and tells everyone it did so.
 */
@Component
public class FailoverService {

    private static final Logger LOG = LoggerFactory.getLogger(FailoverService.class);

    private final ObsStore store;
    private final NotificationService notifier;
    private int consecutiveFailures;
    private long lastStart;
    private volatile String state = "idle";

    public FailoverService(ObsStore store, NotificationService notifier) {
        this.store = store;
        this.notifier = notifier;
    }

    public String state() {
        return state;
    }

    public synchronized void evaluate(ObsConfig cfg, Map<String, Snapshot> latest) {
        ObsConfig.Failover f = cfg.getFailover();
        if (!f.isEnabled() || f.getInstance() == null) {
            state = "off";
            return;
        }
        Snapshot main = latest.get(f.getInstance());
        if (main == null || main.getCollectedAt() == null) {
            state = "waiting for the first check of " + f.getInstance();
            return;
        }
        String h = main.getHealth().status();
        boolean down = "DOWN".equals(h) || "UNREACHABLE".equals(h);
        consecutiveFailures = down ? consecutiveFailures + 1 : 0;
        if (!down) {
            state = "main " + f.getInstance() + " is up";
            return;
        }
        state = "main " + f.getInstance() + " down for " + consecutiveFailures + " of " + f.getAfterFailures() + " checks";
        if (consecutiveFailures < Math.max(1, f.getAfterFailures())) {
            return;
        }
        Snapshot standby = f.getStandby() == null ? null : latest.get(f.getStandby());
        if (standby != null && "UP".equals(standby.getHealth().status())) {
            state = "standby " + f.getStandby() + " is already up";
            return;
        }
        if (f.isRequireDatabaseUp() && !"UP".equals(main.getDatabase().status())) {
            state = "not starting the standby: the repository database is " + main.getDatabase().status();
            return;
        }
        if (System.currentTimeMillis() - lastStart < f.getCooldown().toMillis()) {
            state = "standby start already attempted; waiting for the cooldown";
            return;
        }
        if (f.getStartCommand() == null || f.getStartCommand().isBlank()) {
            state = "no start command configured";
            return;
        }
        lastStart = System.currentTimeMillis();
        start(cfg, f, main);
    }

    private void start(ObsConfig cfg, ObsConfig.Failover f, Snapshot main) {
        boolean windows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
        List<String> cmd = windows ? List.of("cmd.exe", "/c", f.getStartCommand()) : List.of("/bin/sh", "-c", f.getStartCommand());
        try {
            Path logDir = cfg.logsDir();
            Files.createDirectories(logDir);
            File out = logDir.resolve("failover-" + System.currentTimeMillis() + ".log").toFile();
            ProcessBuilder pb = new ProcessBuilder(cmd).redirectErrorStream(true).redirectOutput(out);
            if (f.getWorkingDir() != null && !f.getWorkingDir().isBlank()) {
                pb.directory(new File(f.getWorkingDir()));
            }
            pb.start();
            state = "standby start command launched at " + Instant.now() + " (output: " + out + ")";
            LOG.warn("FAILOVER: {} down for {} checks; started standby with: {}", f.getInstance(), consecutiveFailures, f.getStartCommand());
            store.event(f.getInstance(), "failover", "failover", "WARN", "Standby start command launched: " + f.getStartCommand(), null, Instant.now());
            announce(cfg, f, "Failover: standby EBX " + (f.getStandby() == null ? "" : f.getStandby() + " ") + "is being started",
                    f.getInstance() + " has been down for " + consecutiveFailures + " checks (" + main.getHealth().error()
                            + "). The standby start command was launched; output in " + out + ".");
        } catch (Exception e) {
            state = "standby start failed: " + e.getMessage();
            LOG.error("FAILOVER start failed", e);
            store.event(f.getInstance(), "failover", "failover", "ERROR", "Standby start failed: " + e.getMessage(), null, Instant.now());
            announce(cfg, f, "Failover could not start the standby EBX", e.getMessage());
        }
    }

    private void announce(ObsConfig cfg, ObsConfig.Failover f, String title, String detail) {
        ObsConfig.Instance in = cfg.findInstance(f.getInstance());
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
