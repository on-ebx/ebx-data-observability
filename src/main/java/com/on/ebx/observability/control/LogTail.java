package com.on.ebx.observability.control;

import com.on.ebx.observability.collect.AppServer;
import com.on.ebx.observability.config.ConfigService;
import com.on.ebx.observability.config.ObsConfig;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The last lines of an environment's logs for the Control tab, to follow a start or restart: the application
 * server's console log (Tomcat catalina.out or the newest catalina / stdout log, JBoss server.log, Liberty
 * console.log or messages.log) and EBX's kernel.log. Only these files, only in the folders of the environment's
 * settings; read from the end, at most {@link #MAX_BYTES}, and not read again while the file has not changed.
 */
@Component
public class LogTail {

    /** Which log. */
    public enum Which { SERVER, KERNEL }

    /** The most lines one answer has, and the most bytes read from the end of the file for them. */
    static final int MAX_LINES = 1000;
    static final int MAX_BYTES = 2 * 1024 * 1024;
    private static final int MAX_LINE = 2000;
    /** How long the console log found in a folder is used before the folder is listed again (a new daily file). */
    static final long LOOKUP_MS = 15_000;
    /** The block read at a time when looking backwards for the start of the last lines. */
    private static final int BLOCK = 64 * 1024;

    /**
     * The tail of one log: its file name (no folder), the lines, and what to send next time ({@code known}); or why
     * there is none. unchanged: nothing new. append: the lines follow the ones already shown (continues: the first of
     * them ends the last line shown, which was not finished). Otherwise the lines replace what is shown.
     */
    public record Tail(String log, String server, String file, String known, boolean unchanged, boolean append, boolean continues,
                       List<String> lines, String missing) { }

    private final ConfigService config;
    /** Per log folder of the settings: the console log last found there, so a busy folder is not listed every 3 s. */
    private final Map<Path, Found> found = new ConcurrentHashMap<>();

    private record Found(Path file, AppServer server, long at) { }

    public LogTail(ConfigService config) {
        this.config = config;
    }

    /**
     * The last lines of one log of an environment. With {@code known} (the value of the last answer: file, size and
     * change time), only what changed is read: nothing when the file is the same, only the bytes written since when
     * it grew, the whole tail when it was replaced (rotated) or shrank.
     */
    public Tail tail(String environment, Which which, int lines, String known) throws IOException {
        Located at = locate(environment, which);
        AppServer server = at.server();
        String log = which == Which.KERNEL ? "kernel" : "server";
        if (at.missing() != null) {
            return new Tail(log, server.label(), null, null, false, false, false, List.of(), at.missing());
        }
        Path f = at.file();
        long size = Files.size(f);
        long modified = Files.getLastModifiedTime(f).toMillis();
        String name = f.getFileName().toString();
        String now = name + "|" + size + "|" + modified;
        if (now.equals(known)) {
            return new Tail(log, server.label(), name, now, true, false, false, List.of(), null);
        }
        long before = shownSize(known, name);
        if (before > 0 && size > before && size - before <= MAX_BYTES) {
            Appended a = appended(f, before, size, Math.max(1, Math.min(MAX_LINES, lines)));
            return new Tail(log, server.label(), name, now, false, true, a.continues(), a.lines(), null);
        }
        return new Tail(log, server.label(), name, now, false, false, false, last(f, Math.max(1, Math.min(MAX_LINES, lines))), null);
    }

    /** Where one log of an environment is: its file, or why there is none (missing). */
    record Located(AppServer server, Path file, String missing) { }

    /** The file of one log of an environment (kernel.log, or the console log of its application server). */
    Located locate(String environment, Which which) throws IOException {
        ObsConfig.Instance in = config.get().findInstance(environment);
        if (in == null) {
            throw new NoSuchElementException("No environment " + environment + ".");
        }
        AppServer server = AppServer.resolve(in, null);
        Path dir = folder(which == Which.KERNEL ? in.getLogDir() : in.getServer() == null ? null : in.getServer().getLogDir());
        if (dir == null) {
            return new Located(server, null, which == Which.KERNEL
                    ? "The EBX log folder of this environment is not set or not found: set it in Configuration, Environments."
                    : "The application-server log folder of this environment is not set or not found: set it in Configuration, Environments.");
        }
        Path f = which == Which.KERNEL ? existing(dir.resolve("kernel.log")) : recentConsoleLog(dir, server);
        if (f == null) {
            return new Located(server, null, which == Which.KERNEL
                    ? "There is no kernel.log in the EBX log folder."
                    : "No " + server.label() + " console log in the application-server log folder (" + String.join(", ", names(server)) + ").");
        }
        return new Located(server, f, null);
    }

    /** The size the screen has of this same file, or -1 (another file, or nothing yet). */
    static long shownSize(String known, String file) {
        if (known == null) {
            return -1;
        }
        String[] k = known.split("\\|");
        try {
            return k.length == 3 && k[0].equals(file) ? Long.parseLong(k[1]) : -1;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /**
     * Lines written after the first {@code from} bytes, the last {@code max} of them; continues when the byte before
     * them was not a line end.
     */
    record Appended(List<String> lines, boolean continues) { }

    static Appended appended(Path f, long from, long to, int max) throws IOException {
        try (RandomAccessFile raf = new RandomAccessFile(f.toFile(), "r")) {
            raf.seek(from - 1);
            boolean continues = raf.read() != '\n';
            byte[] b = new byte[(int) (to - from)];
            raf.readFully(b);
            String[] all = splitLines(new String(b, StandardCharsets.UTF_8));
            int end = all.length > 0 && all[all.length - 1].isEmpty() ? all.length - 1 : all.length;
            int start = Math.max(0, end - max);
            List<String> out = new ArrayList<>(end - start);
            for (int i = start; i < end; i++) {
                out.add(all[i].length() > MAX_LINE ? all[i].substring(0, MAX_LINE) + "..." : all[i]);
            }
            return new Appended(out, continues && start == 0);
        }
    }

    /**
     * The console log of a folder, listed again at most every {@link #LOOKUP_MS} (a Tomcat log folder can hold
     * thousands of daily files) or as soon as the file found last is gone.
     */
    private Path recentConsoleLog(Path dir, AppServer server) throws IOException {
        long now = System.currentTimeMillis();
        Found f = found.get(dir);
        if (f != null && f.server() == server && now - f.at() < LOOKUP_MS && f.file() != null && Files.isRegularFile(f.file())) {
            return f.file();
        }
        Path file = consoleLog(dir, server);
        found.put(dir, new Found(file, server, now));
        return file;
    }

    /** The text cut at its line ends (\n or \r\n), as split("\r?\n", -1) does, without a regular expression. */
    static String[] splitLines(String text) {
        List<String> out = new ArrayList<>();
        int start = 0;
        for (int i = text.indexOf('\n'); i >= 0; i = text.indexOf('\n', start)) {
            out.add(text.substring(start, i > start && text.charAt(i - 1) == '\r' ? i - 1 : i));
            start = i + 1;
        }
        out.add(text.substring(start));
        return out.toArray(String[]::new);
    }

    /** The console log names of each server, in the order they are looked for. */
    static List<String> names(AppServer server) {
        return switch (server) {
            case JBOSS -> List.of("server.log");
            case LIBERTY -> List.of("console.log", "messages.log");
            default -> List.of("catalina.out", "catalina.*.log", "*-stdout*.log", "stdout*.log");
        };
    }

    /** The newest file that matches the server's console log names, or null. */
    static Path consoleLog(Path dir, AppServer server) throws IOException {
        Path best = null;
        long newest = -1;
        for (String glob : names(server)) {
            try (DirectoryStream<Path> files = Files.newDirectoryStream(dir, glob)) {
                for (Path f : files) {
                    long m = Files.isRegularFile(f) ? Files.getLastModifiedTime(f).toMillis() : -1;
                    if (m > newest) {
                        newest = m;
                        best = f;
                    }
                }
            }
        }
        return best;
    }

    /** The last lines of a file, read backwards from its end (at most MAX_BYTES); long lines are cut. */
    static List<String> last(Path f, int count) throws IOException {
        try (RandomAccessFile raf = new RandomAccessFile(f.toFile(), "r")) {
            long len = raf.length();
            long from = startOfLast(raf, len, count);
            byte[] b = new byte[(int) (len - from)];
            raf.seek(from);
            raf.readFully(b);
            // the first line is cut when the window of MAX_BYTES starts inside it: then it is left out
            boolean cut = from > 0 && byteAt(raf, from - 1) != '\n';
            String[] all = splitLines(new String(b, StandardCharsets.UTF_8));
            int end = all.length > 0 && all[all.length - 1].isEmpty() ? all.length - 1 : all.length;
            int start = Math.max(cut ? 1 : 0, end - count);
            List<String> out = new ArrayList<>(Math.max(0, end - start));
            for (String l : Arrays.asList(all).subList(Math.min(start, end), end)) {
                out.add(l.length() > MAX_LINE ? l.substring(0, MAX_LINE) + "..." : l);
            }
            return out;
        }
    }

    /**
     * Where the last {@code count} lines of the file start: just after the line end before them, found by reading
     * backwards in blocks, so only those lines are read and decoded (not the whole {@link #MAX_BYTES} window). At most
     * MAX_BYTES from the end. A line end that ends the file ends the last line; it does not start a new one.
     */
    static long startOfLast(RandomAccessFile raf, long len, int count) throws IOException {
        long floor = Math.max(0, len - MAX_BYTES);
        byte[] buf = new byte[BLOCK];
        int seen = 0;
        long pos = len - 1;
        while (pos > floor) {
            int n = (int) Math.min(buf.length, pos - floor);
            raf.seek(pos - n);
            raf.readFully(buf, 0, n);
            for (int i = n - 1; i >= 0; i--) {
                if (buf[i] == '\n' && ++seen == count) {
                    return pos - n + i + 1;
                }
            }
            pos -= n;
        }
        return floor;
    }

    private static int byteAt(RandomAccessFile raf, long at) throws IOException {
        raf.seek(at);
        return raf.read();
    }

    private static Path existing(Path f) {
        return Files.isRegularFile(f) ? f : null;
    }

    private static Path folder(String dir) {
        if (dir == null || dir.isBlank()) {
            return null;
        }
        try {
            Path p = Path.of(dir.trim()).toAbsolutePath().normalize();
            return Files.isDirectory(p) ? p : null;
        } catch (RuntimeException e) {
            return null;
        }
    }
}
