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
import java.util.NoSuchElementException;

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

    /**
     * The tail of one log: its file name (no folder), the lines, and what to send next time ({@code known}); or why
     * there is none. unchanged: nothing new. append: the lines follow the ones already shown (continues: the first of
     * them ends the last line shown, which was not finished). Otherwise the lines replace what is shown.
     */
    public record Tail(String log, String server, String file, String known, boolean unchanged, boolean append, boolean continues,
                       List<String> lines, String missing) { }

    private final ConfigService config;

    public LogTail(ConfigService config) {
        this.config = config;
    }

    /**
     * The last lines of one log of an environment. With {@code known} (the value of the last answer: file, size and
     * change time), only what changed is read: nothing when the file is the same, only the bytes written since when
     * it grew, the whole tail when it was replaced (rotated) or shrank.
     */
    public Tail tail(String environment, Which which, int lines, String known) throws IOException {
        ObsConfig.Instance in = config.get().findInstance(environment);
        if (in == null) {
            throw new NoSuchElementException("No environment " + environment + ".");
        }
        AppServer server = AppServer.resolve(in, null);
        String log = which == Which.KERNEL ? "kernel" : "server";
        Path dir = folder(which == Which.KERNEL ? in.getLogDir() : in.getServer() == null ? null : in.getServer().getLogDir());
        if (dir == null) {
            return new Tail(log, server.label(), null, null, false, false, false, List.of(), which == Which.KERNEL
                    ? "The EBX log folder of this environment is not set or not found: set it in Configuration, Environments."
                    : "The application-server log folder of this environment is not set or not found: set it in Configuration, Environments.");
        }
        Path f = which == Which.KERNEL ? existing(dir.resolve("kernel.log")) : consoleLog(dir, server);
        if (f == null) {
            return new Tail(log, server.label(), null, null, false, false, false, List.of(), which == Which.KERNEL
                    ? "There is no kernel.log in the EBX log folder."
                    : "No " + server.label() + " console log in the application-server log folder (" + String.join(", ", names(server)) + ").");
        }
        long size = Files.size(f);
        long modified = Files.getLastModifiedTime(f).toMillis();
        String name = f.getFileName().toString();
        String now = name + "|" + size + "|" + modified;
        if (now.equals(known)) {
            return new Tail(log, server.label(), name, now, true, false, false, List.of(), null);
        }
        long before = shownSize(known, name);
        if (before > 0 && size > before && size - before <= MAX_BYTES) {
            Appended a = appended(f, before, size);
            return new Tail(log, server.label(), name, now, false, true, a.continues(), a.lines(), null);
        }
        return new Tail(log, server.label(), name, now, false, false, false, last(f, Math.max(1, Math.min(MAX_LINES, lines))), null);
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

    /** Lines written after the first {@code from} bytes; continues when the byte before them was not a line end. */
    record Appended(List<String> lines, boolean continues) { }

    static Appended appended(Path f, long from, long to) throws IOException {
        try (RandomAccessFile raf = new RandomAccessFile(f.toFile(), "r")) {
            raf.seek(from - 1);
            boolean continues = raf.read() != '\n';
            byte[] b = new byte[(int) (to - from)];
            raf.readFully(b);
            String[] all = new String(b, StandardCharsets.UTF_8).split("\r?\n", -1);
            int end = all.length > 0 && all[all.length - 1].isEmpty() ? all.length - 1 : all.length;
            int start = Math.max(0, end - MAX_LINES);
            List<String> out = new ArrayList<>(end - start);
            for (int i = start; i < end; i++) {
                out.add(all[i].length() > MAX_LINE ? all[i].substring(0, MAX_LINE) + "..." : all[i]);
            }
            return new Appended(out, continues && start == 0);
        }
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
            int read = (int) Math.min(len, MAX_BYTES);
            byte[] b = new byte[read];
            raf.seek(len - read);
            raf.readFully(b);
            String[] all = new String(b, StandardCharsets.UTF_8).split("\r?\n", -1);
            int end = all.length > 0 && all[all.length - 1].isEmpty() ? all.length - 1 : all.length;
            // the first line may be cut by the window: left out unless the whole file was read
            int start = Math.max(read < len ? 1 : 0, end - count);
            List<String> out = new ArrayList<>(Math.max(0, end - start));
            for (String l : Arrays.asList(all).subList(Math.min(start, end), end)) {
                out.add(l.length() > MAX_LINE ? l.substring(0, MAX_LINE) + "..." : l);
            }
            return out;
        }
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
