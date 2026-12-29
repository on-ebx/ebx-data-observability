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
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Follows the EBX log folder (ebxLog) and the application server's log folder, and returns new WARN / ERROR lines.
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
    /** JBoss EAP / WildFly server.log: 2026-11-12 09:38:38,710 WARN  [org.jboss.as.txn] (ServerService Thread Pool -- 74) message */
    static final Pattern JBOSS_LINE = Pattern.compile(
            "^(\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}[,.]\\d{3})\\s+(TRACE|DEBUG|INFO|WARN|WARNING|ERROR|FATAL|SEVERE)\\s+\\[([^\\]]*)]\\s+\\((.*?)\\)\\s(.*)$");
    /**
     * Liberty messages.log: [11/12/26, 9:38:38:710 EST] 00000025 com.ibm.ws.webcontainer.osgi.webapp.WebGroup  E SRVE0777E: message
     * (or an ISO date with com.ibm.ws.logging.isoDateFormat=true). Levels: A audit, I info, W warning, E error, F fatal,
     * O / R the application's System.out / System.err.
     */
    static final Pattern LIBERTY_LINE = Pattern.compile("^\\[([^\\]]+)]\\s+([0-9A-Fa-f]{8})\\s+(\\S*)\\s+([AIWEFORDZ])\\s(.*)$");
    /** Liberty messages.log in JSON (com.ibm.ws.logging.message.format=json): one object per line */
    static final Pattern JSON_FIELD = Pattern.compile("\"(loglevel|message|module|ibm_datetime|ibm_threadId)\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"");
    private static final DateTimeFormatter LIBERTY_TS = DateTimeFormatter.ofPattern("M/d/yy, H:mm:ss:SSS z", Locale.US);
    private static final DateTimeFormatter LIBERTY_ISO = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSZ");
    /** Access log, common pattern: 127.0.0.1 - - [06/Nov/2026:20:43:44 -0500] "GET /path HTTP/1.1" 401 64 [optional %D or %T] */
    static final Pattern ACCESS_LINE = Pattern.compile("\"[A-Z]+ [^\"]*\" (\\d{3}) (\\S+)(?: (\\d+(?:\\.\\d+)?))?");
    private static final DateTimeFormatter TOMCAT_TS = DateTimeFormatter.ofPattern("dd-MMM-yyyy HH:mm:ss.SSS", Locale.ENGLISH);
    static final Pattern GENERIC_LEVEL = Pattern.compile("\\b(WARN|WARNING|ERROR|FATAL|SEVERE)\\b");
    static final Pattern HEARTBEAT = Pattern.compile("Long heartbeat update of (\\d+) ms");
    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss,SSS");
    private static final Set<String> KEEP = Set.of("WARN", "WARNING", "ERROR", "FATAL", "SEVERE");
    private static final int MAX_BYTES_PER_CYCLE = 4 * 1024 * 1024;
    private static final int MAX_MESSAGE = 1500;

    public record Entry(Instant ts, String file, String category, String level, String thread, String message) { }

    public record Result(List<Entry> entries, Long maxHeartbeatMs, List<String> notes, Access access) { }

    /** Request statistics from the server's access log since the previous cycle. */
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

    /** Forgets an environment removed from the settings: its followed files ("id|ebx", "id|tomcat"...) and version. */
    public void forget(String instanceId) {
        String prefix = instanceId + "|";
        states.keySet().removeIf(k -> k.startsWith(prefix));
        versions.remove(instanceId);
    }

    /** Number of files followed in all folders (tests). */
    int followed() {
        return states.values().stream().mapToInt(s -> s.offsets.size()).sum();
    }

    /** EBX version read from the EBX log lines, or null when not seen yet. */
    public String ebxVersion(String instanceId) {
        return versions.get(instanceId);
    }

    public boolean enabled(ObsConfig.Instance in) {
        return "shared-folder".equalsIgnoreCase(in.getLogs()) && in.getLogDir() != null && Files.isDirectory(Path.of(in.getLogDir()));
    }

    /** True when the application server's log folder is set and found. */
    public boolean serverLogsEnabled(ObsConfig.Instance in) {
        return in.getServer() != null && in.getServer().getLogDir() != null && Files.isDirectory(Path.of(in.getServer().getLogDir()));
    }

    /** New WARN / ERROR lines of the EBX log folder (ebxLog). */
    public Result tail(ObsConfig.Instance in) {
        if (!enabled(in)) {
            return new Result(new ArrayList<>(), null, new ArrayList<>(), null);
        }
        return tailDir(in.getId() + "|ebx", Path.of(in.getLogDir()), zone(in), false,
                name -> name.endsWith(".log"), name -> false, name -> name, 1);
    }

    /**
     * New lines of the application server's log folder, and its access log for request statistics.
     * Tomcat: catalina / localhost / stderr logs (dated files included) and localhost_access_log.
     * JBoss: server.log and access_log.log. Liberty: messages.log and http_access.log.
     * Sources are named "tomcat:catalina.log", "jboss:server.log", "liberty:messages.log" (dates dropped) so
     * known-issue rules stay stable.
     */
    public Result tailServer(ObsConfig.Instance in, AppServer server) {
        if (!serverLogsEnabled(in)) {
            return new Result(new ArrayList<>(), null, new ArrayList<>(), null);
        }
        boolean access = in.getServer().isAccessLog();
        // a different server type (set or found later) starts a new follow, from the end of the files
        return tailDir(in.getId() + "|" + server.id(), Path.of(in.getServer().getLogDir()), zone(in), access,
                name -> server.follows(name, access), server::accessLog, server::source, server.accessTimeToMs(1));
    }

    private static ZoneId zone(ObsConfig.Instance in) {
        return in.getTimezone() != null ? ZoneId.of(in.getTimezone()) : ZoneId.systemDefault();
    }

    private Result tailDir(String key, Path dir, ZoneId zone, boolean withAccess, Predicate<String> include,
                           Predicate<String> isAccessLog, UnaryOperator<String> sourceName,
                           double accessMsPerUnit) {
        List<Entry> entries = new ArrayList<>();
        List<String> notes = new ArrayList<>();
        Long[] heartbeat = new Long[1];
        long[] acc = new long[4];
        double[] respSum = new double[1];
        State st = states.computeIfAbsent(key, k -> new State());
        String instanceId = key.contains("|") ? key.substring(0, key.indexOf('|')) : key;
        Set<String> listed = new HashSet<>();
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir)) {
            for (Path f : ds) {
                String name = f.getFileName().toString();
                if (!Files.isRegularFile(f) || !include.test(name)) {
                    continue;
                }
                listed.add(name);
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
                boolean isAccess = isAccessLog.test(name);
                st.offsets.put(name, read(instanceId, f, sourceName.apply(name), off, size, zone, entries, heartbeat, isAccess ? acc : null,
                        respSum, accessMsPerUnit));
            }
            // a rotated file gone from the folder: its place is not kept
            st.offsets.keySet().retainAll(listed);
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
                      long[] access, double[] respSum, double accessMsPerUnit) throws IOException {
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
        if (access == null && !name.contains(":")) {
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
            parseAccess(text, access, respSum, accessMsPerUnit);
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
            Matcher jb = JBOSS_LINE.matcher(line);
            if (jb.matches()) {
                if (pending != null) {
                    out.add(withMessage(pending, msg));
                    pending = null;
                }
                String level = normalize(jb.group(2));
                if (KEEP.contains(level)) {
                    pending = new Entry(ebxTime(jb.group(1), zone), file, jb.group(3), level, jb.group(4), null);
                    msg = new StringBuilder(jb.group(5).trim());
                }
                continue;
            }
            Matcher lb = LIBERTY_LINE.matcher(line);
            if (lb.matches()) {
                if (pending != null) {
                    out.add(withMessage(pending, msg));
                    pending = null;
                }
                String level = switch (lb.group(4)) {
                    case "W" -> "WARN";
                    case "E" -> "ERROR";
                    case "F" -> "FATAL";
                    default -> null;
                };
                if (level != null) {
                    String category = lb.group(3).isEmpty() ? file : lb.group(3);
                    pending = new Entry(libertyTime(lb.group(1), zone), file, category, level, lb.group(2), null);
                    msg = new StringBuilder(lb.group(5).trim());
                }
                continue;
            }
            if (line.startsWith("{") && line.contains("\"loglevel\"")) {
                if (pending != null) {
                    out.add(withMessage(pending, msg));
                    pending = null;
                }
                Entry e = libertyJson(line, file, zone);
                if (e != null) {
                    out.add(e);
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

    private static Instant ebxTime(String ts, ZoneId zone) {
        try {
            return LocalDateTime.parse(ts.replace('.', ','), TS).atZone(zone).toInstant();
        } catch (Exception e) {
            return Instant.now();
        }
    }

    /** "11/12/26, 9:38:38:710 EST" (US English format) or "2026-11-12T09:38:38.710-0500"; now when neither parses. */
    static Instant libertyTime(String ts, ZoneId zone) {
        String t = ts.trim();
        try {
            return ZonedDateTime.parse(t, LIBERTY_ISO).toInstant();
        } catch (Exception ignored) {
            // not ISO
        }
        try {
            return ZonedDateTime.parse(t, LIBERTY_TS).toInstant();
        } catch (Exception ignored) {
            // the zone name may be unknown: read the date and time in the environment's zone
        }
        try {
            int sp = t.lastIndexOf(' ');
            return LocalDateTime.parse(t.substring(0, sp), DateTimeFormatter.ofPattern("M/d/yy, H:mm:ss:SSS", Locale.US))
                    .atZone(zone).toInstant();
        } catch (Exception e) {
            return Instant.now();
        }
    }

    /** One Liberty JSON log line: kept when its loglevel is WARNING, ERROR or FATAL. */
    static Entry libertyJson(String line, String file, ZoneId zone) {
        Map<String, String> f = new HashMap<>();
        Matcher m = JSON_FIELD.matcher(line);
        while (m.find()) {
            f.putIfAbsent(m.group(1), m.group(2).replace("\\n", "\n").replace("\\t", "\t").replace("\\\"", "\"").replace("\\\\", "\\"));
        }
        String level = switch (f.getOrDefault("loglevel", "").toUpperCase(Locale.ROOT)) {
            case "WARNING", "WARN" -> "WARN";
            case "ERROR" -> "ERROR";
            case "FATAL", "SEVERE" -> "FATAL";
            default -> null;
        };
        if (level == null) {
            return null;
        }
        Instant ts = f.containsKey("ibm_datetime") ? libertyTime(f.get("ibm_datetime"), zone) : Instant.now();
        return new Entry(ts, file, f.getOrDefault("module", file), level, f.get("ibm_threadId"), trim(f.getOrDefault("message", line)));
    }

    /** acc: [requests, 5xx, 4xx, requests with a response time]; respSum: total response ms. */
    static void parseAccess(String text, long[] acc, double[] respSum) {
        parseAccess(text, acc, respSum, 1);
    }

    /** msPerUnit: what a whole-number response time (%D) is worth in ms (1 for Tomcat and JBoss, 0.001 for Liberty). */
    static void parseAccess(String text, long[] acc, double[] respSum, double msPerUnit) {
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
                respSum[0] += m.group(3).contains(".") ? v * 1000 : v * msPerUnit;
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
