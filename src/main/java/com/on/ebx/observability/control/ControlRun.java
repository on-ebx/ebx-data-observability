package com.on.ebx.observability.control;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.UUID;

/**
 * One run of an action: who started it and why, what it printed, how it ended. Kept in memory (the last runs) and
 * recorded in Events and the audit trail. Thread-safe: the runner writes, the screens read.
 */
public final class ControlRun {

    /** RUNNING: the action runs; WAITING: done, waiting for EBX to answer again; then DONE, FAILED or TIMED_OUT. */
    public enum State { RUNNING, WAITING, DONE, FAILED, TIMED_OUT }

    /** Lines of output kept per run (the last ones), and the longest line. */
    static final int MAX_LINES = 200;
    static final int MAX_LINE = 500;

    private final String id = UUID.randomUUID().toString().substring(0, 8);
    private final String action;
    private final String label;
    private final String environment;
    private final String kind;
    private final String by;
    private final String reason;
    private final Instant started = Instant.now();
    private final Deque<String> output = new ArrayDeque<>();
    /** Lines written since the start, kept or not: the screen asks for the ones after the last it has. */
    private long written;
    private volatile State state = State.RUNNING;
    private volatile Instant ended;
    private volatile String message;
    private volatile String link;

    ControlRun(String action, String label, String environment, String kind, String by, String reason) {
        this.action = action;
        this.label = label;
        this.environment = environment;
        this.kind = kind;
        this.by = by;
        this.reason = reason;
    }

    public String id() { return id; }
    public String environment() { return environment; }
    public String kind() { return kind; }
    public String by() { return by; }
    public String reason() { return reason; }
    public String label() { return label; }
    public State state() { return state; }
    public String message() { return message; }

    /** Still running or waiting for EBX. */
    public boolean active() {
        return state == State.RUNNING || state == State.WAITING;
    }

    /** One line of what the action printed or did (long lines cut, the oldest lines dropped). */
    public synchronized void log(String line) {
        String l = line == null ? "" : line.length() > MAX_LINE ? line.substring(0, MAX_LINE) + "..." : line;
        output.addLast(l);
        written++;
        while (output.size() > MAX_LINES) {
            output.removeFirst();
        }
    }

    /** The address of the pipeline run, shown as a link. */
    void link(String url) {
        this.link = url;
    }

    void waiting(String why) {
        state = State.WAITING;
        message = why;
    }

    void end(State s, String why) {
        message = why;
        ended = Instant.now();
        state = s;
    }

    /** How long it ran, so far or in all. */
    Duration took() {
        return Duration.between(started, ended == null ? Instant.now() : ended);
    }

    /** What the screens get: no secret is ever in a run (the runners never log tokens or keys). */
    public record View(String id, String action, String label, String environment, String kind, String by, String reason,
                       Instant started, Instant ended, long seconds, String state, String message, String link, List<String> output,
                       long total) { }

    /** What the terminal of the screen needs after the lines it has: the new lines, and the state. */
    public record Output(String id, long total, List<String> lines, boolean gap, String state, String message, String link, long seconds) { }

    /** The lines after the first {@code since} written (those still kept; gap when some were dropped in between). */
    public synchronized Output output(long since) {
        long first = written - output.size();
        long from = Math.max(since, first);
        List<String> lines = output.stream().skip(Math.max(0, from - first)).toList();
        return new Output(id, written, lines, since < first, state.name(), message, link, took().toSeconds());
    }

    /** The run without its output (the list of runs; the terminal asks for the output itself). */
    public synchronized View summary() {
        return new View(id, action, label, environment, kind, by, reason, started, ended, took().toSeconds(), state.name(), message, link,
                List.of(), written);
    }

    public synchronized View view() {
        return new View(id, action, label, environment, kind, by, reason, started, ended, took().toSeconds(), state.name(), message, link,
                List.copyOf(output), written);
    }
}
