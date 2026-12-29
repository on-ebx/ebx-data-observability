package com.on.ebx.observability.collect;

import com.on.ebx.observability.config.EbxPropertiesReader;
import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.store.ObsStore;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.DirectoryStream;
import java.nio.file.FileVisitResult;
import java.nio.file.FileStore;
import java.nio.file.Files;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The disks of EBX, seen from this service: the EBX repository folder (ebx.repository.directory, where EBX keeps its
 * indexes) and the EBX log folder. For each: free space and use, how fast it fills, and the disk test: in a folder of
 * its own inside each one ({@value #TEST_FOLDER}), a small file is written and forced to the disk (the write time),
 * read back straight from the disk, not from memory (the read time), and deleted. Each disk is so timed separately.
 * The test is on unless obs.instances[n].storage.write-test=false; then the read time is that of a small part of the
 * folder's newest file. Nothing else is written in EBX's folders.
 *
 * <p>Checked every obs.thresholds.disk-interval (1 min), each folder on its own bounded thread with a time limit, so a
 * share that hangs never holds the environment's check. Over a network share the figures are those of the share.
 */
@Component
public class DiskProbe {

    private static final Logger LOG = LoggerFactory.getLogger(DiskProbe.class);
    public static final String REPOSITORY = "repository";
    public static final String LOGS = "logs";
    static final int SAMPLE_BYTES = 64 * 1024;
    /** A folder that does not answer within this time is reported, and not asked again until it answers. */
    static final Duration LIMIT = Duration.ofSeconds(10);
    private static final long MB = 1024L * 1024;
    private static final int MAX_LISTED = 500;
    /** Direct I/O (reads past the system's file cache) where the JDK offers it; null otherwise. */
    private static final OpenOption DIRECT = directOption();
    /** The folder of the disk test, made inside the repository and log folders. */
    public static final String TEST_FOLDER = "disk-test";
    /** The fill rate needs this much history (shorter spans turn a deleted file into a wild figure). */
    static final Duration FILL_MIN_SPAN = Duration.ofMinutes(30);
    static final Duration FILL_WINDOW = Duration.ofMinutes(60);

    /** A folder to check: its kind, the folder itself and whether the disk test runs in it. */
    record Folder(String kind, Path dir, boolean writeTest) {
        Path testDir() {
            return dir.resolve(TEST_FOLDER);
        }
    }

    private final ObsStore store;
    private final ThreadPoolExecutor pool;
    private final Map<String, Future<Snapshot.Disk>> hung = new ConcurrentHashMap<>();
    private final Map<String, Deque<long[]>> freeHistory = new ConcurrentHashMap<>();
    private final Map<String, Integer> slowInARow = new ConcurrentHashMap<>();
    private final Map<String, Long> lastRun = new ConcurrentHashMap<>();
    private final Map<String, List<Snapshot.Disk>> last = new ConcurrentHashMap<>();
    /**
     * The EBX folders (their whole size, and the EBX 6 index folders indexes* of the repository) are measured this often:
     * one walk of their files per folder, never on the check's thread.
     */
    static final Duration INDEX_EVERY = Duration.ofMinutes(30);
    /** A walk stops after this many files (the size is then "at least"), so a huge or slow share is never walked for long. */
    static final int FOLDER_MAX_FILES = 1_000_000;
    private final Map<String, Snapshot.Indexes> indexes = new ConcurrentHashMap<>();
    private final Map<String, List<Snapshot.FolderSize>> sizes = new ConcurrentHashMap<>();
    private final Map<String, Long> indexAt = new ConcurrentHashMap<>();
    private final Set<String> indexRunning = ConcurrentHashMap.newKeySet();

    public DiskProbe(ObsStore store) {
        this.store = store;
        AtomicInteger n = new AtomicInteger();
        this.pool = new ThreadPoolExecutor(1, 4, 60, TimeUnit.SECONDS, new ArrayBlockingQueue<>(32), r -> {
            Thread t = new Thread(r, "obs-disk-" + n.incrementAndGet());
            t.setDaemon(true);
            return t;
        });
    }

    @PreDestroy
    void stop() {
        pool.shutdownNow();
    }

    /** The disks of an environment: measured when due (or forced), otherwise the last figures. */
    public List<Snapshot.Disk> check(ObsConfig cfg, ObsConfig.Instance in, boolean force) {
        ObsConfig.Thresholds th = cfg.thresholdsInUse();
        Duration every = th.getDiskInterval() == null ? Duration.ofMinutes(1) : th.getDiskInterval();
        long now = System.currentTimeMillis();
        Long at = lastRun.get(in.getId());
        List<Snapshot.Disk> prev = last.get(in.getId());
        if (!force && prev != null && at != null && now - at < every.toMillis()) {
            return prev;
        }
        lastRun.put(in.getId(), now);
        List<Snapshot.Disk> out = new ArrayList<>();
        for (Folder f : folders(in)) {
            out.add(measure(in, f, th, now));
        }
        last.put(in.getId(), out);
        return out;
    }

    /**
     * The size of the EBX 6 index folders of the repository (indexes*): the last measure at once (null before the first
     * one, or when there are none, as with other EBX versions), and a new walk of the folders started in the background
     * when due (it also measures the folders' own size, folderSizes).
     */
    public Snapshot.Indexes indexes(ObsConfig.Instance in) {
        List<Folder> folders = folders(in);
        String id = in.getId();
        if (folders.isEmpty()) {
            return null;
        }
        Long at = indexAt.get(id);
        long now = System.currentTimeMillis();
        if ((at == null || now - at >= INDEX_EVERY.toMillis()) && indexRunning.add(id)) {
            indexAt.put(id, now);
            try {
                pool.submit(() -> {
                    try {
                        measureSizes(id, folders);
                    } finally {
                        indexRunning.remove(id);
                    }
                });
            } catch (RejectedExecutionException e) {
                indexRunning.remove(id);
                indexAt.remove(id);   // the disk threads are busy: tried again at the next check
            }
        }
        return indexes.get(id);
    }

    /** The size of each EBX folder of an environment (repository, logs), from the last walk; empty before the first. */
    public List<Snapshot.FolderSize> folderSizes(ObsConfig.Instance in) {
        return sizes.getOrDefault(in.getId(), List.of());
    }

    /** One walk per folder: its whole size, and for the repository the part in its index folders. */
    private void measureSizes(String id, List<Folder> folders) {
        List<Snapshot.FolderSize> out = new ArrayList<>();
        Snapshot.Indexes ix = null;
        for (Folder f : folders) {
            try {
                Walk w = walk(f.kind(), f.dir(), FOLDER_MAX_FILES);
                out.add(w.folder());
                if (REPOSITORY.equals(f.kind())) {
                    ix = w.indexes();
                }
            } catch (Exception e) {
                LOG.debug("Folder {} of {} not measured: {}", f.kind(), id, e.toString());
            }
        }
        sizes.put(id, List.copyOf(out));
        if (ix == null) {
            indexes.remove(id);
        } else {
            indexes.put(id, ix);
        }
    }

    /** A folder walked once: its whole size, and the part in the indexes* folders right under it (null: none). */
    record Walk(Snapshot.FolderSize folder, Snapshot.Indexes indexes) { }

    /** The indexes* folders directly under the repository folder, walked and added up; null when there are none. */
    static Snapshot.Indexes indexSize(Path repo, int maxFiles) throws IOException {
        return walk(REPOSITORY, repo, maxFiles).indexes();
    }

    /**
     * Walks a folder and adds up the size of its files, stopping after maxFiles files (then approximate); for the
     * repository, the files under its indexes* folders are added up apart too.
     */
    static Walk walk(String kind, Path root, int maxFiles) throws IOException {
        long t0 = System.nanoTime();
        long[] bytes = {0, 0};   // all files, index files
        long[] files = {0, 0};
        Set<Path> indexDirs = new HashSet<>();
        boolean[] cut = {false};
        // the index folders are listed first: known even when the walk stops at its limit of files before reaching them
        if (REPOSITORY.equals(kind)) {
            try (DirectoryStream<Path> ds = Files.newDirectoryStream(root, p -> Files.isDirectory(p) && p.getFileName().toString().startsWith("indexes"))) {
                ds.forEach(indexDirs::add);
            }
        }
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes a) {
                if (!a.isRegularFile()) {
                    return FileVisitResult.CONTINUE;
                }
                bytes[0] += a.size();
                Path rel = root.relativize(file);
                if (rel.getNameCount() > 1 && indexDirs.contains(root.resolve(rel.getName(0)))) {
                    bytes[1] += a.size();
                    files[1]++;
                }
                if (++files[0] >= maxFiles) {
                    cut[0] = true;
                    return FileVisitResult.TERMINATE;
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException e) {
                return FileVisitResult.CONTINUE;   // a file EBX removed while it was walked, or one it may not read
            }
        });
        Instant now = Instant.now();
        long took = (System.nanoTime() - t0) / 1_000_000;
        Snapshot.FolderSize size = new Snapshot.FolderSize(kind, bytes[0] / MB, files[0], cut[0], now, took);
        Snapshot.Indexes ix = indexDirs.isEmpty() ? null : new Snapshot.Indexes(bytes[1] / MB, indexDirs.size(), files[1], cut[0], now, took);
        return new Walk(size, ix);
    }

    /** Forgets an environment (removed from the settings). */
    public void forget(String instanceId) {
        lastRun.remove(instanceId);
        last.remove(instanceId);
        indexes.remove(instanceId);
        sizes.remove(instanceId);
        indexAt.remove(instanceId);
        // kept per folder: "id|kind"
        String prefix = instanceId + '|';
        for (Map<String, ?> m : List.of(hung, freeHistory, slowInARow)) {
            m.keySet().removeIf(k -> k.startsWith(prefix));
        }
    }

    /** Number of folders something is kept for (tests). */
    int keptFolders() {
        return hung.size() + freeHistory.size() + slowInARow.size();
    }

    /** The folders of an environment: the repository folder (set, or read from ebx.properties) and the log folder. */
    static List<Folder> folders(ObsConfig.Instance in) {
        List<Folder> out = new ArrayList<>();
        String repo = repositoryDir(in);
        boolean test = in.getStorage() == null || in.getStorage().isWriteTest();
        if (repo != null) {
            out.add(new Folder(REPOSITORY, Path.of(repo), test));
        }
        if (in.getLogDir() != null && !in.getLogDir().isBlank()) {
            out.add(new Folder(LOGS, Path.of(in.getLogDir().trim()), test));
        }
        return out;
    }

    /** obs.instances[n].storage.repository-dir, or ebx.repository.directory of the environment's ebx.properties. */
    public static String repositoryDir(ObsConfig.Instance in) {
        if (in.getStorage() != null && in.getStorage().getRepositoryDir() != null) {
            return in.getStorage().getRepositoryDir();
        }
        if (in.getEbxProperties() == null || in.getEbxProperties().isBlank()) {
            return null;
        }
        try {
            return EbxPropertiesReader.repositoryDirectory(in.getEbxProperties().trim());
        } catch (Exception e) {
            return null;
        }
    }

    private Snapshot.Disk measure(ObsConfig.Instance in, Folder f, ObsConfig.Thresholds th, long now) {
        String key = in.getId() + '|' + f.kind();
        Future<Snapshot.Disk> stuck = hung.get(key);
        Snapshot.Disk d;
        if (stuck != null && !stuck.isDone()) {
            d = failed(f, "The disk has not answered for more than " + LIMIT.toSeconds() + " s", slow(key, true));
        } else {
            hung.remove(key);
            Future<Snapshot.Disk> job;
            try {
                job = pool.submit(() -> read(f));
            } catch (RejectedExecutionException e) {
                return failed(f, "Too many disk checks waiting; skipped this time", slowInARow.getOrDefault(key, 0));
            }
            try {
                d = job.get(LIMIT.toMillis(), TimeUnit.MILLISECONDS);
            } catch (TimeoutException e) {
                hung.put(key, job);
                d = failed(f, "The disk did not answer within " + LIMIT.toSeconds() + " s", slow(key, true));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return failed(f, "interrupted", slowInARow.getOrDefault(key, 0));
            } catch (Exception e) {
                d = failed(f, "Check failed: " + e.getClass().getSimpleName(), slowInARow.getOrDefault(key, 0));
            }
        }
        if (!"OK".equals(d.status())) {
            return d;
        }
        boolean isSlow = over(d.readMs(), th.getDiskReadSlow()) || over(d.writeMs(), th.getDiskWriteSlow());
        int streak = slow(key, isSlow);
        Double rate = fillRate(key, now, d.freeMb());
        d = new Snapshot.Disk(d.kind(), d.status(), d.totalMb(), d.freeMb(), d.usedPercent(), d.readMs(), d.writeMs(), rate,
                d.writeTest(), d.error(), streak);
        String m = "disk_" + f.kind() + "_";
        if (d.usedPercent() != null) {
            store.sample(in.getId(), m + "used_percent", null, d.usedPercent());
        }
        store.sample(in.getId(), m + "free_mb", null, d.freeMb());
        if (d.readMs() != null) {
            store.sample(in.getId(), m + "read_ms", null, d.readMs());
        }
        if (d.writeMs() != null) {
            store.sample(in.getId(), m + "write_ms", null, d.writeMs());
        }
        return d;
    }

    /** A time in ms above a limit (limits under 1 ms are compared to the 0.01 ms). */
    static boolean over(Double ms, Duration limit) {
        return ms != null && limit != null && ms * 1_000_000 > limit.toNanos();
    }

    private int slow(String key, boolean isSlow) {
        return slowInARow.merge(key, isSlow ? 1 : 0, (a, b) -> b == 0 ? 0 : a + 1);
    }

    /**
     * MB per hour the free space shrinks (negative: it grows): the slope of a straight line through the last hour's
     * figures, once they cover at least half an hour. A line, not first against last, so one file written or deleted
     * just then does not make the figure jump.
     */
    private Double fillRate(String key, long now, long freeMb) {
        Deque<long[]> h = freeHistory.computeIfAbsent(key, k -> new ArrayDeque<>());
        synchronized (h) {
            h.addLast(new long[] {now, freeMb});
            while (h.size() > 1 && now - h.peekFirst()[0] > FILL_WINDOW.toMillis()) {
                h.pollFirst();
            }
            return slope(h, now);
        }
    }

    /** Shrinking MB per hour of (time ms, free MB) points by least squares; null with less than FILL_MIN_SPAN of points. */
    static Double slope(Iterable<long[]> points, long now) {
        double n = 0;
        double sx = 0;
        double sy = 0;
        double sxx = 0;
        double sxy = 0;
        long first = Long.MAX_VALUE;
        for (long[] p : points) {
            double x = (p[0] - now) / 3_600_000d;
            n++;
            sx += x;
            sy += p[1];
            sxx += x * x;
            sxy += x * p[1];
            first = Math.min(first, p[0]);
        }
        if (n < 3 || now - first < FILL_MIN_SPAN.toMillis()) {
            return null;
        }
        double den = n * sxx - sx * sx;
        if (den == 0) {
            return null;
        }
        double perHour = (n * sxy - sx * sy) / den;
        return Math.round(-perHour * 10) / 10d;
    }

    private static Snapshot.Disk failed(Folder f, String why, int streak) {
        return new Snapshot.Disk(f.kind(), "ERROR", null, null, null, null, null, null, f.writeTest(), why, streak);
    }

    /** Space, read time and the write test of one folder (runs on the disk thread; errors name no path: viewers see them). */
    static Snapshot.Disk read(Folder f) {
        Path dir = f.dir();
        if (!Files.isDirectory(dir)) {
            return failed(f, "The folder cannot be reached from this service", 0);
        }
        long total;
        long free;
        try {
            FileStore fs = Files.getFileStore(dir);
            total = fs.getTotalSpace() / MB;
            free = fs.getUsableSpace() / MB;
        } catch (Exception e) {
            return failed(f, "The disk space cannot be read: " + e.getClass().getSimpleName(), 0);
        }
        Double used = total > 0 ? Math.round((total - free) * 1000d / total) / 10d : null;
        Double readMs = null;
        Double writeMs = null;
        String note = null;
        if (f.writeTest()) {
            try {
                double[] rw = diskTest(f.testDir());
                writeMs = rw[0];
                readMs = rw[1];
            } catch (Exception e) {
                note = "Disk test failed: " + e.getClass().getSimpleName()
                        + (Files.isDirectory(f.testDir()) ? "" : " (the " + TEST_FOLDER + " folder cannot be made: this service's account needs write access)");
            }
        }
        if (readMs == null) {
            try {
                readMs = timeRead(dir);
            } catch (Exception e) {
                note = (note == null ? "" : note + "; ") + "The folder cannot be read: " + e.getClass().getSimpleName();
            }
        }
        return new Snapshot.Disk(f.kind(), "OK", total, free, used, readMs, writeMs, null, f.writeTest(), note, 0);
    }

    /** Lists the folder (and one subfolder when it holds no file) and reads up to 64 KB of its newest file. */
    static double timeRead(Path dir) throws Exception {
        long t0 = System.nanoTime();
        Path newest = newestFile(dir);
        if (newest == null) {
            Path sub = firstSubfolder(dir);
            newest = sub == null ? null : newestFile(sub);
        }
        if (newest != null) {
            try (InputStream in = Files.newInputStream(newest)) {
                in.readNBytes(SAMPLE_BYTES);
            }
        }
        return ms(System.nanoTime() - t0);
    }

    /** Nanoseconds as ms rounded to 0.01. */
    static double ms(long nanos) {
        return Math.max(0, Math.round(nanos / 10_000d) / 100d);
    }

    private static Path newestFile(Path dir) throws Exception {
        Path best = null;
        long bestAt = Long.MIN_VALUE;
        int n = 0;
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir)) {
            for (Path p : ds) {
                if (++n > MAX_LISTED) {
                    break;
                }
                if (Files.isRegularFile(p)) {
                    long at = Files.getLastModifiedTime(p).toMillis();
                    if (at > bestAt) {
                        bestAt = at;
                        best = p;
                    }
                }
            }
        }
        return best;
    }

    private static Path firstSubfolder(Path dir) throws Exception {
        int n = 0;
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir)) {
            for (Path p : ds) {
                if (++n > MAX_LISTED) {
                    break;
                }
                if (Files.isDirectory(p)) {
                    return p;
                }
            }
        }
        return null;
    }

    /**
     * The disk test in its own folder (made when missing): writes 64 KB and forces it to the disk (what EBX does when it
     * writes its indexes), then reads it back straight from the disk, past the system's file cache when the system
     * allows it, and deletes it. Returns {write ms, read ms}.
     */
    static double[] diskTest(Path testDir) throws Exception {
        Files.createDirectories(testDir);
        Path file = testDir.resolve("ebx-observability-" + ProcessHandle.current().pid() + ".tmp");
        byte[] data = new byte[SAMPLE_BYTES];
        ThreadLocalRandom.current().nextBytes(data);
        try {
            long t0 = System.nanoTime();
            try (FileChannel ch = FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.WRITE,
                    StandardOpenOption.TRUNCATE_EXISTING)) {
                ByteBuffer b = ByteBuffer.wrap(data);
                while (b.hasRemaining()) {
                    ch.write(b);
                }
                ch.force(true);
            }
            double write = ms(System.nanoTime() - t0);
            return new double[] {write, readBack(file)};
        } finally {
            try {
                Files.deleteIfExists(file);
            } catch (Exception e) {
                LOG.debug("disk test file not deleted: {}", e.getMessage());
            }
        }
    }

    /** Reads the test file with direct I/O (no file cache), or normally where the file system refuses it. */
    static double readBack(Path file) throws Exception {
        int block;
        try {
            block = (int) Math.max(512, Files.getFileStore(file).getBlockSize());
        } catch (Exception e) {
            block = 4096;
        }
        ByteBuffer buf = ByteBuffer.allocateDirect(SAMPLE_BYTES + block).alignedSlice(block);
        buf.limit(SAMPLE_BYTES);
        try {
            if (DIRECT == null) {
                throw new UnsupportedOperationException("no direct I/O in this JDK");
            }
            long t0 = System.nanoTime();
            try (FileChannel ch = FileChannel.open(file, StandardOpenOption.READ, DIRECT)) {
                while (buf.hasRemaining() && ch.read(buf) > 0) {
                    // read on
                }
            }
            return ms(System.nanoTime() - t0);
        } catch (UnsupportedOperationException | IOException e) {
            LOG.debug("direct read not possible here, reading through the file cache: {}", e.getMessage());
            long t0 = System.nanoTime();
            byte[] back = Files.readAllBytes(file);
            if (back.length != SAMPLE_BYTES) {
                throw new IllegalStateException("read back " + back.length + " bytes");
            }
            return ms(System.nanoTime() - t0);
        }
    }

    /** com.sun.nio.file.ExtendedOpenOption.DIRECT, looked up so that a JDK without it still runs (normal reads then). */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static OpenOption directOption() {
        try {
            Class<? extends Enum> type = (Class<? extends Enum>) Class.forName("com.sun.nio.file.ExtendedOpenOption");
            return (OpenOption) Enum.valueOf(type, "DIRECT");
        } catch (ReflectiveOperationException | IllegalArgumentException | ClassCastException e) {
            return null;
        }
    }
}
