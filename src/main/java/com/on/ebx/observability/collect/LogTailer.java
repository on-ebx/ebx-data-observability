package com.on.ebx.observability.collect;

import com.on.ebx.observability.config.ObsConfig;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Follows the EBX log folder (ebxLog) and returns new WARN / ERROR lines.
 * Starts at the end of existing files, so old history never floods alerts.
 */
@Component
public class LogTailer {

    /** 2026-11-06 12:28:16,439 EST ERROR  log.assistant 6.3.0-gp [thread] message */
    static final Pattern EBX_LINE = Pattern.compile(
            "^(\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}[,.]\\d{3})\\s+(\\S+)\\s+(TRACE|DEBUG|INFO|WARN|WARNING|ERROR|FATAL|SEVERE)\\s+(\\S+)\\s+(\\S+)\\s+\\[([^\\]]*)]\\s?(.*)$");
    /** Tomcat JULI: 06-Nov-2026 10:51:25.435 SEVERE [main] org.apache.catalina.core.StandardContext.startInternal message */
    static final Pattern TOMCAT_LINE = Pattern.compile(
            "^(\\d{2}-[A-Za-z]{3}-\\d{4} \\d{2}:\\d{2}:\\d{2}\\.\\d{3})\\s+(SEVERE|WARNING|INFO|CONFIG|FINE|FINER|FINEST)\\s+\\[([^\\]]*)]\\s+(\\S+)\\s?(.*)$");
    /** Access log, common pattern: 127.0.0.1 - - [06/Nov/2026:20:43:44 -0500] "GET /path HTTP/1.1" 401 64 [optional %D or %T] */
    static final Pattern ACCESS_LINE = Pattern.compile("\"[A-Z]+ [^\"]*\" (\\d{3}) (\\S+)(?: (\\d+(?:\\.\\d+)?))?");
    private static final DateTimeFormatter TOMCAT_TS = DateTimeFormatter.ofPattern("dd-MMM-yyyy HH:mm:ss.SSS", java.util.Locale.ENGLISH);
    static final Pattern GENERIC_LEVEL = Pattern.compile("\\b(WARN|WARNING|ERROR|FATAL|SEVERE)\\b");
    static final Pattern HEARTBEAT = Pattern.compile("Long heartbeat update of (\\d+) ms");
    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss,SSS");
    private static final Set<String> KEEP = Set.of("WARN", "WARNING", "ERROR", "FATAL", "SEVERE");
    private static final int MAX_BYTES_PER_CYCLE = 4 * 1024 * 1024;
    private static final int MAX_MESSAGE = 1500;

    public record Entry(Instant ts, String file, String category, String level, String thread, String message) { }

    public record Result(List<Entry> entries, Long maxHeartbeatMs, List<String> notes, Access access) { }

    /** Request statistics from Tomcat access logs since the previous cycle. */
    public record Access(long requests, long errors5xx, long errors4xx, Double avgResponseMs) { }

    private static final class State {
        final Map<String, Long> offsets = new ConcurrentHashMap<>();
        boolean initialized;
    }

    private final Map<String, State> states = new ConcurrentHashMap<>();
    /** instance id -> EBX version token seen in its log lines (for example 6.3.0-gp) */
    private final Map<String, String> versions = new ConcurrentHashMap<>();
    private static final Pattern VERSION = Pattern.compile(
            "^\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}[,.]\\d{3}\\s+\\S+\\s+[A-Z]+\\s+\\S+\\s+(\\d+\\.\\d+[\\w.\\-]*)\\s+\\[", Pattern.MULTILINE);

    /** EBX version read from the EBX log lines, or null when not seen yet. */
    public String ebxVersion(String instanceId) {
        return versions.get(instanceId);
    }

    public boolean enabled(ObsConfig.Instance in) {
        return "shared-folder".equalsIgnoreCase(in.getLogs()) && in.getLogDir() != null && Files.isDirectory(Path.of(in.getLogDir()));
    }

    public boolean tomcatEnabled(ObsConfig.Instance in) {
        return in.getTomcat() != null && in.getTomcat().getLogDir() != null && Files.isDirectory(Path.of(in.getTomcat().getLogDir()));
    }

    /** New WARN / ERROR lines of the EBX log folder (ebxLog). */
    public Result tail(ObsConfig.Instance in) {
        if (!enabled(in)) {
            return new Result(new ArrayList<>(), null, new ArrayList<>(), null);
        }
        return tailDir(in.getId() + "|ebx", Path.of(in.getLogDir()), zone(in), false,
                name -> name.endsWith(".log"), name -> name);
    }

    /**
     * New lines of the Tomcat log folder: catalina / localhost / stderr logs
     * (dated files included), and the access log for request statistics.
     * Sources are named "tomcat:catalina.log" (the date is dropped) so known-issue rules stay stable.
     */
    public Result tailTomcat(ObsConfig.Instance in) {
        if (!tomcatEnabled(in)) {
            return new Result(new ArrayList<>(), null, new ArrayList<>(), null);
        }
        boolean access = in.getTomcat().isAccessLog();
        return tailDir(in.getId() + "|tomcat", Path.of(in.getTomcat().getLogDir()), zone(in), access,
                name -> name.endsWith(".log") || name.endsWith(".out") || (access && name.startsWith("localhost_access_log") && name.endsWith(".txt")),
                name -> "tomcat:" + name.replaceAll("[._-]?\\d{4}-\\d{2}-\\d{2}", ""));
    }

    private static ZoneId zone(ObsConfig.Instance in) {
        return in.getTimezone() != null ? ZoneId.of(in.getTimezone()) : ZoneId.systemDefault();
    }

    private Result tailDir(String key, Path dir, ZoneId zone, boolean withAccess,
                           java.util.function.Predicate<String> include, java.util.function.UnaryOperator<String> sourceName) {
        List<Entry> entries = new ArrayList<>();
        List<String> notes = new ArrayList<>();
        Long[] heartbeat = new Long[1];
        long[] acc = new long[4];
        double[] respSum = new double[1];
        State st = states.computeIfAbsent(key, k -> new State());
        String instanceId = key.contains("|") ? key.substring(0, key.indexOf('|')) : key;
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir)) {
            for (Path f : ds) {
                String name = f.getFileName().toString();
                if (!Files.isRegularFile(f) || !include.test(name)) {
                    continue;
                }
                long size = Files.size(f);
                Long off = st.offsets.get(name);
                if (off == null) {
                    off = st.initialized ? 0L : size;
                    if (!st.initialized && key.endsWith("|ebx") && name.equals("kernel.log")) {
                        sniffVersion(key.substring(0, key.length() - 4), f, size);
                    }
                }
                if (size < off) {
                    off = 0L;
                }
                if (size == off) {
                    st.offsets.put(name, off);
                    continue;
                }
                if (size - off > MAX_BYTES_PER_CYCLE) {
                    notes.add(name + " grew by " + ((size - off) / 1024) + " KB in one cycle; skipped to the end");
                    st.offsets.put(name, size);
                    continue;
                }
                boolean isAccess = name.startsWith("localhost_access_log");
                st.offsets.put(name, read(instanceId, f, sourceName.apply(name), off, size, zone, entries, heartbeat, isAccess ? acc : null, respSum));
            }
        } catch (IOException e) {
            notes.add("Cannot read log folder " + dir + ": " + e.getMessage());
        }
        st.initialized = true;
        Access access = null;
        if (withAccess) {
            access = new Access(acc[0], acc[1], acc[2], acc[3] > 0 ? respSum[0] / acc[3] : null);
        }
        return new Result(entries, heartbeat[0], notes, access);
    }

    private void sniffVersion(String instanceId, Path f, long size) {
        long from = Math.max(0, size - 65_536);
        byte[] buf = new byte[(int) (size - from)];
        try (RandomAccessFile raf = new RandomAccessFile(f.toFile(), "r")) {
            raf.seek(from);
            raf.readFully(buf);
            Matcher m = VERSION.matcher(new String(buf, StandardCharsets.UTF_8));
            String last = null;
            while (m.find()) {
                last = m.group(1);
            }
            if (last != null) {
                versions.put(instanceId, last);
            }
        } catch (IOException ignored) {
            // version stays unknown until a new log line arrives
        }
    }

    private long read(String instanceId, Path f, String name, long off, long size, ZoneId zone, List<Entry> out, Long[] heartbeat,
                      long[] access, double[] respSum) throws IOException {
        byte[] buf = new byte[(int) (size - off)];
        try (RandomAccessFile raf = new RandomAccessFile(f.toFile(), "r")) {
            raf.seek(off);
            raf.readFully(buf);
        }
        int lastNl = -1;
        for (int i = buf.length - 1; i >= 0; i--) {
            if (buf[i] == '\n') {
                lastNl = i;
                break;
            }
        }
        if (lastNl < 0) {
            return off;
        }
        String text = new String(buf, 0, lastNl + 1, StandardCharsets.UTF_8);
        if (access == null && !name.startsWith("tomcat:")) {
            Matcher vm = VERSION.matcher(text);
            String last = null;
            while (vm.find()) {
                last = vm.group(1);
            }
            if (last != null) {
                versions.put(instanceId, last);
            }
        }
        if (access != null) {
            parseAccess(text, access, respSum);
        } else {
            parse(text, name, zone, out, heartbeat);
        }
        return off + lastNl + 1;
    }

    static void parse(String text, String file, ZoneId zone, List<Entry> out, Long[] heartbeat) {
        Entry pending = null;
        StringBuilder msg = null;
        for (String line : text.split("\\r?\\n")) {
            if (line.isEmpty()) {
                continue;
            }
            Matcher hb = HEARTBEAT.matcher(line);
            if (hb.find()) {
                long v = Long.parseLong(hb.group(1));
                if (heartbeat[0] == null || v > heartbeat[0]) {
                    heartbeat[0] = v;
                }
            }
            Matcher tm = TOMCAT_LINE.matcher(line);
            if (tm.matches()) {
                if (pending != null) {
                    out.add(withMessage(pending, msg));
                    pending = null;
                }
                String jul = tm.group(2);
                String level = "SEVERE".equals(jul) ? "ERROR" : "WARNING".equals(jul) ? "WARN" : null;
                if (level != null) {
                    Instant ts;
                    try {
                        ts = LocalDateTime.parse(tm.group(1), TOMCAT_TS).atZone(zone).toInstant();
                    } catch (Exception e) {
                        ts = Instant.now();
                    }
                    pending = new Entry(ts, file, tm.group(4), level, tm.group(3), null);
                    msg = new StringBuilder(tm.group(5).trim());
                }
                continue;
            }
            Matcher m = EBX_LINE.matcher(line);
            if (m.matches()) {
                if (pending != null) {
                    out.add(withMessage(pending, msg));
                    pending = null;
                }
                String level = m.group(3);
                if (KEEP.contains(level)) {
                    Instant ts;
                    try {
                        ts = LocalDateTime.parse(m.group(1).replace('.', ','), TS).atZone(zone).toInstant();
                    } catch (Exception e) {
                        ts = Instant.now();
                    }
                    pending = new Entry(ts, file, m.group(4), normalize(level), m.group(6), null);
                    msg = new StringBuilder(m.group(7).trim());
                }
                continue;
            }
            if (pending != null) {
                if (msg.length() < MAX_MESSAGE) {
                    msg.append('\n').append(line.strip());
                }
                continue;
            }
            Matcher g = GENERIC_LEVEL.matcher(line);
            if (g.find() && !line.startsWith("\t") && !line.startsWith(" ")) {
                out.add(new Entry(Instant.now(), file, file, normalize(g.group(1)), null, trim(line)));
            }
        }
        if (pending != null) {
            out.add(withMessage(pending, msg));
        }
    }

    /** acc: [requests, 5xx, 4xx, requests with a response time]; respSum: total response ms. */
    static void parseAccess(String text, long[] acc, double[] respSum) {
        for (String line : text.split("\\r?\\n")) {
            Matcher m = ACCESS_LINE.matcher(line);
            if (!m.find()) {
                continue;
            }
            acc[0]++;
            int status = Integer.parseInt(m.group(1));
            if (status >= 500) {
                acc[1]++;
            } else if (status >= 400) {
                acc[2]++;
            }
            if (m.group(3) != null) {
                double v = Double.parseDouble(m.group(3));
                // %T is seconds with a decimal point; %D is milliseconds (Tomcat 10+) or microseconds (older)
                respSum[0] += m.group(3).contains(".") ? v * 1000 : v;
                acc[3]++;
            }
        }
    }

    private static Entry withMessage(Entry e, StringBuilder msg) {
        return new Entry(e.ts(), e.file(), e.category(), e.level(), e.thread(), trim(msg.toString()));
    }

    private static String normalize(String level) {
        return switch (level) {
            case "WARNING" -> "WARN";
            case "SEVERE", "FATAL" -> "FATAL";
            default -> level;
        };
    }

    private static String trim(String s) {
        return s.length() > MAX_MESSAGE ? s.substring(0, MAX_MESSAGE) + "..." : s;
    }
}
