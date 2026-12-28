package com.on.ebx.observability.diag;

import com.on.ebx.observability.collect.AppServer;
import com.on.ebx.observability.config.ConfigService;
import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.store.ObsStore;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Log archives: one zip of an environment's EBX logs and application-server logs for a period, made in the background.
 *
 * <ul>
 *   <li><b>Critical</b>: the EBX kernel and persistence logs, and the application-server logs.</li>
 *   <li><b>Full</b>: every EBX log, and the application-server logs.</li>
 * </ul>
 *
 * <p>Memory stays flat whatever the size of the logs: each file is streamed through one 64 KB buffer straight into
 * the zip on disk (ZIP64 past 4 GB), and only the size a file had when it was opened is read, so a log EBX is still
 * writing never makes the copy run on. The zip is written as a .part file and renamed when complete, so a download
 * link only ever points to a whole archive. Free disk space is checked before starting. At most two archives are
 * made at once, one per environment. Archives are deleted {@code obs.diagnostics.log-archive-keep} (24 h) after they
 * are ready, and leftovers (a stop while zipping) are cleaned at start.
 */
@Component
public class LogArchiveService {

    private static final Logger LOG = LoggerFactory.getLogger(LogArchiveService.class);

    public enum Scope {
        CRITICAL, FULL;

        static Scope of(String s) {
            if (s == null || s.isBlank()) {
                return CRITICAL;
            }
            try {
                return valueOf(s.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("Unknown choice of logs '" + s + "': use critical or full.");
            }
        }

        String id() { return name().toLowerCase(Locale.ROOT); }
    }

    public enum State { QUEUED, RUNNING, READY, FAILED, CANCELLED }

    /** A file to put in the archive: where it is, its name in the zip, its size when listed. */
    record Source(Path path, String entry, long size) { }

    /** One archive, from the request to its deletion. */
    static final class Job {
        final String id;
        final String instanceId;
        final Scope scope;
        final LocalDate from;
        final LocalDate to;
        final String by;
        final Instant createdAt;
        final List<Source> sources;
        final long bytesTotal;
        volatile State state = State.QUEUED;
        volatile long bytesDone;
        volatile int filesDone;
        volatile long size;
        volatile String error;
        volatile Instant finishedAt;
        volatile boolean cancel;
        volatile Path file;

        Job(String id, String instanceId, Scope scope, LocalDate from, LocalDate to, String by, Instant createdAt, List<Source> sources) {
            this.id = id;
            this.instanceId = instanceId;
            this.scope = scope;
            this.from = from;
            this.to = to;
            this.by = by;
            this.createdAt = createdAt;
            this.sources = sources;
            this.bytesTotal = sources.stream().mapToLong(Source::size).sum();
        }

        boolean active() { return state == State.QUEUED || state == State.RUNNING; }

        /** What the user gets: FT-logs-critical-2026-11-12.zip, or ...-2026-11-01-to-2026-11-12.zip */
        String downloadName() {
            return safe(instanceId) + "-logs-" + scope.id() + "-" + from + (to.equals(from) ? "" : "-to-" + to) + ".zip";
        }
    }

    static final int BUFFER = 64 * 1024;
    /** kept free on the disk on top of the archive itself */
    static final long DISK_MARGIN = 256L * 1024 * 1024;
    private static final Pattern ISO_DATE = Pattern.compile("(\\d{4})-(\\d{2})-(\\d{2})");
    /** WebSphere Liberty's rotated files: messages_26.11.12_09.41.22.0.log (the date it was rotated) */
    private static final Pattern LIBERTY_DATE = Pattern.compile("_(\\d{2})\\.(\\d{2})\\.(\\d{2})_\\d{2}\\.\\d{2}\\.\\d{2}");
    /** stored as is: compressing them again only costs time */
    private static final Pattern COMPRESSED = Pattern.compile(".*\\.(gz|zip|bz2|xz|7z|jfr)$", Pattern.CASE_INSENSITIVE);
    /** file names: <instance>_<scope>_<from>_<to>_<job>.zip, read back after a restart */
    private static final Pattern STORED = Pattern.compile("(.+)_(critical|full)_(\\d{4}-\\d{2}-\\d{2})_(\\d{4}-\\d{2}-\\d{2})_([0-9a-f]{12})\\.zip");

    private final ConfigService config;
    private final ObsStore store;
    private final Map<String, Job> jobs = new ConcurrentHashMap<>();
    private final ExecutorService workers = Executors.newFixedThreadPool(2, daemon("obs-log-archive"));
    private final ScheduledExecutorService cleaner = Executors.newSingleThreadScheduledExecutor(daemon("obs-log-archive-cleanup"));

    public LogArchiveService(ConfigService config, ObsStore store) {
        this.config = config;
        this.store = store;
    }

    private static ThreadFactory daemon(String name) {
        return r -> {
            Thread t = new Thread(r, name);
            t.setDaemon(true);
            t.setPriority(Thread.NORM_PRIORITY - 1);   // EBX checks go first
            return t;
        };
    }

    /** Takes back the archives still on disk (their links keep working after a restart), and cleans the rest. */
    @PostConstruct
    public void start() {
        try {
            Path dir = dir();
            Files.createDirectories(dir);
            Instant oldest = Instant.now().minus(keep());
            try (DirectoryStream<Path> files = Files.newDirectoryStream(dir)) {
                for (Path f : files) {
                    String n = f.getFileName().toString();
                    Matcher m = STORED.matcher(n);
                    Instant mtime = Files.getLastModifiedTime(f).toInstant();
                    if (m.matches() && mtime.isAfter(oldest)) {
                        Job j = new Job(m.group(5), realId(m.group(1)), Scope.of(m.group(2)), LocalDate.parse(m.group(3)), LocalDate.parse(m.group(4)),
                                "an administrator", mtime, List.of());
                        j.file = f;
                        j.size = Files.size(f);
                        j.finishedAt = mtime;
                        j.state = State.READY;
                        jobs.put(j.id, j);
                    } else {
                        Files.deleteIfExists(f);   // expired, or a .part left by a stop while zipping
                    }
                }
            }
        } catch (IOException e) {
            LOG.warn("Log archives: could not prepare {}: {}", dir(), e.toString());
        }
        cleaner.scheduleWithFixedDelay(this::cleanUp, 10, 10, TimeUnit.MINUTES);
    }

    /** the environment whose file-name form is this (ids with spaces or underscores are written with dashes) */
    private String realId(String safeId) {
        for (ObsConfig.Instance in : config.get().getInstances()) {
            if (in.getId() != null && safe(in.getId()).equalsIgnoreCase(safeId)) {
                return in.getId();
            }
        }
        return safeId;
    }

    @PreDestroy
    public void stop() {
        jobs.values().forEach(j -> j.cancel = true);
        workers.shutdownNow();
        cleaner.shutdownNow();
    }

    Path dir() {
        return config.get().homeDir().resolve("tmp").resolve("log-archives");
    }

    private Duration keep() {
        Duration d = config.get().getDiagnostics().getLogArchiveKeep();
        return d == null || d.isNegative() || d.isZero() ? Duration.ofHours(24) : d;
    }

    // ---------------------------------------------------------------- requests

    /**
     * Lists the files for the period and starts the archive in the background.
     *
     * @param fromText first day (yyyy-MM-dd), today in the environment's time zone when blank
     * @param toText   last day, the first day when blank
     */
    public Map<String, Object> create(String instanceId, String fromText, String toText, String scopeText, String by) {
        return create(instanceId, fromText, toText, scopeText, by, true);
    }

    /**
     * The same, for a person who may not see where things are (an operator, from the Control tab): with
     * {@code showFolders} false, the answers and errors name no folder.
     */
    public Map<String, Object> create(String instanceId, String fromText, String toText, String scopeText, String by,
                                      boolean showFolders) {
        ObsConfig.Instance in = instance(instanceId);
        Scope scope = Scope.of(scopeText);
        ZoneId zone = zone(in);
        LocalDate today = LocalDate.now(zone);
        LocalDate from = date(fromText, today, "start");
        LocalDate to = date(toText, from, "end");
        if (to.isBefore(from)) {
            throw new IllegalArgumentException("The end date " + to + " is before the start date " + from + ".");
        }
        if (from.isAfter(today)) {
            throw new IllegalArgumentException("The start date " + from + " is in the future.");
        }
        int maxDays = Math.max(1, config.get().getDiagnostics().getLogArchiveMaxDays());
        if (ChronoUnit.DAYS.between(from, to) + 1 > maxDays) {
            throw new IllegalArgumentException("At most " + maxDays + " days in one archive (obs.diagnostics.log-archive-max-days).");
        }
        for (Job j : jobs.values()) {
            if (j.instanceId.equalsIgnoreCase(in.getId()) && j.active()) {
                throw new IllegalStateException("A log archive is already being made for " + in.getId() + ": wait for it, or cancel it.");
            }
        }
        List<Source> sources = sources(in, scope, from, to, zone);
        if (sources.isEmpty()) {
            throw new IllegalStateException("No log files from " + from + (to.equals(from) ? "" : " to " + to) + " in the "
                    + (showFolders ? folders(in) : "log folders of this environment") + ".");
        }
        Path dir = dir();
        try {
            Files.createDirectories(dir);
        } catch (IOException e) {
            throw new IllegalStateException("Cannot create the archive folder " + dir + ": " + e.getMessage());
        }
        long total = sources.stream().mapToLong(Source::size).sum();
        long free = dir.toFile().getUsableSpace();
        // worst case the zip is as large as the logs (already compressed files); plain logs shrink about 10 times
        if (free > 0 && free < total + DISK_MARGIN) {
            throw new IllegalStateException("Not enough free disk space for the archive: " + mb(total) + " of logs, "
                    + mb(free) + " free" + (showFolders ? " in " + dir : "") + ". Choose fewer days or the critical logs only.");
        }
        Job job = new Job(UUID.randomUUID().toString().replace("-", "").substring(0, 12), in.getId(), scope, from, to, by, Instant.now(), sources);
        jobs.put(job.id, job);
        workers.submit(() -> build(job));
        event(in.getId(), "log archive (" + scope.id() + ", " + from + (to.equals(from) ? "" : " to " + to) + ", "
                + sources.size() + " files, " + mb(total) + ") requested by " + by, "INFO");
        return view(job);
    }

    /** The archives of an environment, newest first. */
    public List<Map<String, Object>> list(String instanceId) {
        return jobs.values().stream()
                .filter(j -> j.instanceId.equalsIgnoreCase(instanceId))
                .sorted(Comparator.comparing((Job j) -> j.createdAt).reversed())
                .map(this::view)
                .toList();
    }

    public Map<String, Object> status(String instanceId, String jobId) {
        return view(job(instanceId, jobId));
    }

    /** Cancels an archive being made, or deletes a finished one. */
    public void delete(String instanceId, String jobId, String by) {
        Job j = job(instanceId, jobId);
        if (j.active()) {
            j.cancel = true;   // the worker deletes its .part file
            event(j.instanceId, "log archive cancelled by " + by, "INFO");
        } else {
            jobs.remove(j.id);
            deleteQuietly(j.file);
            event(j.instanceId, "log archive deleted by " + by, "INFO");
        }
    }

    /** The ready archive's file, its download name and size. */
    public record Download(Path file, String name, long size) { }

    public Download download(String instanceId, String jobId, String by) {
        Job j = job(instanceId, jobId);
        if (j.state != State.READY || j.file == null || !Files.isRegularFile(j.file)) {
            throw new IllegalStateException(j.active() ? "The archive is not ready yet." : "This archive is no longer available.");
        }
        event(j.instanceId, "log archive downloaded by " + by + " (" + mb(j.size) + ")", "INFO");
        return new Download(j.file, j.downloadName(), j.size);
    }

    private Job job(String instanceId, String jobId) {
        Job j = jobId == null ? null : jobs.get(jobId);
        if (j == null || !j.instanceId.equalsIgnoreCase(instanceId)) {
            throw new IllegalArgumentException("No such log archive (archives are deleted " + hours(keep()) + " after they are made).");
        }
        return j;
    }

    private Map<String, Object> view(Job j) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", j.id);
        m.put("scope", j.scope.id());
        m.put("from", j.from.toString());
        m.put("to", j.to.toString());
        m.put("state", j.state.name().toLowerCase(Locale.ROOT));
        m.put("by", j.by);
        m.put("createdAt", j.createdAt.toString());
        m.put("files", j.sources.isEmpty() ? null : j.sources.size());
        m.put("filesDone", j.filesDone);
        m.put("bytesTotal", j.bytesTotal);
        m.put("bytesDone", j.bytesDone);
        m.put("percent", j.state == State.READY ? 100 : j.bytesTotal == 0 ? 0 : (int) Math.min(99, j.bytesDone * 100 / j.bytesTotal));
        m.put("sizeBytes", j.size);
        m.put("name", j.downloadName());
        m.put("error", j.error);
        if (j.finishedAt != null) {
            m.put("finishedAt", j.finishedAt.toString());
            if (j.state == State.READY) {
                m.put("expiresAt", j.finishedAt.plus(keep()).toString());
                m.put("download", "api/v1/admin/diagnostics/" + urlPart(j.instanceId) + "/logs/" + j.id + "/download");
            }
        }
        return m;
    }

    // ---------------------------------------------------------------- choosing the files

    /** The files of the period: EBX logs under ebx/, application-server logs under the server's name (tomcat/ ...). */
    List<Source> sources(ObsConfig.Instance in, Scope scope, LocalDate from, LocalDate to, ZoneId zone) {
        List<Source> out = new ArrayList<>();
        Path ebx = folder(in.getLogDir());
        if (ebx != null) {
            Predicate<String> names = scope == Scope.FULL ? n -> true : LogArchiveService::critical;
            out.addAll(select(ebx, "ebx/", names, from, to, zone));
        }
        Path server = folder(in.getServer() == null ? null : in.getServer().getLogDir());
        if (server != null && !server.equals(ebx)) {
            AppServer kind = AppServer.resolve(in, null);
            out.addAll(select(server, kind.id() + "/", n -> true, from, to, zone));
        }
        return out;
    }

    /**
     * Adds an environment's critical logs of the given days to a zip made elsewhere (the support bundle), under prefix,
     * streamed as the log zips are. Returns the list of what was added and skipped, for the bundle's README. An
     * environment without log folders adds nothing.
     */
    public String addCriticalLogs(String instanceId, ZipOutputStream zip, String prefix, LocalDate from, LocalDate to) throws IOException {
        ObsConfig.Instance in = config.get().findInstance(instanceId);
        if (in == null || folder(in.getLogDir()) == null && folder(in.getServer() == null ? null : in.getServer().getLogDir()) == null) {
            return "No log folder is set for this environment: no logs added.\n";
        }
        List<Source> files = sources(in, Scope.CRITICAL, from, to, zone(in));
        Job j = new Job("bundle", in.getId(), Scope.CRITICAL, from, to, "bundle", Instant.now(), files);
        byte[] buf = new byte[BUFFER];
        List<String> skipped = new ArrayList<>();
        StringBuilder list = new StringBuilder();
        for (Source s : files) {
            long copied = add(zip, new Source(s.path(), prefix + s.entry(), s.size()), buf, j, skipped);
            if (copied >= 0) {
                list.append(String.format(Locale.ROOT, "%12d  %s%s%n", copied, prefix, s.entry()));
            }
        }
        skipped.forEach(x -> list.append("    skipped  ").append(x).append('\n'));
        return list.length() == 0 ? "No critical log was written during " + from + (to.equals(from) ? "" : " to " + to) + ".\n" : list.toString();
    }

    /** kernel and persistence logs, current and rotated (kernel.log, kernel.log.2026-11-11, persistence.2026-11-11.log) */
    static boolean critical(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        return n.startsWith("kernel") || n.startsWith("persistence");
    }

    /**
     * The files of one folder (not its sub-folders) that hold lines of the period:
     * <ul>
     *   <li>a date in the name (catalina.2026-11-12.log, kernel.log.2026-11-11, access_log.2026-11-11.log): that day is in the period;</li>
     *   <li>a Liberty rotation stamp (messages_26.11.12_09.41.22.0.log): written from its creation to that day, which meets the period;</li>
     *   <li>no date (kernel.log, server.log, catalina.out): written from its creation to its last change, which meets the period
     *       (when the file system does not keep creation times, any file changed since the start).</li>
     * </ul>
     */
    static List<Source> select(Path dir, String prefix, Predicate<String> names, LocalDate from, LocalDate to, ZoneId zone) {
        List<Source> out = new ArrayList<>();
        try (DirectoryStream<Path> files = Files.newDirectoryStream(dir)) {
            for (Path f : files) {
                String n = f.getFileName().toString();
                if (n.startsWith(".") || !names.test(n)) {
                    continue;
                }
                BasicFileAttributes a;
                try {
                    a = Files.readAttributes(f, BasicFileAttributes.class);
                } catch (IOException e) {
                    continue;
                }
                if (!a.isRegularFile() || !inPeriod(n, a.creationTime(), a.lastModifiedTime(), from, to, zone)) {
                    continue;
                }
                out.add(new Source(f, prefix + n, a.size()));
            }
        } catch (IOException e) {
            LOG.warn("Log archives: cannot list {}: {}", dir, e.toString());
        }
        out.sort(Comparator.comparing(Source::entry));
        return out;
    }

    static boolean inPeriod(String name, FileTime created, FileTime modified, LocalDate from, LocalDate to, ZoneId zone) {
        Matcher iso = ISO_DATE.matcher(name);
        if (iso.find()) {
            LocalDate d = LocalDate.of(Integer.parseInt(iso.group(1)), Integer.parseInt(iso.group(2)), Integer.parseInt(iso.group(3)));
            return !d.isBefore(from) && !d.isAfter(to);
        }
        LocalDate last = LocalDate.ofInstant(modified.toInstant(), zone);
        Matcher lib = LIBERTY_DATE.matcher(name);
        if (lib.find()) {
            last = LocalDate.of(2000 + Integer.parseInt(lib.group(1)), Integer.parseInt(lib.group(2)), Integer.parseInt(lib.group(3)));
        }
        if (last.isBefore(from)) {
            return false;   // nothing written since the start of the period
        }
        boolean knownCreation = created != null && created.compareTo(modified) < 0 && created.toMillis() > 0;
        if (!knownCreation) {
            return true;
        }
        LocalDate first = LocalDate.ofInstant(created.toInstant(), zone);
        return !first.isAfter(to);
    }

    // ---------------------------------------------------------------- making the zip

    void build(Job j) {
        if (j.cancel) {
            finish(j, State.CANCELLED, null);
            return;
        }
        j.state = State.RUNNING;
        String base = safe(j.instanceId) + "_" + j.scope.id() + "_" + j.from + "_" + j.to + "_" + j.id;
        Path part = dir().resolve(base + ".zip.part");
        Path done = dir().resolve(base + ".zip");
        long t0 = System.nanoTime();
        List<String> skipped = new ArrayList<>();
        try {
            try (OutputStream file = Files.newOutputStream(part, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
                 ZipOutputStream zip = new ZipOutputStream(new BufferedOutputStream(file, BUFFER))) {
                byte[] buf = new byte[BUFFER];
                StringBuilder list = new StringBuilder();
                for (Source s : j.sources) {
                    if (j.cancel || Thread.currentThread().isInterrupted()) {
                        throw new CancelledException();
                    }
                    long copied = add(zip, s, buf, j, skipped);
                    if (copied >= 0) {
                        list.append(String.format(Locale.ROOT, "%12d  %s%n", copied, s.entry()));
                    }
                    j.filesDone++;
                }
                zip.setLevel(Deflater.DEFAULT_COMPRESSION);
                ZipEntry readme = new ZipEntry("README.txt");
                zip.putNextEntry(readme);
                zip.write(readme(j, list, skipped).getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
            if (j.cancel) {
                throw new CancelledException();
            }
            Files.move(part, done, StandardCopyOption.ATOMIC_MOVE);
            j.file = done;
            j.size = Files.size(done);
            finish(j, State.READY, null);
            event(j.instanceId, "log archive ready (" + j.scope.id() + ", " + j.filesDone + " files, " + mb(j.bytesDone) + " of logs, "
                    + mb(j.size) + " zipped, " + (System.nanoTime() - t0) / 1_000_000_000 + " s"
                    + (skipped.isEmpty() ? "" : ", " + skipped.size() + " files could not be read") + ")", "INFO");
        } catch (CancelledException e) {
            deleteQuietly(part);
            finish(j, State.CANCELLED, null);
        } catch (Exception | LinkageError e) {
            deleteQuietly(part);
            String msg = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            finish(j, State.FAILED, "The archive could not be made: " + msg);
            LOG.warn("Log archive {} for {} failed: {}", j.id, j.instanceId, e.toString());
            event(j.instanceId, "log archive failed: " + msg, "WARN");
        }
    }

    /**
     * Streams one file into the zip, reading at most the size it has now (a log still being written stops there).
     * Returns the bytes copied, or -1 when the file is gone or cannot be read (it is listed in README.txt).
     */
    private static long add(ZipOutputStream zip, Source s, byte[] buf, Job j, List<String> skipped) throws IOException {
        InputStream in;
        long limit;
        FileTime mtime;
        try {
            in = Files.newInputStream(s.path(), StandardOpenOption.READ);
            limit = Files.size(s.path());
            mtime = Files.getLastModifiedTime(s.path(), LinkOption.NOFOLLOW_LINKS);
        } catch (NoSuchFileException e) {
            skipped.add(s.entry() + ": gone (rotated or deleted while the archive was made)");
            return -1;
        } catch (IOException e) {
            skipped.add(s.entry() + ": cannot be read (" + e.getMessage() + ")");
            return -1;
        }
        long copied = 0;
        try (in) {
            zip.setLevel(COMPRESSED.matcher(s.entry()).matches() ? Deflater.NO_COMPRESSION : Deflater.DEFAULT_COMPRESSION);
            ZipEntry e = new ZipEntry(s.entry());
            e.setLastModifiedTime(mtime);
            zip.putNextEntry(e);
            while (copied < limit) {
                int n;
                try {
                    n = in.read(buf, 0, (int) Math.min(buf.length, limit - copied));
                } catch (IOException readError) {
                    // the entry keeps what was read; a write error (disk full) is not caught here and stops the archive
                    skipped.add(s.entry() + ": cut after " + copied + " bytes (" + readError.getMessage() + ")");
                    break;
                }
                if (n < 0) {
                    break;   // the file shrank (truncated by its writer)
                }
                zip.write(buf, 0, n);
                copied += n;
                j.bytesDone += n;
                if (j.cancel) {
                    throw new CancelledException();
                }
            }
            zip.closeEntry();
        }
        return copied;
    }

    private String readme(Job j, StringBuilder list, List<String> skipped) {
        ObsConfig.Instance in = config.get().findInstance(j.instanceId);
        StringBuilder b = new StringBuilder();
        b.append("Log archive of ").append(j.instanceId).append('\n')
                .append("Logs:     ").append(j.scope == Scope.CRITICAL
                        ? "critical (EBX kernel and persistence logs, application-server logs)"
                        : "full (all EBX logs, application-server logs)").append('\n')
                .append("Period:   ").append(j.from).append(j.to.equals(j.from) ? "" : " to " + j.to).append('\n')
                .append("Made by:  ").append(j.by).append(" at ").append(Instant.now()).append('\n');
        if (in != null) {
            b.append("EBX logs: ").append(in.getLogDir() == null ? "not set" : in.getLogDir()).append('\n')
                    .append("Server logs: ").append(in.getServer() == null || in.getServer().getLogDir() == null ? "not set" : in.getServer().getLogDir()).append('\n');
        }
        b.append("\nFiles that are still being written stop at the size they had when they were copied.\n\n")
                .append("       bytes  file\n").append(list);
        if (!skipped.isEmpty()) {
            b.append("\nNot (fully) included:\n");
            skipped.forEach(s -> b.append("  ").append(s).append('\n'));
        }
        return b.toString();
    }

    private void finish(Job j, State state, String error) {
        j.error = error;
        j.finishedAt = Instant.now();
        j.state = state;
    }

    // ---------------------------------------------------------------- clean-up

    /** Deletes archives older than the keep time, and forgets cancelled or failed requests after it. */
    void cleanUp() {
        try {
            Instant oldest = Instant.now().minus(keep());
            for (Job j : List.copyOf(jobs.values())) {
                if (!j.active() && j.finishedAt != null && j.finishedAt.isBefore(oldest)) {
                    jobs.remove(j.id);
                    deleteQuietly(j.file);
                    if (j.state == State.READY) {
                        LOG.info("Log archive {} of {} deleted after {}", j.id, j.instanceId, hours(keep()));
                    }
                }
            }
            Path dir = dir();
            if (!Files.isDirectory(dir)) {
                return;
            }
            try (DirectoryStream<Path> files = Files.newDirectoryStream(dir)) {
                for (Path f : files) {
                    boolean known = jobs.values().stream().anyMatch(j -> f.equals(j.file) || (j.active() && f.getFileName().toString().contains(j.id)));
                    if (!known && Files.getLastModifiedTime(f).toInstant().isBefore(oldest)) {
                        deleteQuietly(f);
                    }
                }
            }
        } catch (Exception e) {
            LOG.warn("Log archives clean-up: {}", e.toString());
        }
    }

    // ---------------------------------------------------------------- helpers

    private static final class CancelledException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        CancelledException() { super(null, null, false, false); }
    }

    private ObsConfig.Instance instance(String id) {
        ObsConfig.Instance in = config.get().findInstance(id);
        if (in == null) {
            throw new IllegalArgumentException("Unknown environment " + id);
        }
        if (folder(in.getLogDir()) == null && folder(in.getServer() == null ? null : in.getServer().getLogDir()) == null) {
            throw new IllegalStateException("No log folder found for " + in.getId()
                    + ": set the EBX log folder and the application-server log folder in its settings.");
        }
        return in;
    }

    private static String folders(ObsConfig.Instance in) {
        List<String> f = new ArrayList<>();
        if (folder(in.getLogDir()) != null) {
            f.add("EBX log folder");
        }
        if (folder(in.getServer() == null ? null : in.getServer().getLogDir()) != null) {
            f.add("application-server log folder");
        }
        return String.join(" and ", f);
    }

    private static Path folder(String dir) {
        if (dir == null || dir.isBlank()) {
            return null;
        }
        try {
            Path p = Path.of(dir.trim()).toAbsolutePath().normalize();
            return Files.isDirectory(p) ? p : null;
        } catch (Exception e) {
            return null;
        }
    }

    private static LocalDate date(String text, LocalDate dflt, String which) {
        if (text == null || text.isBlank()) {
            return dflt;
        }
        try {
            return LocalDate.parse(text.trim());
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("The " + which + " date '" + text + "' is not a date (yyyy-mm-dd).");
        }
    }

    private static ZoneId zone(ObsConfig.Instance in) {
        try {
            return in.getTimezone() != null && !in.getTimezone().isBlank() ? ZoneId.of(in.getTimezone()) : ZoneId.systemDefault();
        } catch (Exception e) {
            return ZoneId.systemDefault();
        }
    }

    private void event(String instanceId, String text, String level) {
        try {
            store.event(instanceId, "diagnostics", "diagnostics", level, text, null, Instant.now());
        } catch (Exception e) {
            LOG.debug("event not stored: {}", e.toString());
        }
    }

    private static void deleteQuietly(Path f) {
        if (f == null) {
            return;
        }
        try {
            Files.deleteIfExists(f);
        } catch (IOException e) {
            LOG.debug("cannot delete {}: {}", f, e.toString());
        }
    }

    /** environment ids as file names: letters, digits, dot, dash */
    static String safe(String s) {
        return s.replaceAll("[^A-Za-z0-9.-]", "-");
    }

    private static String urlPart(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8).replace("+", "%20");
    }

    static String mb(long bytes) {
        if (bytes < 1024 * 1024) {
            return Math.max(1, (bytes + 1023) / 1024) + " KB";
        }
        double m = bytes / 1048576d;
        return m >= 1024 ? String.format(Locale.ROOT, "%.1f GB", m / 1024) : Math.round(m) + " MB";
    }

    private static String hours(Duration d) {
        return d.toHours() >= 1 ? d.toHours() + " h" : d.toMinutes() >= 1 ? d.toMinutes() + " min" : d.toSeconds() + " s";
    }
}
