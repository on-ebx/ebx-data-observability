package com.on.ebx.observability.control;

import org.springframework.stereotype.Component;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Semaphore;

/**
 * Search in the older lines of a log (the Control tab's "Search the whole file"): the lines of the current file that
 * contain the words, case-insensitive, the newest {@code max} of them. At most the last {@link #MAX_BYTES} of the file
 * are read, once, from the disk (not kept); at most {@link #AT_ONCE} searches run at a time, so people searching cannot
 * slow the service down.
 */
@Component
public class LogSearch {

    /** The most bytes read from the end of a file for one search. */
    static final long MAX_BYTES = 32L * 1024 * 1024;
    /** The most matching lines one answer has. */
    static final int MAX_FOUND = 500;
    static final int AT_ONCE = 2;
    private static final int MAX_LINE = 2000;

    /**
     * What a search found: the file name (no folder), the matching lines in file order (the newest), how many lines
     * matched in all, whether the whole file was read, or why there is no file (missing).
     */
    public record Found(String log, String file, List<String> lines, int total, boolean wholeFile, String missing) { }

    private final LogTail logs;
    private final Semaphore running = new Semaphore(AT_ONCE);

    public LogSearch(LogTail logs) {
        this.logs = logs;
    }

    public Found search(String environment, LogTail.Which which, String words, int max) throws IOException {
        String q = words == null ? "" : words.trim();
        if (q.length() < 2 || q.length() > 200) {
            throw new IllegalArgumentException("Search for 2 to 200 characters.");
        }
        int keep = Math.max(1, Math.min(MAX_FOUND, max));
        String log = which == LogTail.Which.KERNEL ? "kernel" : "server";
        LogTail.Located at = logs.locate(environment, which);
        if (at.missing() != null) {
            return new Found(log, null, List.of(), 0, false, at.missing());
        }
        if (!running.tryAcquire()) {
            throw new IllegalStateException("Other searches are running: try again in a moment.");
        }
        try {
            Scan s = scan(at.file(), q.toLowerCase(Locale.ROOT), keep);
            return new Found(log, at.file().getFileName().toString(), s.lines(), s.total(), s.wholeFile(), null);
        } finally {
            running.release();
        }
    }

    record Scan(List<String> lines, int total, boolean wholeFile) { }

    /** Reads the last MAX_BYTES of the file forwards, line by line, keeping the newest {@code keep} matching lines. */
    static Scan scan(Path f, String lowerQ, int keep) throws IOException {
        try (FileChannel ch = FileChannel.open(f, StandardOpenOption.READ)) {
            long len = ch.size();
            long from = Math.max(0, len - MAX_BYTES);
            ch.position(from);
            BufferedReader in = new BufferedReader(new InputStreamReader(Channels.newInputStream(ch), StandardCharsets.UTF_8), 64 * 1024);
            if (from > 0) {
                in.readLine();   // the first line is cut by the window
            }
            ArrayDeque<String> found = new ArrayDeque<>(keep);
            int total = 0;
            for (String line = in.readLine(); line != null; line = in.readLine()) {
                if (line.toLowerCase(Locale.ROOT).contains(lowerQ)) {
                    total++;
                    if (found.size() == keep) {
                        found.removeFirst();
                    }
                    found.addLast(line.length() > MAX_LINE ? line.substring(0, MAX_LINE) + "..." : line);
                }
            }
            return new Scan(List.copyOf(found), total, from == 0);
        }
    }
}
