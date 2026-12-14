package com.on.ebx.observability.api;

import com.on.ebx.observability.config.ConfigService;
import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.config.SecretResolver;
import com.on.ebx.observability.store.ObsStore;
import com.on.ebx.observability.web.WebServerConfig;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/** Configuration > Server and storage (administrators): where everything is kept, clean-up, and the web server's ports. */
@RestController
@RequestMapping("/api/v1")
public class StorageController {

    private final ConfigService config;
    private final ObsStore store;
    private final SecretResolver secrets;
    private final WebServerConfig web;

    public StorageController(ConfigService config, ObsStore store, SecretResolver secrets, WebServerConfig web) {
        this.config = config;
        this.store = store;
        this.secrets = secrets;
        this.web = web;
    }

    // ---------------------------------------------------------------- storage: where everything is, and clean-up
    @GetMapping("/admin/storage")
    public Map<String, Object> storage() {
        ObsConfig c = config.get();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("home", c.homeDir().toString());
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("file", store.file().toString());
        data.put("bytes", store.sizeOnDisk());
        data.put("rows", store.counts());
        Long oldest = store.oldest();
        data.put("oldest", oldest == null ? null : Instant.ofEpochMilli(oldest).toString());
        data.put("retention", Durations.text(c.getStore().getRetention()));
        data.put("auditRetention", Durations.text(c.getStore().getAuditRetention()));
        data.put("rawRetention", Durations.text(c.getStore().getRawRetention()));
        data.put("memoryLimit", c.getStore().getMemoryLimit());
        out.put("data", data);
        Map<String, Object> logs = new LinkedHashMap<>();
        logs.put("dir", c.logsDir().toString());
        long bytes = 0;
        int count = 0;
        if (Files.isDirectory(c.logsDir())) {
            try (Stream<Path> st = Files.list(c.logsDir())) {
                for (Path p : st.filter(Files::isRegularFile).toList()) {
                    count++;
                    bytes += Files.size(p);
                }
            } catch (IOException e) {
                logs.put("error", e.getMessage());
            }
        }
        logs.put("files", count);
        logs.put("bytes", bytes);
        logs.put("keepDays", c.getLogging().getKeepDays());
        logs.put("maxTotalSize", c.getLogging().getMaxTotalSize());
        logs.put("level", c.getLogging().getLevel());
        out.put("logs", logs);
        out.put("secretsDir", c.secretsDir().toString());
        out.put("configFile", config.file().toString());
        return out;
    }

    /** Deletes old log files; the files the service is writing right now are kept. */
    @PostMapping("/admin/storage/clear-logs")
    public Map<String, Object> clearLogs() throws IOException {
        Path dir = config.get().logsDir();
        Set<String> active = Set.of("ebx-data-observability.log", "console.log");
        int deleted = 0;
        long bytes = 0;
        if (Files.isDirectory(dir)) {
            try (Stream<Path> st = Files.list(dir)) {
                for (Path p : st.filter(Files::isRegularFile).toList()) {
                    if (active.contains(p.getFileName().toString())) {
                        continue;
                    }
                    try {
                        long size = Files.size(p);
                        Files.delete(p);
                        deleted++;
                        bytes += size;
                    } catch (IOException inUse) {
                        // still open (Windows): left for the next clean-up
                    }
                }
            }
        }
        return Map.of("deleted", deleted, "bytes", bytes);
    }

    /** Empties the monitoring history; settings, open alerts and known-issue rules are kept. */
    @PostMapping("/admin/storage/clear-history")
    public Map<String, Object> clearHistory() {
        return Map.of("rows", store.clearHistory());
    }

    // ---------------------------------------------------------------- web server ports (applied at start)
    @GetMapping("/admin/server")
    public Map<String, Object> server() {
        ObsConfig.Server srv = config.get().getServer();
        ObsConfig.Https https = srv.getHttps();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("port", config.filePort());   // the file's value: a --port given at start is in "overrides"
        out.put("address", srv.getAddress());
        out.put("httpEnabled", srv.getHttp().isEnabled());
        out.put("httpsEnabled", https.isEnabled());
        out.put("httpsPort", https.getPort());
        out.put("keyStore", https.getKeyStore());
        out.put("keyStoreType", https.getKeyStoreType());
        out.put("keyStorePassword", SecretResolver.describe(https.getKeyStorePassword()));
        out.put("keyAlias", https.getKeyAlias());
        out.put("redirectHttp", https.isRedirectHttp());
        out.put("keyStoreProblem", https.isEnabled() ? WebServerConfig.checkKeyStore(https, secrets) : null);
        WebServerConfig.Ports running = web.ports();
        out.put("runningHttp", running.http());
        out.put("runningHttps", running.https());
        out.put("runningProblem", running.problem());
        out.put("overrides", config.overrides());
        // other sites allowed to show the dashboard in a frame (EBX): the list applies at once, cross-site at the next start
        ObsConfig.Embed embed = config.get().getSecurity().getEmbed();
        out.put("embedSites", embed.getAllowedSites());
        out.put("embedCrossSite", embed.isCrossSite());
        // the start scripts read the port and the data folder from this file, over the settings file
        out.put("startOptions", System.getProperty("obs.start-options"));
        return out;
    }
}
