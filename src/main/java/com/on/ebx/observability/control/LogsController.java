package com.on.ebx.observability.control;

import com.on.ebx.observability.access.LogDownloads;
import com.on.ebx.observability.diag.LogArchiveService;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The EBX logs of the Control tab: the last lines of an environment's logs, and a zip of a period. Who sees them is the
 * EBX logs area of Users and permissions (administrators and operators by default, AreaFilter); who may download a zip
 * is the Download logs permission (administrators by default, {@link LogDownloads}). Watching only: available also when
 * the control plane is switched off. No answer names a folder.
 */
@RestController
@RequestMapping("/api/v1/control/logs")
public class LogsController {

    private final LogTail logs;
    private final LogArchiveService archives;
    private final LogDownloads downloads;
    private final LogStreams streams;
    private final LogSearch search;

    public LogsController(LogTail logs, LogArchiveService archives, LogDownloads downloads, LogStreams streams, LogSearch search) {
        this.logs = logs;
        this.archives = archives;
        this.downloads = downloads;
        this.streams = streams;
        this.search = search;
    }

    /** Both logs, or only one: {@code only} is server or kernel (two environments side by side ask for one each). */
    static List<LogTail.Which> which(String only) {
        if (only == null || only.isBlank()) {
            return List.of(LogTail.Which.SERVER, LogTail.Which.KERNEL);
        }
        return switch (only.trim().toLowerCase(Locale.ROOT)) {
            case "server" -> List.of(LogTail.Which.SERVER);
            case "kernel" -> List.of(LogTail.Which.KERNEL);
            default -> throw new IllegalArgumentException("only must be server or kernel.");
        };
    }

    /**
     * The last lines (100 by default, 1000 at most) of an environment's application-server console log and EBX
     * kernel.log, in one request for the two panes. With knownServer / knownKernel (the {@code known} of the last
     * answer), only what changed is read and sent: nothing, the new lines, or the whole tail after a rotation.
     */
    @GetMapping("/{environment}")
    public Map<String, LogTail.Tail> logs(@PathVariable String environment, @RequestParam(defaultValue = "100") int lines,
                                          @RequestParam(required = false) String knownServer,
                                          @RequestParam(required = false) String knownKernel,
                                          @RequestParam(required = false) String only) throws IOException {
        Map<String, LogTail.Tail> out = new LinkedHashMap<>();
        for (LogTail.Which w : which(only)) {
            LogTail.Tail t = logs.tail(environment, w, lines, w == LogTail.Which.SERVER ? knownServer : knownKernel);
            out.put(t.log(), t);
        }
        return out;
    }

    /**
     * The same logs pushed as they are written (server-sent events named tail, with the same answer as above, for the
     * logs that changed). 409 when too many streams are open: the page then asks every 3 s.
     */
    @GetMapping(value = "/{environment}/stream", produces = "text/event-stream")
    public SseEmitter stream(@PathVariable String environment, @RequestParam(defaultValue = "100") int lines,
                             @RequestParam(required = false) String knownServer, @RequestParam(required = false) String knownKernel,
                             @RequestParam(required = false) String only) throws IOException {
        List<LogTail.Which> w = which(only);
        logs.locate(environment, w.get(0));   // an unknown environment: 404 now, not a stream that ends at once
        Map<LogTail.Which, String> known = new EnumMap<>(LogTail.Which.class);
        if (knownServer != null) {
            known.put(LogTail.Which.SERVER, knownServer);
        }
        if (knownKernel != null) {
            known.put(LogTail.Which.KERNEL, knownKernel);
        }
        return streams.open(environment, w, lines, known);
    }

    /** The lines of the whole current file (its last 32 MB) that contain the words: which is server or kernel. */
    @GetMapping("/{environment}/search")
    public LogSearch.Found search(@PathVariable String environment, @RequestParam String q, @RequestParam String which,
                                  @RequestParam(defaultValue = "200") int max) throws IOException {
        return search.search(environment, which(which).get(0), q, max);
    }

    /**
     * Starts a zip of the environment's logs, as Diagnostics does: from and to are yyyy-MM-dd (today by default), logs
     * is critical or full. Made in the background. Requested, downloaded: both in Events with who asked.
     */
    @PostMapping("/{environment}/archive")
    public Map<String, Object> createArchive(@PathVariable String environment, @RequestParam(required = false) String from,
                                             @RequestParam(required = false) String to,
                                             @RequestParam(defaultValue = "critical") String logs, Authentication who) {
        downloads.check(who);
        return forScreen(environment, archives.create(environment, from, to, logs, who.getName(), false));
    }

    @GetMapping("/{environment}/archive/{job}")
    public Map<String, Object> archive(@PathVariable String environment, @PathVariable String job, Authentication who) {
        downloads.check(who);
        return forScreen(environment, archives.status(environment, job));
    }

    /** The ready zip, served from disk in small pieces (resumable with Range requests). */
    @GetMapping("/{environment}/archive/{job}/download")
    public ResponseEntity<Resource> downloadArchive(@PathVariable String environment, @PathVariable String job, Authentication who) {
        downloads.check(who);
        LogArchiveService.Download d = archives.download(environment, job, who.getName());
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType("application/zip"))
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(d.name()).build().toString())
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(new FileSystemResource(d.file()));
    }

    /** The archive as the Control tab shows it: its download address under this tab's own path. */
    private static Map<String, Object> forScreen(String environment, Map<String, Object> view) {
        Map<String, Object> m = new LinkedHashMap<>(view);
        if (m.get("download") != null) {
            m.put("download", "api/v1/control/logs/" + URLEncoder.encode(environment, StandardCharsets.UTF_8).replace("+", "%20")
                    + "/archive/" + m.get("id") + "/download");
        }
        return m;
    }
}
