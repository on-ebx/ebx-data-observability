package com.on.ebx.observability.diag;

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

/** Diagnostics on this monitoring service itself (the /api/v1/admin/** paths are for administrators only). */
@RestController
@RequestMapping("/api/v1/admin/service")
public class ServiceDiagnosticsController {

    private final ServiceDiagnostics service;
    private final ObsStore store;

    public ServiceDiagnosticsController(ServiceDiagnostics service, ObsStore store) {
        this.service = service;
        this.store = store;
    }

    /** Memory used by the service (Java heap and history database), threads, uptime and its log folder. */
    @GetMapping("/status")
    public Map<String, Object> status() {
        return service.status();
    }

    /** How many log files (and bytes) a download for that period holds, shown before downloading. */
    @GetMapping("/logs/info")
    public Map<String, Object> logsInfo(@RequestParam(defaultValue = "1") int days) {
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
        ServiceDiagnostics.LogFiles files = service.logFiles(checkDays(days));
        if (files.files().isEmpty()) {
            throw new IllegalStateException("No log file of this service " + (days > 0 ? "changed in the last " + days + " day(s)." : "yet."));
        }
        String by = who == null ? "an administrator" : who.getName();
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

    @ExceptionHandler({IllegalStateException.class, IllegalArgumentException.class})
    public ResponseEntity<Map<String, Object>> problem(RuntimeException e) {
        HttpStatus s = e instanceof IllegalArgumentException ? HttpStatus.BAD_REQUEST : HttpStatus.NOT_FOUND;
        return ResponseEntity.status(s).body(Map.of("error", e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
    }
}
