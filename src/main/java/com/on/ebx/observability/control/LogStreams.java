package com.on.ebx.observability.control;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * The EBX logs of the Control tab pushed to the page as they are written (server-sent events), instead of the page
 * asking every 3 s. One small timer looks at every followed log once a second: a file-status look when nothing changed
 * (nothing is sent then, but a heartbeat every {@link #HEARTBEAT_MS}), the new lines only when it grew. At most
 * {@link #MAX} streams at once; a stream ends after {@link #TIMEOUT_MS} and the page opens a new one, so permissions
 * are checked again. When a stream cannot be opened, the page asks every 3 s as before.
 */
@Component
public class LogStreams implements DisposableBean {

    static final int MAX = 64;
    static final long TICK_MS = 1000;
    static final long HEARTBEAT_MS = 25_000;
    static final long TIMEOUT_MS = 30 * 60_000L;
    private static final Logger LOG = LoggerFactory.getLogger(LogStreams.class);

    /** Where the changes of one stream go (the SSE connection; a list in the tests). */
    interface Sink {
        void send(Map<String, LogTail.Tail> changed) throws IOException;

        void heartbeat() throws IOException;

        void close();
    }

    /** One followed environment: its logs, how many lines, and what the page already has of each. */
    final class Stream {
        private final String environment;
        private final List<LogTail.Which> which;
        private final int lines;
        private final Map<LogTail.Which, String> known = new EnumMap<>(LogTail.Which.class);
        private final Map<LogTail.Which, String> missingSent = new EnumMap<>(LogTail.Which.class);
        private final Sink sink;
        private long lastSent = System.currentTimeMillis();

        Stream(String environment, List<LogTail.Which> which, int lines, Map<LogTail.Which, String> known, Sink sink) {
            this.environment = environment;
            this.which = which;
            this.lines = lines;
            known.forEach((w, k) -> { if (k != null && !k.isBlank()) this.known.put(w, k); });
            this.sink = sink;
        }

        /** Sends what changed since the last look, or a heartbeat now and then. False: the stream is over. */
        boolean look() {
            try {
                Map<String, LogTail.Tail> changed = new LinkedHashMap<>();
                for (LogTail.Which w : which) {
                    LogTail.Tail t = logs.tail(environment, w, lines, known.get(w));
                    if (t.missing() != null) {
                        known.remove(w);
                        if (Objects.equals(missingSent.put(w, t.missing()), t.missing())) {
                            continue;
                        }
                    } else if (t.unchanged()) {
                        continue;
                    } else {
                        missingSent.remove(w);
                        known.put(w, t.known());
                    }
                    changed.put(t.log(), t);
                }
                long now = System.currentTimeMillis();
                if (!changed.isEmpty()) {
                    sink.send(changed);
                    lastSent = now;
                } else if (now - lastSent >= HEARTBEAT_MS) {
                    sink.heartbeat();
                    lastSent = now;
                }
                return true;
            } catch (IOException | RuntimeException e) {
                // the page went away, the environment was removed, or the file could not be read: the page opens a new one
                LOG.debug("Log stream of {} ended: {}", environment, e.toString());
                return false;
            }
        }
    }

    private final LogTail logs;
    private final Set<Stream> streams = ConcurrentHashMap.newKeySet();
    private final ScheduledExecutorService timer;

    public LogStreams(LogTail logs) {
        this.logs = logs;
        this.timer = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "obs-log-streams");
            t.setDaemon(true);
            return t;
        });
        timer.scheduleWithFixedDelay(this::tick, TICK_MS, TICK_MS, TimeUnit.MILLISECONDS);
    }

    /** Opens a stream for the page: the current tail at once, then the changes. */
    public SseEmitter open(String environment, List<LogTail.Which> which, int lines, Map<LogTail.Which, String> known) {
        SseEmitter emitter = new SseEmitter(TIMEOUT_MS);
        Stream s = add(environment, which, lines, known, new Sink() {
            @Override
            public void send(Map<String, LogTail.Tail> changed) throws IOException {
                emitter.send(SseEmitter.event().name("tail").data(changed, MediaType.APPLICATION_JSON));
            }

            @Override
            public void heartbeat() throws IOException {
                emitter.send(SseEmitter.event().comment("still here"));
            }

            @Override
            public void close() {
                try {
                    emitter.complete();
                } catch (RuntimeException e) {
                    // already closed by the page
                }
            }
        });
        emitter.onCompletion(() -> streams.remove(s));
        emitter.onTimeout(() -> streams.remove(s));
        emitter.onError(e -> streams.remove(s));
        timer.execute(() -> look(s));
        return emitter;
    }

    /** Adds a stream (also for the tests), or refuses when too many are open. */
    Stream add(String environment, List<LogTail.Which> which, int lines, Map<LogTail.Which, String> known, Sink sink) {
        if (streams.size() >= MAX) {
            throw new IllegalStateException("Too many people follow logs at once: this page asks for them every 3 seconds instead.");
        }
        Stream s = new Stream(environment, which, Math.max(1, Math.min(LogTail.MAX_LINES, lines)), known, sink);
        streams.add(s);
        return s;
    }

    /** How many streams are open. */
    public int count() {
        return streams.size();
    }

    /** One look at every stream (the timer, once a second). */
    void tick() {
        for (Stream s : streams) {
            look(s);
        }
    }

    private void look(Stream s) {
        if (streams.contains(s) && !s.look()) {
            streams.remove(s);
            s.sink.close();
        }
    }

    @Override
    public void destroy() {
        timer.shutdownNow();
        streams.forEach(s -> s.sink.close());
        streams.clear();
    }
}
