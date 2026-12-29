package com.on.ebx.observability.diag;

import com.on.ebx.observability.collect.CollectorService;
import com.on.ebx.observability.config.ConfigService;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Diagnostics run in the background, so no screen waits for them: the stuck-thread analysis (about ten seconds),
 * three thread dumps 20 seconds apart, the class histogram (a full garbage collection first), the garbage collection
 * and the support bundle (the dumps, the last analysis, the environment's figures and its critical logs). The screen
 * starts one, polls it and shows or downloads its result. One action at a time per environment (as
 * {@link DiagnosticsService} already enforces). Files are written under obs.home/tmp/diagnostics, never kept in memory,
 * and deleted with their result after an hour; the last result of each kind is kept so another administrator can
 * download it again.
 */
@Component
public class DiagJobs {

    private static final Logger LOG = LoggerFactory.getLogger(DiagJobs.class);
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HHmmss");

    /** What can run in the background, by the name used in the address. */
    public enum Kind {
        THREAD_ANALYSIS("thread-analysis"), THREAD_DUMPS("thread-dumps"), CLASS_HISTOGRAM("class-histogram"), GC("gc"),
        SUPPORT_BUNDLE("support-bundle");

        final String key;

        Kind(String key) {
            this.key = key;
        }

        static Kind of(String key) {
            for (Kind k : values()) {
                if (k.key.equals(key)) {
                    return k;
                }
            }
            throw new IllegalArgumentException("Unknown diagnostic '" + key + "': use thread-analysis, thread-dumps, class-histogram, gc or support-bundle.");
        }
    }

    /** A finished result is kept this long, then dropped with its file. */
    static final Duration KEEP = Duration.ofHours(1);
    /** Thread dumps for support: three, 20 seconds apart. */
    static final int DUMPS = 3;
    static final Duration DUMP_GAP = Duration.ofSeconds(20);

    /** One background action and, once done, its result: a file to download, or a small object shown on the screen. */
    static final class Job {
        final String id = UUID.randomUUID().toString().substring(0, 8);
        final String env;
        final Kind kind;
        final String by;
        final Instant startedAt = Instant.now();
        volatile String state = "running";
        volatile Instant endedAt;
        volatile Object result;
        volatile String error;
        volatile Path file;
        volatile String fileName;
        volatile long sizeBytes;
        volatile int step;
        volatile int steps;
        volatile boolean cancelled;
        volatile Future<?> task;

        Job(String env, Kind kind, String by) {
            this.env = env;
            this.kind = kind;
            this.by = by;
        }

        boolean running() {
            return "running".equals(state);
        }
    }

    /** A file to send: where it is and the name it gets. */
    public record Download(Path file, String name) { }

    private final DiagnosticsService diag;
    private final ConfigService config;
    private final CollectorService collector;
    private final LogArchiveService logs;
    private final Map<String, Map<Kind, Job>> jobs = new ConcurrentHashMap<>();
    /** environment id -> the largest classes of its last class histogram, for the next comparison */
    private final Map<String, Histogram.Kept> histograms = new ConcurrentHashMap<>();
    private final ExecutorService pool;

    public DiagJobs(DiagnosticsService diag, ConfigService config, CollectorService collector, LogArchiveService logs) {
        this.diag = diag;
        this.config = config;
        this.collector = collector;
        this.logs = logs;
        // an environment removed from the settings: its last class histogram goes too
        collector.onForget(histograms::remove);
        AtomicInteger n = new AtomicInteger();
        this.pool = Executors.newFixedThreadPool(2, r -> {
            Thread t = new Thread(r, "obs-diag-" + n.incrementAndGet());
            t.setDaemon(true);
            return t;
        });
    }

    /** Files left by a stop: their jobs are gone, so they are deleted. */
    @PostConstruct
    void cleanLeftovers() {
        try (Stream<Path> files = Files.exists(dir()) ? Files.list(dir()) : Stream.empty()) {
            files.forEach(DiagJobs::deleteQuietly);
        } catch (IOException e) {
            LOG.debug("Could not clean {}: {}", dir(), e.toString());
        }
    }

    @PreDestroy
    void stop() {
        pool.shutdownNow();
    }

    Path dir() {
        return config.get().homeDir().resolve("tmp").resolve("diagnostics");
    }

    /** Starts an action in the background and answers at once with its state. */
    public synchronized Map<String, Object> start(String instanceId, String kind, String by) {
        Kind k = Kind.of(kind);
        String env = diag.checkReady(instanceId);
        prune();
        Map<Kind, Job> mine = jobs.computeIfAbsent(env, x -> new ConcurrentHashMap<>());
        Job busy = mine.values().stream().filter(Job::running).findFirst().orElse(null);
        if (busy != null) {
            throw new IllegalStateException("Another diagnostic action is running for this environment (" + busy.kind.key + ", started by "
                    + busy.by + "); try again when it is done.");
        }
        Job j = new Job(env, k, by);
        Job old = mine.put(k, j);
        if (old != null && old.file != null) {
            deleteQuietly(old.file);
        }
        j.task = pool.submit(() -> run(j));
        return view(j);
    }

    /**
     * Stops a running action (the thread dumps wait 20 s between two, the support bundle about a minute): its thread is
     * interrupted, nothing is kept and the result says cancelled. An action already done is left as it is.
     */
    public Map<String, Object> cancel(String instanceId, String jobId) {
        Job j = find(instanceId, jobId);
        if (j.running()) {
            j.cancelled = true;
            Future<?> t = j.task;
            if (t != null) {
                t.cancel(true);
            }
        }
        return view(j);
    }

    private Job find(String instanceId, String jobId) {
        prune();
        return jobs.getOrDefault(instanceId, Map.of()).values().stream().filter(x -> x.id.equals(jobId)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("This result is gone (results are kept one hour): run the action again."));
    }

    /** The actions of an environment, the latest first. */
    public List<Map<String, Object>> list(String instanceId) {
        prune();
        List<Job> all = new ArrayList<>(jobs.getOrDefault(instanceId, Map.of()).values());
        all.sort(Comparator.comparing((Job j) -> j.startedAt).reversed());
        return all.stream().map(DiagJobs::view).toList();
    }

    /** The file of a finished action: thread dumps, class histogram or support bundle. */
    public Download download(String instanceId, String jobId) {
        Job j = find(instanceId, jobId);
        if (j.file == null || !Files.exists(j.file)) {
            throw new IllegalStateException(j.running() ? "This action is still running." : "This action has no file to download.");
        }
        return new Download(j.file, j.fileName);
    }

    void run(Job j) {
        try {
            switch (j.kind) {
                case THREAD_ANALYSIS -> j.result = diag.analyseThreads(j.env, j.by);
                case GC -> j.result = diag.gc(j.env, j.by);
                case THREAD_DUMPS -> {
                    List<String> dumps = dumps(j);
                    zipFile(j, "threads", zip -> zipDumps(zip, dumps, ""));
                }
                case CLASS_HISTOGRAM -> {
                    String text = diag.classHistogram(j.env, j.by);
                    List<Histogram.Row> rows = Histogram.parse(text);
                    j.result = Histogram.summary(rows, histograms.get(j.env));
                    histograms.put(j.env, Histogram.keep(rows, Instant.now()));
                    textFile(j, "classes", out -> out.write(text.getBytes(StandardCharsets.UTF_8)));
                }
                case SUPPORT_BUNDLE -> bundle(j);
            }
            if (j.cancelled) {
                throw new CancellationException();
            }
            j.state = "ready";
        } catch (Exception e) {
            if (j.cancelled) {
                j.state = "cancelled";
            } else {
                j.error = e.getMessage() != null ? e.getMessage() : "The action failed.";
                j.state = "failed";
            }
            if (j.file != null) {
                deleteQuietly(j.file);
                j.file = null;
            }
        } finally {
            j.endedAt = Instant.now();
        }
    }

    private List<String> dumps(Job j) {
        j.steps = DUMPS;
        return diag.threadDumps(j.env, j.by, DUMPS, DUMP_GAP, n -> j.step = n);
    }

    private static void zipDumps(ZipOutputStream zip, List<String> dumps, String prefix) throws IOException {
        for (int n = 0; n < dumps.size(); n++) {
            entry(zip, prefix + "thread-dump-" + (n + 1) + ".txt", dumps.get(n));
        }
    }

    /**
     * What support asks for, in one zip: three thread dumps 20 seconds apart, the last thread analysis of the hour, the
     * environment's figures as the dashboard shows them (no password or secret is part of them), and the critical logs
     * of yesterday and today.
     */
    private void bundle(Job j) throws Exception {
        List<String> dumps = dumps(j);
        j.steps = DUMPS + 1;
        Job analysis = jobs.getOrDefault(j.env, Map.of()).get(Kind.THREAD_ANALYSIS);
        Object snapshot = collector.latest(j.env);
        LocalDate today = LocalDate.now(ZoneId.systemDefault());
        zipFile(j, "support", zip -> {
            StringBuilder readme = new StringBuilder("Support bundle of " + j.env + ", made " + Instant.now() + " by " + j.by + "\n\n"
                    + "threads/      " + DUMPS + " thread dumps, " + DUMP_GAP.toSeconds() + " s apart (what stays the same is stuck)\n"
                    + "environment.json  the figures of the last check, as the dashboard shows them\n");
            zipDumps(zip, dumps, "threads/");
            entry(zip, "environment.json", snapshot == null ? "{}" : JSON.writerWithDefaultPrettyPrinter().writeValueAsString(snapshot));
            if (analysis != null && analysis.result != null) {
                entry(zip, "thread-analysis.json", JSON.writerWithDefaultPrettyPrinter().writeValueAsString(analysis.result));
                readme.append("thread-analysis.json  the stuck-thread analysis of ").append(analysis.endedAt).append('\n');
            }
            readme.append("logs/         the critical logs of ").append(today.minusDays(1)).append(" and ").append(today).append(":\n\n");
            if (j.cancelled) {
                throw new CancellationException();
            }
            readme.append(logs.addCriticalLogs(j.env, zip, "logs/", today.minusDays(1), today));
            entry(zip, "README.txt", readme.toString());
        });
        j.step = DUMPS + 1;
    }

    private interface Writer {
        void write(ZipOutputStream zip) throws Exception;
    }

    private interface Plain {
        void write(OutputStream out) throws Exception;
    }

    /** Writes a result file (a zip, or plain text), as a .part renamed when complete. */
    private void write(Job j, String what, String ext, Object writer) throws Exception {
        Files.createDirectories(dir());
        String name = j.env + "-" + what + "-" + j.startedAt.atZone(ZoneId.systemDefault()).toLocalDate() + "-"
                + TIME.format(j.startedAt.atZone(ZoneId.systemDefault())) + "." + ext;
        Path part = dir().resolve(j.id + ".part");
        Path done = dir().resolve(j.id + "." + ext);
        try (OutputStream out = new BufferedOutputStream(Files.newOutputStream(part), 64 * 1024)) {
            if (writer instanceof Writer w) {
                try (ZipOutputStream zip = new ZipOutputStream(out)) {
                    w.write(zip);
                }
            } else {
                ((Plain) writer).write(out);
            }
        } catch (Exception e) {
            deleteQuietly(part);
            throw e;
        }
        Files.move(part, done, StandardCopyOption.REPLACE_EXISTING);
        j.file = done;
        j.fileName = name;
        j.sizeBytes = Files.size(done);
    }

    private void zipFile(Job j, String what, Writer w) throws Exception {
        write(j, what, "zip", w);
    }

    private void textFile(Job j, String what, Plain p) throws Exception {
        write(j, what, "txt", p);
    }

    private static void entry(ZipOutputStream zip, String name, String text) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(text.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }

    /** What the screen gets: state, times, who, the step reached, and the result when it is small (a file is downloaded). */
    static Map<String, Object> view(Job j) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", j.id);
        m.put("kind", j.kind.key);
        m.put("state", j.state);
        m.put("by", j.by);
        m.put("startedAt", j.startedAt);
        m.put("endedAt", j.endedAt);
        if (j.steps > 0) {
            m.put("step", j.step);
            m.put("steps", j.steps);
        }
        if (j.error != null) {
            m.put("error", j.error);
        }
        if (j.file != null) {
            m.put("file", j.fileName);
            m.put("sizeBytes", j.sizeBytes);
        }
        if (j.result != null) {
            m.put("result", j.result);
        }
        return m;
    }

    /** Drops results older than {@link #KEEP}, with their files. */
    private void prune() {
        Instant old = Instant.now().minus(KEEP);
        jobs.values().forEach(m -> m.values().removeIf(j -> {
            boolean gone = !j.running() && j.endedAt != null && j.endedAt.isBefore(old);
            if (gone && j.file != null) {
                deleteQuietly(j.file);
            }
            return gone;
        }));
    }

    private static void deleteQuietly(Path p) {
        try {
            Files.deleteIfExists(p);
        } catch (IOException e) {
            LOG.debug("Could not delete {}: {}", p, e.toString());
        }
    }
}
