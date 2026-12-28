package com.on.ebx.observability.access;

import com.on.ebx.observability.config.ConfigService;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.security.authentication.event.AuthenticationSuccessEvent;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;

/**
 * When each account last signed in (named users, built-in accounts, single sign-on), shown on the Users screen so
 * administrators find the accounts nobody uses any more. Kept in memory, and in obs.home/data/sign-ins.json so it
 * survives a restart. A script calling with a password signs in on every call: the file is written only when an
 * account's time moved by more than five minutes, and once more when the service stops, so it costs nothing per request.
 */
@Component
public class SignIns {

    /** The file is written again for an account only when its last sign-in moved by more than this. */
    static final long WRITE_AFTER_MS = 5 * 60_000L;

    private static final Logger LOG = LoggerFactory.getLogger(SignIns.class);
    private static final ObjectMapper JSON = new ObjectMapper();

    private final ConfigService config;
    private final Map<String, Instant> last = new ConcurrentHashMap<>();
    private volatile boolean unsaved;

    public SignIns(ConfigService config) {
        this.config = config;
        load();
    }

    @EventListener
    public void onSuccess(AuthenticationSuccessEvent e) {
        record(e.getAuthentication().getName(), Instant.now());
    }

    /** Notes a sign-in; writes the file when this account's time moved enough (or is new). */
    void record(String name, Instant at) {
        if (name == null || name.isBlank()) {
            return;
        }
        Instant before = last.put(name, at);
        if (before == null || at.toEpochMilli() - before.toEpochMilli() > WRITE_AFTER_MS) {
            save();
        } else {
            unsaved = true;
        }
    }

    /** The last sign-in of an account; null when it never signed in (since this was kept). */
    public Instant last(String name) {
        return name == null ? null : last.get(name);
    }

    /** Forgets a deleted user. */
    public void forget(String name) {
        if (name != null && last.remove(name) != null) {
            save();
        }
    }

    @PreDestroy
    void flush() {
        if (unsaved) {
            save();
        }
    }

    Path file() {
        return config.get().dataDir().resolve("sign-ins.json");
    }

    private synchronized void save() {
        Path f = file();
        Path tmp = f.resolveSibling(f.getFileName() + ".tmp");
        try {
            Files.createDirectories(f.getParent());
            Map<String, String> out = new TreeMap<>();
            last.forEach((k, v) -> out.put(k, v.toString()));
            Files.writeString(tmp, JSON.writerWithDefaultPrettyPrinter().writeValueAsString(out));
            Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            unsaved = false;
        } catch (IOException | RuntimeException e) {
            LOG.warn("The last sign-in times cannot be saved in {} ({}); they are kept in memory until the next restart.", f, e.getMessage());
        }
    }

    private void load() {
        Path f = file();
        if (!Files.exists(f)) {
            return;
        }
        try {
            Map<String, String> in = JSON.readValue(Files.readString(f), new TypeReference<Map<String, String>>() { });
            in.forEach((k, v) -> {
                try {
                    last.put(k, Instant.parse(v));
                } catch (RuntimeException ignored) {
                    // one bad line: that account shows "never"
                }
            });
        } catch (IOException | RuntimeException e) {
            LOG.warn("The last sign-in times cannot be read from {} ({}); they start again from now.", f, e.getMessage());
        }
    }
}
