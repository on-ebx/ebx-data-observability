package com.on.ebx.observability.logging;

import com.on.ebx.observability.config.ConfigService;
import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.web.WebServerConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.io.PrintStream;
import java.time.Duration;
import java.time.Instant;
import java.util.stream.Collectors;

/**
 * The start-up and shut-down lines of the service log (obs.logging.level=info or debug). The start-up line is also
 * printed on the console (console.log of the start scripts) when the log leaves it out, so the scripts can tell
 * the service started even without curl or wget.
 */
@Component
public class Lifecycle {

    private static final Logger LOG = LoggerFactory.getLogger(Lifecycle.class);
    /** Why the service stops, when known (the stop file); otherwise a service manager, Ctrl+C or the system. */
    private static volatile String stopReason;

    private final ConfigService config;
    private final WebServerConfig web;
    private volatile Instant started;

    public Lifecycle(ConfigService config, WebServerConfig web) {
        this.config = config;
        this.web = web;
    }

    public static void stopReason(String why) {
        stopReason = why;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void started() {
        started = Instant.now();
        ObsConfig c = config.get();
        WebServerConfig.Ports p = web.ports();
        String version = Lifecycle.class.getPackage().getImplementationVersion();
        String envs = c.getInstances().stream()
                .map(i -> i.getId() + (i.isEnabled() ? "" : " (off)"))
                .collect(Collectors.joining(", "));
        String line = String.format("STARTED %s%s (%s edition) on %s%s | settings %s | data %s | %d environment(s)%s | Java %s, PID %d",
                c.appName(), version == null ? "" : " " + version, c.isFullEdition() ? "Full" : "Lite",
                p == null || p.http() == null ? "" : "http port " + p.http(),
                p == null || p.https() == null ? "" : (p.http() == null ? "" : " and ") + "https port " + p.https(),
                config.file(), c.getHome(), c.getInstances().size(), envs.isEmpty() ? "" : ": " + envs,
                Runtime.version(), ProcessHandle.current().pid());
        announce(LOG, System.out, line);
    }

    /** The line in the log when it takes info lines; otherwise on the console alone (never twice). */
    static void announce(Logger log, PrintStream console, String line) {
        if (log.isInfoEnabled()) {
            log.info("{}", line);
        } else {
            console.println(line);
            console.flush();
        }
    }

    @EventListener(ContextClosedEvent.class)
    public void stopping() {
        Instant s = started;
        String up = s == null ? "" : " after " + human(Duration.between(s, Instant.now()));
        String why = stopReason != null ? stopReason : "stop requested (service manager, Ctrl+C or system shut-down)";
        LOG.info("STOPPING{}: {}", up, why);
    }

    static String human(Duration d) {
        long m = d.toMinutes();
        if (m < 1) {
            return d.toSeconds() + " s";
        }
        if (m < 120) {
            return m + " min";
        }
        long h = d.toHours();
        return h < 48 ? h + " h " + (m % 60) + " min" : d.toDays() + " days " + (h % 24) + " h";
    }
}
