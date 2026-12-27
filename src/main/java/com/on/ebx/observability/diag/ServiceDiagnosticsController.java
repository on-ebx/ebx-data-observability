package com.on.ebx.observability.diag;

import com.on.ebx.observability.access.LogDownloads;
import com.on.ebx.observability.store.ObsStore;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Map;

/**
 * This monitoring service itself, for the status bar of administrators and operators (SecurityConfig; never viewers):
 * its memory, disk, threads and uptime, and its own log files as a zip. Nothing here names a folder.
 */
@RestController
@RequestMapping("/api/v1/service")
public class ServiceDiagnosticsController {

    private final ServiceDiagnostics service;
    private final ObsStore store;
    private final LogDownloads downloads;

    public ServiceDiagnosticsController(ServiceDiagnostics service, ObsStore store, LogDownloads downloads) {
        this.service = service;
        this.store = store;
        this.downloads = downloads;
    }

    /** Memory used by the service (Java heap and history database), threads, uptime and its log folder. */
    @GetMapping("/status")
    public Map<String, Object> status() {
        return service.status();
    }

    /** How many log files (and bytes) a download for that period holds, shown before downloading. */
    @GetMapping("/logs/info")
    public Map<String, Object> logsInfo(@RequestParam(defaultValue = "1") int days, Authentication who) {
        downloads.check(who);
        ServiceDiagnostics.LogFiles files = service.logFiles(checkDays(days));
        return Map.of("files", files.files().size(), "bytes", files.bytes());
    }

    private static int checkDays(int days) {
        if (days < 0 || days > 366) {
            throw new IllegalArgumentException("days must be between 0 (all) and 366.");
        }
        return days;
    }

    /**
     * The service's own log files as one zip, streamed as it is made. days: files changed in the last 1, 7 or 30
     * days; 0 (or none) for all of them.
     */
    @GetMapping("/logs")
    public ResponseEntity<StreamingResponseBody> logs(@RequestParam(defaultValue = "1") int days, Authentication who) {
        downloads.check(who);
        ServiceDiagnostics.LogFiles files = service.logFiles(checkDays(days));
        if (files.files().isEmpty()) {
            throw new IllegalStateException("No log file of this service " + (days > 0 ? "changed in the last " + days + " day(s)." : "yet."));
        }
        String by = who == null ? "an administrator or operator" : who.getName();
        store.event("service", "diagnostics", "diagnostics", "INFO",
                "Service logs downloaded by " + by + ": " + files.files().size() + " file(s), " + (days > 0 ? "last " + days + " day(s)" : "all"), null, Instant.now());
        String name = "ebx-observability-logs-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmm")) + ".zip";
        StreamingResponseBody body = out -> service.zip(files, out);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType("application/zip"))
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(name).build().toString())
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(body);
    }

    /** No log file for the period: nothing to download (other problems: ApiErrors). */
    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<Map<String, Object>> noLogs(IllegalStateException e) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", String.valueOf(e.getMessage())));
    }
}
