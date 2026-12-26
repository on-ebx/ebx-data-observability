package com.on.ebx.observability.security;

import com.on.ebx.observability.config.ConfigService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The audit trail as files, for a security monitoring tool (SIEM) or an auditor: one JSON object per line
 * ({@code {"time":..., "level":..., "message":...}}) in obs.home/logs/obs-audit-YYYY-MM-DD.log, a new file each day,
 * files older than obs.logging.keep-days deleted. Written as it happens, never holding a password or a request body
 * (the trail's lines never carry them).
 */
@Component
public class AuditFile {

    private static final Logger LOG = LoggerFactory.getLogger(AuditFile.class);
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Pattern NAME = Pattern.compile("obs-audit-(\\d{4}-\\d{2}-\\d{2})\\.log");

    private final ConfigService config;
    private LocalDate today;

    public AuditFile(ConfigService config) {
        this.config = config;
    }

    /** Appends one entry (best effort: a full disk never stops a request, it is reported in the service log). */
    public synchronized void write(Instant time, String level, String message) {
        LocalDate day = LocalDate.ofInstant(time, ZoneId.systemDefault());
        Path dir = config.get().logsDir();
        try {
            Files.createDirectories(dir);
            if (!day.equals(today)) {
                today = day;
                deleteOld(dir, day);
            }
            Files.writeString(dir.resolve(name(day)), line(time, level, message) + System.lineSeparator(), StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException | RuntimeException e) {
            LOG.warn("Audit entry not written to {} ({}): {}", dir, e.getMessage(), message);
        }
    }

    static String name(LocalDate day) {
        return "obs-audit-" + day + ".log";
    }

    static String line(Instant time, String level, String message) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("time", time.toString());
        m.put("level", level);
        m.put("message", message);
        return JSON.writeValueAsString(m);
    }

    /** Deletes the daily files older than obs.logging.keep-days. */
    private void deleteOld(Path dir, LocalDate day) throws IOException {
        LocalDate oldest = day.minusDays(Math.max(1, config.get().getLogging().getKeepDays()));
        try (DirectoryStream<Path> files = Files.newDirectoryStream(dir, "obs-audit-*.log")) {
            for (Path f : files) {
                Matcher m = NAME.matcher(f.getFileName().toString());
                if (m.matches() && LocalDate.parse(m.group(1)).isBefore(oldest)) {
                    Files.deleteIfExists(f);
                }
            }
        }
    }
}
