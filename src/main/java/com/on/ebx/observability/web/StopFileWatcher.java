package com.on.ebx.observability.web;

import com.on.ebx.observability.config.ConfigService;
import com.on.ebx.observability.logging.Lifecycle;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ApplicationContext;
import org.springframework.stereotype.Component;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Polite stop for the stop scripts: when {@code <obs.home>/ebx-data-observability.stop}
 * appears, the service writes what it still holds (store buffer, digests) and exits
 * normally. Only someone who can write in the service folder can stop it this way.
 */
@Component
public class StopFileWatcher {

    private static final Logger LOG = LoggerFactory.getLogger(StopFileWatcher.class);
    public static final String FILE_NAME = "ebx-data-observability.stop";

    private final ConfigService config;
    private final ApplicationContext context;
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "obs-stop-watch");
        t.setDaemon(true);
        return t;
    });

    public StopFileWatcher(ConfigService config, ApplicationContext context) {
        this.config = config;
        this.context = context;
    }

    @PostConstruct
    void start() {
        // a stop file left over from an earlier run must not stop this one
        try {
            Files.deleteIfExists(stopFile());
        } catch (Exception e) {
            LOG.debug("old stop file: {}", e.getMessage());
        }
        timer.scheduleWithFixedDelay(this::check, 2, 1, TimeUnit.SECONDS);
    }

    @PreDestroy
    void stop() {
        timer.shutdownNow();
    }

    Path stopFile() {
        return config.get().homeDir().resolve(FILE_NAME);
    }

    private void check() {
        Path f = stopFile();
        if (!Files.exists(f)) {
            return;
        }
        try {
            Files.deleteIfExists(f);
        } catch (Exception ignored) {
            // the stop script removes it too
        }
        LOG.info("Stop requested ({}); shutting down.", f);
        Lifecycle.stopReason("stop requested with the stop script (" + f.getFileName() + ")");
        timer.shutdown();
        Thread t = new Thread(() -> System.exit(SpringApplication.exit(context, () -> 0)), "obs-shutdown");
        t.setDaemon(false);
        t.start();
    }
}
