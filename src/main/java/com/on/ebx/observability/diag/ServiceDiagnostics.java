package com.on.ebx.observability.diag;

import com.on.ebx.observability.config.ConfigService;
import com.on.ebx.observability.store.ObsStore;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.OutputStream;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryMXBean;
import java.lang.management.MemoryUsage;
import java.nio.file.FileStore;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Diagnostics on this monitoring service itself (not on an EBX): how much memory it uses, in the Java heap and in its
 * history database, and its own log files as one zip.
 */
@Service
public class ServiceDiagnostics {

    /** How long a status answer is reused: every open Diagnostics panel asks for it, and it barely moves. */
    private static final long STATUS_TTL_MS = 5_000;

    private final ConfigService config;
    private final ObsStore store;
    private volatile Cached cached;

    private record Cached(long at, Map<String, Object> status) { }

    /** The log files of the service chosen for a download. */
    public record LogFiles(List<Path> files, long bytes) { }

    public ServiceDiagnostics(ConfigService config, ObsStore store) {
        this.config = config;
        this.store = store;
    }

    /**
     * Memory of the service (Java heap, other Java memory, history database), the disk of its data folder (free and
     * total, and the size of the history file), threads, uptime and its log files. No folder or path.
     */
    public Map<String, Object> status() {
        Cached c = cached;
        long now = System.currentTimeMillis();
        if (c != null && now - c.at() < STATUS_TTL_MS) {
            return c.status();
        }
        MemoryMXBean mem = ManagementFactory.getMemoryMXBean();
        MemoryUsage heap = mem.getHeapMemoryUsage();
        ObsStore.Memory db = store.memory();
        LogFiles logs = logFiles(null);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("version", ServiceDiagnostics.class.getPackage().getImplementationVersion());
        out.put("pid", ProcessHandle.current().pid());
        out.put("uptimeSeconds", ManagementFactory.getRuntimeMXBean().getUptime() / 1000);
        out.put("heapUsedMb", mb(heap.getUsed()));
        out.put("heapCommittedMb", mb(heap.getCommitted()));
        // -Xmx; when none was given, the JVM's own maximum
        out.put("heapMaxMb", mb(heap.getMax() > 0 ? heap.getMax() : Runtime.getRuntime().maxMemory()));
        out.put("nonHeapUsedMb", mb(mem.getNonHeapMemoryUsage().getUsed()));
        out.put("storeUsedMb", db.usedBytes() < 0 ? null : mb(db.usedBytes()));
        out.put("storeLimitMb", db.limitBytes() <= 0 ? null : mb(db.limitBytes()));
        out.put("threads", ManagementFactory.getThreadMXBean().getThreadCount());
        disk(out);
        out.put("logFiles", logs.files().size());
        out.put("logBytes", logs.bytes());
        cached = new Cached(now, out);
        return out;
    }

    /**
     * The service's log files changed in the last {@code days} days (all of them when null or 0), oldest first.
     * Only regular files directly in obs.home/logs: nothing outside that folder can be reached.
     */
    public LogFiles logFiles(Integer days) {
        Path dir = config.get().logsDir();
        if (!Files.isDirectory(dir)) {
            return new LogFiles(List.of(), 0);
        }
        Instant since = days == null || days <= 0 ? null : Instant.now().minus(Duration.ofDays(days));
        List<Path> files = new ArrayList<>();
        long bytes = 0;
        try (Stream<Path> st = Files.list(dir)) {
            for (Path p : (Iterable<Path>) st.filter(Files::isRegularFile).sorted(Comparator.comparing(ServiceDiagnostics::modified))::iterator) {
                if (since == null || modified(p).isAfter(since)) {
                    files.add(p);
                    bytes += size(p);
                }
            }
        } catch (IOException e) {
            throw new IllegalStateException("Cannot list the log folder " + dir + ": " + e.getMessage());
        }
        return new LogFiles(files, bytes);
    }

    /**
     * Writes the files as a zip, one entry per file, streamed: nothing is held in memory or written to disk. The log
     * being written is copied as far as it is at that moment.
     */
    public void zip(LogFiles logs, OutputStream to) throws IOException {
        try (ZipOutputStream zip = new ZipOutputStream(to)) {
            for (Path p : logs.files()) {
                ZipEntry e = new ZipEntry(p.getFileName().toString());
                e.setLastModifiedTime(Files.getLastModifiedTime(p));
                zip.putNextEntry(e);
                try {
                    Files.copy(p, zip);
                } catch (NoSuchFileException gone) {
                    // rolled over and deleted between the listing and now: an empty entry says so
                }
                zip.closeEntry();
            }
        }
    }

    private static Instant modified(Path p) {
        try {
            return Files.getLastModifiedTime(p).toInstant();
        } catch (IOException e) {
            return Instant.EPOCH;
        }
    }

    private static long size(Path p) {
        try {
            return Files.size(p);
        } catch (IOException e) {
            return 0;
        }
    }

    /** The disk that holds the history database: free and total space, and the size of the history file. */
    private void disk(Map<String, Object> out) {
        Path file = store.file();
        try {
            Path dir = file.toAbsolutePath().getParent();
            FileStore fs = Files.getFileStore(dir);
            out.put("diskFreeMb", mb(fs.getUsableSpace()));
            out.put("diskTotalMb", mb(fs.getTotalSpace()));
        } catch (IOException | RuntimeException e) {
            out.put("diskFreeMb", null);
            out.put("diskTotalMb", null);
        }
        try {
            out.put("storeFileMb", Files.isRegularFile(file) ? mb(Files.size(file)) : null);
        } catch (IOException e) {
            out.put("storeFileMb", null);
        }
    }

    private static long mb(long bytes) {
        return Math.round(bytes / 1048576.0);
    }
}
