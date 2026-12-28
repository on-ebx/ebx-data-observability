package com.on.ebx.observability.diag;

import com.on.ebx.observability.access.LogDownloads;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/** Admin diagnostics on an environment's EBX JVM (the /api/v1/admin/** paths are for administrators only). */
@RestController
@RequestMapping("/api/v1/admin/diagnostics/{id}")
public class DiagnosticsController {

    private final DiagnosticsService diag;
    private final LogArchiveService archives;
    private final LogDownloads downloads;
    private final DiagJobs jobs;

    public DiagnosticsController(DiagnosticsService diag, LogArchiveService archives, LogDownloads downloads, DiagJobs jobs) {
        this.downloads = downloads;
        this.jobs = jobs;
        this.diag = diag;
        this.archives = archives;
    }

    // ---------------------------------------------------------------- log archives (made in the background)

    /** Starts a zip of the logs: from and to are yyyy-MM-dd (today by default), logs is critical or full. */
    @PostMapping("/logs")
    public Map<String, Object> createLogArchive(@PathVariable String id, @RequestParam(required = false) String from,
                                                @RequestParam(required = false) String to,
                                                @RequestParam(defaultValue = "critical") String logs, Authentication who) {
        downloads.check(who);
        return archives.create(id, from, to, logs, user(who));
    }

    @GetMapping("/logs")
    public List<Map<String, Object>> logArchives(@PathVariable String id) {
        return archives.list(id);
    }

    @GetMapping("/logs/{job}")
    public Map<String, Object> logArchive(@PathVariable String id, @PathVariable String job) {
        return archives.status(id, job);
    }

    /** Cancels an archive being made, or deletes a ready one. */
    @DeleteMapping("/logs/{job}")
    public Map<String, Object> deleteLogArchive(@PathVariable String id, @PathVariable String job, Authentication who) {
        archives.delete(id, job, user(who));
        return Map.of("deleted", true);
    }

    /**
     * The zip, served from disk as a file: Spring copies it in small pieces (nothing held in memory), outside the
     * async request timeout, and answers Range requests, so a browser or curl -C - can resume a cut download.
     */
    @GetMapping("/logs/{job}/download")
    public ResponseEntity<Resource> downloadLogArchive(@PathVariable String id, @PathVariable String job, Authentication who) {
        downloads.check(who);
        LogArchiveService.Download d = archives.download(id, job, user(who));
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType("application/zip"))
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(d.name()).build().toString())
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(new FileSystemResource(d.file()));
    }

    // ---------------------------------------------------------------- background actions (what the screen uses)

    /** Starts thread-analysis, thread-dumps, class-histogram, gc or support-bundle in the background; answers at once with its state. */
    @PostMapping("/jobs")
    public Map<String, Object> startJob(@PathVariable String id, @RequestParam String kind, Authentication who) {
        return jobs.start(id, kind, user(who));
    }

    @GetMapping("/jobs")
    public List<Map<String, Object>> jobs(@PathVariable String id) {
        return jobs.list(id);
    }

    /** Cancels a running background action (nothing is kept); an action already done is left as it is. */
    @DeleteMapping("/jobs/{job}")
    public Map<String, Object> cancelJob(@PathVariable String id, @PathVariable String job) {
        return jobs.cancel(id, job);
    }

    @GetMapping("/jobs/{job}/download")
    public ResponseEntity<Resource> downloadJob(@PathVariable String id, @PathVariable String job) {
        DiagJobs.Download d = jobs.download(id, job);
        MediaType type = d.name().endsWith(".zip") ? MediaType.parseMediaType("application/zip") : new MediaType("text", "plain", StandardCharsets.UTF_8);
        return ResponseEntity.ok()
                .contentType(type)
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(d.name()).build().toString())
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(new FileSystemResource(d.file()));
    }

    // ---------------------------------------------------------------- the same, answered when done (scripts and older screens)

    @PostMapping("/thread-dump")
    public ResponseEntity<byte[]> threadDump(@PathVariable String id, Authentication who) {
        return text(diag.threadDump(id, user(who)), id + "-threads-" + stamp() + ".txt");
    }

    @PostMapping("/class-histogram")
    public ResponseEntity<byte[]> classHistogram(@PathVariable String id, Authentication who) {
        return text(diag.classHistogram(id, user(who)), id + "-classes-" + stamp() + ".txt");
    }

    @PostMapping("/gc")
    public Map<String, Object> gc(@PathVariable String id, Authentication who) {
        return diag.gc(id, user(who));
    }

    @PostMapping("/recording")
    public Map<String, Object> startRecording(@PathVariable String id, @RequestParam(defaultValue = "120") int seconds, Authentication who) {
        return diag.startRecording(id, seconds, user(who));
    }

    @GetMapping("/recording")
    public Map<String, Object> recording(@PathVariable String id) {
        return diag.recordingStatus(id);
    }

    @GetMapping("/recording/download")
    public ResponseEntity<StreamingResponseBody> download(@PathVariable String id, Authentication who) {
        Map<String, Object> st = diag.recordingStatus(id);
        if (!"ready".equals(st.get("state"))) {
            throw new IllegalStateException("running".equals(st.get("state"))
                    ? "The recording is still running: " + st.get("secondsLeft") + " s left." : "No recording to download.");
        }
        String file = String.valueOf(st.get("file"));
        String by = user(who);
        StreamingResponseBody body = out -> diag.downloadRecording(id, out, by);
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_OCTET_STREAM)
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(file).build().toString())
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(body);
    }

    @DeleteMapping("/recording")
    public Map<String, Object> cancel(@PathVariable String id, Authentication who) {
        diag.cancelRecording(id, user(who));
        return Map.of("state", "none");
    }

    private static ResponseEntity<byte[]> text(String body, String file) {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        return ResponseEntity.ok()
                .contentType(new MediaType("text", "plain", StandardCharsets.UTF_8))
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(file).build().toString())
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(bytes);
    }

    private static String user(Authentication who) {
        return who == null ? "an administrator" : who.getName();
    }

    private static String stamp() {
        return Instant.now().toString().replace(':', '-').replaceAll("\\.\\d+Z$", "Z");
    }
}
