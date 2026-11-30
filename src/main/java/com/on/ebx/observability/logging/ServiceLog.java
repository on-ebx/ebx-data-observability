package com.on.ebx.observability.logging;

import com.on.ebx.observability.config.ConfigService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.boot.logging.LogLevel;
import org.springframework.boot.logging.LoggingSystem;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.stereotype.Component;

import java.util.Locale;
import java.util.Map;

/**
 * The detail of the service log, set by {@code obs.logging.level}:
 * <ul>
 *   <li>{@code off} (default): errors only;</li>
 *   <li>{@code info}: start-up, every alert sent (opened, escalated, repeated, resolved) with its reason and where it
 *       went, alerts switched off or on, shut-down, and warnings;</li>
 *   <li>{@code debug}: also one line per check of each environment.</li>
 * </ul>
 * Each line about an environment carries its {@code [env=<id> "<name>"]} tag, so the log can be filtered on it.
 * Spring and the libraries write warnings and errors only. The level is applied at start (before anything is logged)
 * and again whenever the settings change, without a restart.
 */
@Component
public class ServiceLog {

    /** The loggers of this application. */
    public static final String PACKAGE = "com.on.ebx.observability";

    private static final Logger LOG = LoggerFactory.getLogger(ServiceLog.class);

    private final LoggingSystem logging;
    private volatile String applied;

    public ServiceLog(ConfigService config) {
        this.logging = LoggingSystem.get(ServiceLog.class.getClassLoader());
        apply(config.get().getLogging().getLevel());
        config.onChange(c -> apply(c.getLogging().getLevel()));
    }

    /** off (or empty, or unknown) = ERROR, info = INFO, debug = DEBUG; warn and error also work (older settings). */
    public static String logbackLevel(String setting) {
        String s = setting == null ? "" : setting.trim().toLowerCase(Locale.ROOT);
        return switch (s) {
            case "info" -> "INFO";
            case "debug", "trace" -> "DEBUG";
            case "warn", "warning" -> "WARN";
            default -> "ERROR";
        };
    }

    /** True when the value is one of the documented ones. */
    public static boolean known(String setting) {
        String s = setting == null ? "" : setting.trim().toLowerCase(Locale.ROOT);
        return s.isEmpty() || s.equals("off") || s.equals("info") || s.equals("debug") || s.equals("warn") || s.equals("error");
    }

    private void apply(String setting) {
        String level = logbackLevel(setting);
        if (level.equals(applied)) {
            return;
        }
        String before = applied;
        applied = level;
        logging.setLogLevel(PACKAGE, LogLevel.valueOf(level));
        if (before != null) {
            LOG.info("Service log level is now {} (obs.logging.level={})", level, setting == null ? "off" : setting.trim());
        }
    }

    /**
     * At start, before the logging system is set up: logging.level.com.on.ebx.observability from obs.logging.level
     * (read from the settings file), so the first lines already follow it.
     */
    public static class Environment implements EnvironmentPostProcessor, Ordered {
        @Override
        public void postProcessEnvironment(ConfigurableEnvironment env, SpringApplication application) {
            String setting = env.getProperty("obs.logging.level");
            env.getPropertySources().addFirst(new MapPropertySource("obs-logging-level",
                    Map.of("logging.level." + PACKAGE, logbackLevel(setting))));
        }

        @Override
        public int getOrder() {
            return Ordered.LOWEST_PRECEDENCE;   // after the settings file is imported
        }
    }
}
