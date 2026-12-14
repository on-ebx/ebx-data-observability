package com.on.ebx.observability.api;

import com.on.ebx.observability.config.ConfigService;
import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.web.WebServerConfig;
import org.springframework.boot.system.ApplicationHome;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.InputStream;
import java.lang.management.ManagementFactory;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;

/**
 * About this service: its version, edition and how long it has run, for everyone signed in (the version in the top
 * bar); for administrators also where it runs from, the settings file, the data and log folders, the ports, Java and
 * the operating system (Configuration &gt; Server and storage, and the support details to copy). Read only.
 */
@RestController
@RequestMapping("/api/v1")
public class AboutController {

    /** Shown when the service runs from the sources (an IDE), where no version is written yet. */
    static final String DEV = "development build";

    private final ConfigService config;
    private final WebServerConfig web;
    private final String version;

    public AboutController(ConfigService config, WebServerConfig web) {
        this.config = config;
        this.web = web;
        this.version = version();
    }

    @GetMapping("/about")
    public Map<String, Object> about(Authentication who) {
        ObsConfig c = config.get();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("product", c.appName());
        out.put("version", version);
        out.put("edition", c.isFullEdition() ? "Full" : "Lite");
        long start = ManagementFactory.getRuntimeMXBean().getStartTime();
        out.put("startedAt", Instant.ofEpochMilli(start).toString());
        out.put("upSeconds", Math.max(0, (System.currentTimeMillis() - start) / 1000));
        if (!ConfigController.isAdmin(who)) {
            return out;   // folders and the machine describe the server: administrators only
        }
        out.put("java", Runtime.version().toString() + " (" + System.getProperty("java.vendor", "") + ")");
        out.put("os", System.getProperty("os.name", "") + " " + System.getProperty("os.version", "") + " (" + System.getProperty("os.arch", "") + ")");
        out.put("pid", ProcessHandle.current().pid());
        out.put("runsAs", System.getProperty("user.name", ""));
        out.put("installedIn", installFolder().toString());
        out.put("workingFolder", Path.of("").toAbsolutePath().normalize().toString());
        out.put("settingsFile", config.file().toAbsolutePath().normalize().toString());
        out.put("dataFolder", c.homeDir().toString());
        out.put("logsFolder", c.logsDir().toString());
        WebServerConfig.Ports p = web.ports();
        if (p != null) {
            out.put("httpPort", p.http());
            out.put("httpsPort", p.https());
        }
        return out;
    }

    /** The folder of the application jar (the installation); the sources' output folder when run from an IDE. */
    static Path installFolder() {
        try {
            return new ApplicationHome(AboutController.class).getDir().toPath().toAbsolutePath().normalize();
        } catch (RuntimeException e) {
            return Path.of("").toAbsolutePath().normalize();
        }
    }

    /** The version written in the jar (manifest, else the Maven build's properties); DEV from the sources. */
    static String version() {
        String v = AboutController.class.getPackage().getImplementationVersion();
        if (v != null && !v.isBlank()) {
            return v;
        }
        try (InputStream in = AboutController.class.getResourceAsStream("/META-INF/maven/com.on.ebx.observability/ebx-data-observability/pom.properties")) {
            if (in != null) {
                Properties p = new Properties();
                p.load(in);
                String m = p.getProperty("version");
                if (m != null && !m.isBlank()) {
                    return m;
                }
            }
        } catch (Exception ignored) {
            // no build information
        }
        return DEV;
    }
}
