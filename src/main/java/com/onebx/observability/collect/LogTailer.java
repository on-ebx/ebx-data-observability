package com.onebx.observability.collect;

import com.onebx.observability.config.ObsConfig;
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
    static final Pattern GENERIC_LEVEL = Pattern.compile("\\b(WARN|WARNING|ERROR|FATAL|SEVERE)\\b");
    static final Pattern HEARTBEAT = Pattern.compile("Long heartbeat update of (\\d+) ms");
    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss,SSS");
    private static final Set<String> KEEP = Set.of("WARN", "WARNING", "ERROR", "FATAL", "SEVERE");
    private static final int MAX_BYTES_PER_CYCLE = 4 * 1024 * 1024;
    private static final int MAX_MESSAGE = 1500;

    public record Entry(Instant ts, String file, String category, String level, String thread, String message) { }

    public record Result(List<Entry> entries, Long maxHeartbeatMs, List<String> notes) { }

    private static final class State {
        final Map<String, Long> offsets = new ConcurrentHashMap<>();
        boolean initialized;
    }

    private final Map<String, State> states = new ConcurrentHashMap<>();

    public boolean enabled(ObsConfig.Instance in) {
        return "shared-folder".equalsIgnoreCase(in.getLogs()) && in.getLogDir() != null && Files.isDirectory(Path.of(in.getLogDir()));
    }

    public Result tail(ObsConfig.Instance in) {
        List<Entry> entries = new ArrayList<>();
        List<String> notes = new ArrayList<>();
        Long[] heartbeat = new Long[1];
        if (!enabled(in)) {
            return new Result(entries, null, notes);
        }
        ZoneId zone = in.getTimezone() != null ? ZoneId.of(in.getTimezone()) : ZoneId.systemDefault();
        State st = states.computeIfAbsent(in.getId(), k -> new State());
        Path dir = Path.of(in.getLogDir());
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir, "*.log")) {
            for (Path f : ds) {
                if (!Files.isRegularFile(f)) {
                    continue;
                }
                String name = f.getFileName().toString();
                long size = Files.size(f);
                Long off = st.offsets.get(name);
                if (off == null) {
                    off = st.initialized ? 0L : size;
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
                st.offsets.put(name, read(f, name, off, size, zone, entries, heartbeat));
            }
        } catch (IOException e) {
            notes.add("Cannot read log folder: " + e.getMessage());
        }
        st.initialized = true;
        return new Result(entries, heartbeat[0], notes);
    }

    private long read(Path f, String name, long off, long size, ZoneId zone, List<Entry> out, Long[] heartbeat) throws IOException {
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
        parse(text, name, zone, out, heartbeat);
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
