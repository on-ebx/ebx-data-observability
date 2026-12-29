package com.on.ebx.observability.collect;

import com.on.ebx.observability.config.LicenseLimits;
import com.on.ebx.observability.config.ObsConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

/**
 * What EBX writes in kernel.log when it starts: its license (EBX(R) license [...], with the days left or the end date)
 * and its product version ("EBX(R) product version : 6.2.3 HF-3"; EBX 5 writes EBX(TM) for EBX(R), and no version in
 * its log lines, so this is where its version is found), and how long it took to start (from the Java process start,
 * "VM start time", or "**** Server Started", to "EBX(R)
 * started and initialized.", when EBX has finished starting and is ready for users). Read from the EBX log folder, so only for environments whose logs this service can read.
 *
 * <p>Cheap on big logs: the dated older files (kernel.log.2026-12-03, .gz too) are read once each, line by line, keeping
 * only the few lines that matter; kernel.log is read from where the last check stopped. Start-ups are kept by the time EBX
 * finished starting, so a file read twice (kernel.log, then the same lines in its dated copy) counts each one once.
 */
@Component
public class EbxKernelLog {

    private static final Logger LOG = LoggerFactory.getLogger(EbxKernelLog.class);
    static final String KERNEL = "kernel.log";
    /** Start-ups kept per environment (the average is over the last AVERAGE_OF). */
    static final int KEEP = 20;
    static final int AVERAGE_OF = 10;
    /** Older dated files read at most (the newest ones), and kernel.log read at most per check. */
    static final int MAX_OLD_FILES = 60;
    static final long MAX_BYTES_PER_CHECK = 64L * 1024 * 1024;
    /** kernel.log is read in pieces of this size, so a big first read never holds the whole file in memory. */
    static final int CHUNK = 1024 * 1024;
    /**
     * How often the folder is listed for dated older copies (and right away when kernel.log was rotated). They change
     * about once a day, so listing and checking every file at each check (every few seconds, often on a network share)
     * would be wasted work.
     */
    static final Duration OLDER_FILES_EVERY = Duration.ofMinutes(10);
    /** A start-up longer than this is not one (a "started and initialized" line far from its start, after a lost line). */
    static final Duration MAX_STARTUP = Duration.ofHours(6);

    static final Pattern LINE_TIME = Pattern.compile("^(\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2})[,.](\\d{3})");
    static final Pattern LICENSE = Pattern.compile("EBX\\((?:R|TM)\\) license \\[(.*)](.*)$");
    static final Pattern PRODUCT_VERSION = Pattern.compile("EBX\\((?:R|TM)\\) product version\\s*:\\s*(\\S+)");
    static final Pattern VM_START = Pattern.compile("VM start time\\s*:\\s*(\\d{4})/(\\d{2})/(\\d{2})-(\\d{2}):(\\d{2}):(\\d{2})");
    static final Pattern DAYS_LEFT = Pattern.compile("expires? in (\\d+) days?", Pattern.CASE_INSENSITIVE);
    static final Pattern ISO_DATE = Pattern.compile("(?:expir\\w*|valid until|until|end\\w*)\\D{0,20}(\\d{4})[-/](\\d{2})[-/](\\d{2})",
            Pattern.CASE_INSENSITIVE);
    static final Pattern NAMED_DATE = Pattern.compile("(?:expir\\w*|valid until|until|end\\w*)\\D{0,20}?((?-i:[A-Z][a-z]{2,8}) \\d{1,2},? \\d{4})",
            Pattern.CASE_INSENSITIVE);
    private static final DateTimeFormatter LINE_TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    /** The last license line: its text, when it was written, and what it says about the end date. */
    record LicenseLine(Instant at, String text, LocalDate expires, boolean expired, boolean missing, boolean trial) {

        LicenseLine(Instant at, String text, LocalDate expires, boolean expired, boolean missing) {
            this(at, text, expires, expired, missing, false);
        }
    }

    /** One start-up: from the Java process start (or EBX's own start line) to "EBX(R) started and initialized.". */
    record Startup(Instant start, Instant ready) {
        long millis() {
            return Duration.between(start, ready).toMillis();
        }
    }

    /** A dated older copy of kernel.log, with its size and date read once. */
    private record Older(Path path, long size, long modified) { }

    /** A start-up seen begun but not yet ready (its lines may span two checks). */
    private static final class Pending {
        Instant serverStarted;
        Instant vmStart;
    }

    /** What is known of one environment, kept between checks. */
    private static final class State {
        String dir;
        long offset;
        Instant lastLine;
        Pending pending;
        LicenseLine license;
        /** The product version from the newest configuration block, and when it was written. */
        String version;
        Instant versionAt;
        final Map<String, Long> oldFiles = new ConcurrentHashMap<>();
        /** When the folder was last listed for older copies (System.nanoTime), 0 for never. */
        long olderListedAt;
        final TreeMap<Instant, Startup> startups = new TreeMap<>();
    }

    private final Map<String, State> states = new ConcurrentHashMap<>();
    /** OLDER_FILES_EVERY; tests shorten it. */
    Duration olderFilesEvery = OLDER_FILES_EVERY;

    /** The license and start-up times of an environment, or nulls when its EBX log folder cannot be read. */
    public Snapshot.Ebx read(ObsConfig cfg, ObsConfig.Instance in) {
        if (in.getLogDir() == null || in.getLogDir().isBlank() || !Files.isDirectory(Path.of(in.getLogDir().trim()))) {
            return null;
        }
        Path dir = Path.of(in.getLogDir().trim());
        ZoneId zone = in.getTimezone() != null ? ZoneId.of(in.getTimezone()) : ZoneId.systemDefault();
        State st;
        synchronized (states) {
            st = states.computeIfAbsent(in.getId(), k -> new State());
            if (!dir.toString().equals(st.dir)) {
                // a new folder: start over
                st = new State();
                st.dir = dir.toString();
                states.put(in.getId(), st);
            }
        }
        synchronized (st) {
            Path kernel = dir.resolve(KERNEL);
            long now = System.nanoTime();
            boolean rotated = size(kernel) < st.offset;
            if (st.olderListedAt == 0 || rotated || now - st.olderListedAt >= olderFilesEvery.toNanos()) {
                readOldFiles(st, dir, zone);
                st.olderListedAt = now == 0 ? 1 : now;
            }
            readCurrent(st, kernel, zone);
            return new Snapshot.Ebx(license(st.license, LocalDate.now(zone), cfg.thresholdsInUse(), in),
                    startups(new ArrayList<>(st.startups.values())));
        }
    }

    /**
     * The EBX product version written in kernel.log when EBX last started (5.9.10, 6.2.3), or null when not seen. Used
     * when the log lines carry no version, as with EBX 5.
     */
    public String productVersion(String instanceId) {
        State st = states.get(instanceId);
        if (st == null) {
            return null;
        }
        synchronized (st) {
            return st.version;
        }
    }

    /** Forgets an environment (removed from the settings). */
    public void forget(String instanceId) {
        states.remove(instanceId);
    }

    /** Number of older copies remembered for an environment (tests). */
    int oldFilesKept(String instanceId) {
        State st = states.get(instanceId);
        return st == null ? 0 : st.oldFiles.size();
    }

    /** The dated older kernel logs not read yet (or changed since), oldest first, at most the newest MAX_OLD_FILES. */
    private void readOldFiles(State st, Path dir, ZoneId zone) {
        // each file's size and date read once (one call per file, which matters on a network share)
        List<Older> old = new ArrayList<>();
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir, KERNEL + ".*")) {
            for (Path p : ds) {
                try {
                    BasicFileAttributes a = Files.readAttributes(p, BasicFileAttributes.class);
                    if (a.isRegularFile()) {
                        old.add(new Older(p, a.size(), a.lastModifiedTime().toMillis()));
                    }
                } catch (IOException e) {
                    // gone or unreadable: skipped
                }
            }
        } catch (IOException e) {
            return;
        }
        old.sort(Comparator.comparingLong(Older::modified));
        if (old.size() > MAX_OLD_FILES) {
            old = old.subList(old.size() - MAX_OLD_FILES, old.size());
        }
        // only the copies still there (and among the newest) are remembered
        Set<String> listed = new HashSet<>();
        old.forEach(o -> listed.add(o.path().getFileName().toString()));
        st.oldFiles.keySet().retainAll(listed);
        for (Older o : old) {
            Path p = o.path();
            long stamp = o.size() ^ o.modified();
            String name = p.getFileName().toString();
            if (Long.valueOf(stamp).equals(st.oldFiles.get(name))) {
                continue;
            }
            try (InputStream raw = Files.newInputStream(p);
                 InputStream in = name.endsWith(".gz") ? new GZIPInputStream(raw) : raw;
                 BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                Scan scan = new Scan(zone);
                String line;
                while ((line = r.readLine()) != null) {
                    scan.line(line);
                }
                scan.into(st, false);
                st.oldFiles.put(name, stamp);
            } catch (IOException | RuntimeException e) {
                LOG.debug("{} not read: {}", name, e.toString());
            }
        }
    }

    /** kernel.log from where the last check stopped (from the start when it was rotated or is new). */
    private void readCurrent(State st, Path file, ZoneId zone) {
        long size = size(file);
        if (size < st.offset) {
            st.offset = 0;
            st.pending = null;
        }
        if (size == st.offset) {
            return;
        }
        long to = Math.min(size, st.offset + MAX_BYTES_PER_CHECK);
        Scan scan = new Scan(zone);
        scan.pending = st.pending;
        scan.lastLine = st.lastLine;
        long pos = st.offset;
        byte[] buf = new byte[(int) Math.min(CHUNK, to - pos)];
        try (RandomAccessFile raf = new RandomAccessFile(file.toFile(), "r")) {
            // piece by piece, each up to its last whole line; a line cut by the end of a piece is read with the next
            while (pos < to) {
                int len = (int) Math.min(buf.length, to - pos);
                raf.seek(pos);
                raf.readFully(buf, 0, len);
                int end = len;
                while (end > 0 && buf[end - 1] != '\n') {
                    end--;
                }
                if (end == 0) {
                    if (len < buf.length) {
                        break;      // the last line is not finished yet: read it at the next check
                    }
                    pos += len;     // a line longer than a piece: not one EBX writes about its license or start
                    continue;
                }
                for (String line : new String(buf, 0, end, StandardCharsets.UTF_8).split("\r?\n")) {
                    scan.line(line);
                }
                pos += end;
            }
        } catch (IOException e) {
            // read again from the same place at the next check
        }
        if (pos == st.offset) {
            return;
        }
        scan.into(st, true);
        st.offset = pos;
    }

    /** The lines that matter in one run through a file. */
    static final class Scan {
        final ZoneId zone;
        Instant lastLine;
        Pending pending;
        LicenseLine license;
        String version;
        Instant versionAt;
        final List<Startup> startups = new ArrayList<>();

        Scan(ZoneId zone) {
            this.zone = zone;
        }

        void line(String line) {
            Matcher t = LINE_TIME.matcher(line);
            if (t.find()) {
                lastLine = LocalDateTime.parse(t.group(1), LINE_TS).withNano(Integer.parseInt(t.group(2)) * 1_000_000).atZone(zone).toInstant();
            }
            if (line.indexOf("**** Server Started") >= 0 && line.indexOf(" log.kernel ") >= 0 && lastLine != null) {
                pending = new Pending();
                pending.serverStarted = lastLine;
            } else if (line.indexOf("VM start time") >= 0 && pending != null && pending.vmStart == null) {
                Matcher m = VM_START.matcher(line);
                if (m.find()) {
                    pending.vmStart = LocalDateTime.of(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)), Integer.parseInt(m.group(3)),
                            Integer.parseInt(m.group(4)), Integer.parseInt(m.group(5)), Integer.parseInt(m.group(6))).atZone(zone).toInstant();
                }
            } else if (says(line, "product version") && lastLine != null) {
                Matcher m = PRODUCT_VERSION.matcher(line);
                if (m.find()) {
                    version = m.group(1);
                    versionAt = lastLine;
                }
            } else if (says(line, "started and initialized") && pending != null && lastLine != null) {
                Instant from = pending.vmStart != null && !pending.vmStart.isAfter(pending.serverStarted) ? pending.vmStart : pending.serverStarted;
                Startup s = new Startup(from, lastLine);
                if (!s.ready().isBefore(s.start()) && Duration.between(s.start(), s.ready()).compareTo(MAX_STARTUP) <= 0) {
                    startups.add(s);
                }
                pending = null;
            } else if (says(line, "license [") && lastLine != null) {
                Matcher m = LICENSE.matcher(line);
                if (m.find()) {
                    license = licenseLine(lastLine, m.group(1), m.group(2), zone);
                }
            }
        }

        /** "EBX(R) " + what (EBX 6), or "EBX(TM) " + what (EBX 5). */
        private static boolean says(String line, String what) {
            return line.indexOf("EBX(R) " + what) >= 0 || line.indexOf("EBX(TM) " + what) >= 0;
        }

        /** Adds what this run found to what is known (the newest license line wins). */
        void into(State st, boolean current) {
            for (Startup s : startups) {
                st.startups.put(s.ready(), s);
            }
            while (st.startups.size() > KEEP) {
                st.startups.pollFirstEntry();
            }
            if (license != null && (st.license == null || !license.at().isBefore(st.license.at()))) {
                st.license = license;
            }
            if (version != null && (st.versionAt == null || !versionAt.isBefore(st.versionAt))) {
                st.version = version;
                st.versionAt = versionAt;
            }
            if (current) {
                st.pending = pending;
                st.lastLine = lastLine;
            }
        }
    }

    /** What a license line says: the end date (from "expires in N days" counted from the line's date, or a date). */
    static LicenseLine licenseLine(Instant at, String inner, String after, ZoneId zone) {
        String all = inner + " " + after;
        boolean missing = all.toLowerCase(Locale.ROOT).contains("missing");
        boolean expired = all.toUpperCase(Locale.ROOT).contains("EXPIRED") || all.toLowerCase(Locale.ROOT).contains("has expired");
        LocalDate expires = null;
        Matcher d = DAYS_LEFT.matcher(inner);
        if (d.find()) {
            expires = at.atZone(zone).toLocalDate().plusDays(Long.parseLong(d.group(1)));
        } else {
            Matcher iso = ISO_DATE.matcher(all);
            if (iso.find()) {
                try {
                    expires = LocalDate.of(Integer.parseInt(iso.group(1)), Integer.parseInt(iso.group(2)), Integer.parseInt(iso.group(3)));
                } catch (RuntimeException e) {
                    expires = null;
                }
            } else {
                Matcher named = NAMED_DATE.matcher(all);
                if (named.find()) {
                    try {
                        expires = LocalDate.parse(named.group(1).replace(",", ""), DateTimeFormatter.ofPattern("MMMM d yyyy", Locale.ENGLISH));
                    } catch (RuntimeException e) {
                        try {
                            expires = LocalDate.parse(named.group(1).replace(",", ""), DateTimeFormatter.ofPattern("MMM d yyyy", Locale.ENGLISH));
                        } catch (RuntimeException e2) {
                            expires = null;
                        }
                    }
                }
            }
        }
        // the kind of license, without the end date already shown on its own: "Trial - Evaluation only"
        String text = inner.replaceAll("\\s*\\((?i:expires?)[^)]*\\)", "").replaceAll("\\s*-\\s*Trial\\s*-\\s*EXPIRED\\s*!?", "").trim();
        if (text.length() > 120) {
            text = text.substring(0, 120);
        }
        return new LicenseLine(at, text, expires, expired, missing, trial(all));
    }

    /** Whether a license line is about an evaluation or trial license ("Trial - Evaluation only", "Evaluation license"). */
    static boolean trial(String line) {
        String s = line == null ? "" : line.toLowerCase(Locale.ROOT);
        return s.contains("trial") || s.contains("evaluation");
    }

    /**
     * The license as shown, with the limits of its kind for this environment: an evaluation or trial license uses the
     * trial limits (15 and 7 days by default), any other the enterprise ones (180 and 60 days by default).
     */
    static Snapshot.License license(LicenseLine l, LocalDate today, ObsConfig.Thresholds global, ObsConfig.Instance in) {
        if (l == null) {
            return null;
        }
        int[] lim = (in.getLicense() == null ? new LicenseLimits() : in.getLicense()).effective(global, l.trial());
        Snapshot.License s = license(l, today, lim[0], lim[1]);
        return new Snapshot.License(s.status(), s.text(), s.expires(), s.daysLeft(), s.seenAt(), l.trial(), lim[0], lim[1]);
    }

    /** The license as shown: status OK, WARNING (warn days or fewer left), CRITICAL (crit days or fewer), EXPIRED, MISSING. */
    static Snapshot.License license(LicenseLine l, LocalDate today, int warnDays, int critDays) {
        if (l == null) {
            return null;
        }
        Long left = l.expires() == null ? null : ChronoUnit.DAYS.between(today, l.expires());
        String status;
        if (l.missing()) {
            status = "MISSING";
        } else if (l.expired() || (left != null && left < 0)) {
            status = "EXPIRED";
        } else if (left != null && left <= critDays) {
            status = "CRITICAL";
        } else if (left != null && left <= warnDays) {
            status = "WARNING";
        } else {
            status = "OK";
        }
        return new Snapshot.License(status, l.text(), l.expires() == null ? null : l.expires().toString(), left, l.at());
    }

    /** The last start-up and the average of the last AVERAGE_OF, in seconds to 0.1 s. */
    static Snapshot.Startups startups(List<Startup> all) {
        if (all.isEmpty()) {
            return null;
        }
        Startup last = all.get(all.size() - 1);
        List<Startup> recent = all.subList(Math.max(0, all.size() - AVERAGE_OF), all.size());
        double avg = recent.stream().mapToLong(Startup::millis).average().orElse(0);
        List<Double> seconds = recent.stream().map(s -> seconds(s.millis())).toList();
        return new Snapshot.Startups(seconds(last.millis()), last.ready(), seconds((long) avg), recent.size(), seconds);
    }

    private static double seconds(long ms) {
        return Math.round(ms / 100.0) / 10.0;
    }

    private static long size(Path p) {
        try {
            return Files.size(p);
        } catch (IOException e) {
            return 0;
        }
    }
}
