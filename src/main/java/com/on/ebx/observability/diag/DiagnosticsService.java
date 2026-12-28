package com.on.ebx.observability.diag;

import com.on.ebx.observability.collect.JmxProbe;
import com.on.ebx.observability.collect.ThreadAnalysis;
import com.on.ebx.observability.config.ConfigService;
import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.store.ObsStore;
import jdk.management.jfr.FlightRecorderMXBean;
import jdk.management.jfr.RecordingInfo;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import javax.management.JMX;
import javax.management.MBeanServerConnection;
import javax.management.ObjectName;
import javax.management.openmbean.CompositeData;
import java.io.IOException;
import java.io.OutputStream;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.lang.management.ThreadMXBean;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.IntConsumer;

/**
 * Admin diagnostics on an environment's EBX JVM, over the JMX connection the service already has
 * (local attach or JMX port): thread dump, class histogram, garbage collection, and Java Flight Recorder
 * recordings streamed back over JMX (so they can be downloaded from a remote EBX too).
 *
 * <p>Everything uses the JVM's own diagnostic operations (DiagnosticCommand, Memory, FlightRecorder MBeans):
 * nothing is installed in EBX. One action at a time per environment; every action is an event.
 */
@Component
public class DiagnosticsService {

    private static final Logger LOG = LoggerFactory.getLogger(DiagnosticsService.class);
    private static final String DCMD = "com.sun.management:type=DiagnosticCommand";
    private static final String JFR = "jdk.management.jfr:type=FlightRecorder";
    static final int MIN_JFR_SECONDS = 30;
    static final int MAX_JFR_SECONDS = 30 * 60;
    /** A finished recording waits this long for its download, then it is closed on the EBX JVM. */
    static final long KEEP_FINISHED_MS = 60 * 60 * 1000L;
    /** Text answers above this size are cut (a class histogram of a huge heap). */
    static final int MAX_TEXT = 20 * 1024 * 1024;

    /** A recording running (or finished) on an environment's JVM. */
    record Recording(long id, String name, Instant startedAt, int seconds, String by) {
        Instant endsAt() { return startedAt.plusSeconds(seconds); }
    }

    private final ConfigService config;
    private final JmxProbe jmx;
    private final ObsStore store;
    private final Map<String, ReentrantLock> locks = new ConcurrentHashMap<>();
    private final Map<String, Recording> recordings = new ConcurrentHashMap<>();

    public DiagnosticsService(ConfigService config, JmxProbe jmx, ObsStore store) {
        this.config = config;
        this.jmx = jmx;
        this.store = store;
    }

    // ---------------------------------------------------------------- thread dump and class histogram
    /** The same text as jstack -l: every thread, its state, stack and locks. */
    public String threadDump(String instanceId, String by) {
        return exclusive(instanceId, "thread dump", by, (in, c) -> {
            String text = header(in, "Thread dump") + cap(dumpText(c));
            return new Done<>(text, "thread dump taken (" + lines(text) + " lines)");
        });
    }

    /**
     * Several thread dumps a while apart (support asks for three, 20 seconds apart): a thread on the same frames in
     * every dump is stuck. done is told after each dump (1, 2, 3), for the progress on the screen.
     */
    public List<String> threadDumps(String instanceId, String by, int count, Duration gap, IntConsumer done) {
        return exclusive(instanceId, "thread dumps", by, (in, c) -> {
            List<String> out = new ArrayList<>();
            for (int n = 1; n <= count; n++) {
                if (n > 1) {
                    Thread.sleep(gap.toMillis());
                }
                out.add(header(in, "Thread dump " + n + " of " + count) + cap(dumpText(c)));
                done.accept(n);
            }
            return new Done<>(out, count + " thread dumps taken, " + gap.toSeconds() + " s apart");
        });
    }

    private static String dumpText(MBeanServerConnection c) throws IOException {
        try {
            return (String) c.invoke(new ObjectName(DCMD), "threadPrint", new Object[] {new String[] {"-l"}},
                    new String[] {String[].class.getName()});
        } catch (Exception noDcmd) {
            return threadDumpFallback(c);   // a JVM without the diagnostic command MBean
        }
    }

    /** Classes by instances and bytes. The JVM runs a full garbage collection first (counts live objects only). */
    public String classHistogram(String instanceId, String by) {
        return exclusive(instanceId, "class histogram", by, (in, c) -> {
            String text = (String) c.invoke(new ObjectName(DCMD), "gcClassHistogram", new Object[] {new String[0]},
                    new String[] {String[].class.getName()});
            text = header(in, "Class histogram (live objects, after a full garbage collection)") + cap(text);
            return new Done<>(text, "class histogram taken (" + lines(text) + " lines)");
        });
    }

    // ---------------------------------------------------------------- stuck-thread analysis
    /** Three looks at the threads five seconds apart: what did not move, the busiest threads and the crowded locks. */
    public ThreadAnalysis.Result analyseThreads(String instanceId, String by) {
        return analyseThreads(instanceId, by, ThreadAnalysis.LOOKS, ThreadAnalysis.GAP);
    }

    ThreadAnalysis.Result analyseThreads(String instanceId, String by, int looks, Duration gap) {
        return exclusive(instanceId, "thread analysis", by, (in, c) -> {
            ThreadAnalysis.Result r = ThreadAnalysis.run(c, looks, gap);
            return new Done<>(r, "thread analysis: " + r.unchanged().size() + " threads did not move in " + r.seconds() + " s, "
                    + r.locks().size() + " crowded locks");
        });
    }

    // ---------------------------------------------------------------- garbage collection
    /** Asks the JVM for a full garbage collection and says how much heap it freed. */
    public Map<String, Object> gc(String instanceId, String by) {
        return exclusive(instanceId, "garbage collection", by, (in, c) -> {
            ObjectName mem = new ObjectName("java.lang:type=Memory");
            long before = used(c, mem);
            long t0 = System.nanoTime();
            c.invoke(mem, "gc", null, null);
            long ms = (System.nanoTime() - t0) / 1_000_000;
            long after = used(c, mem);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("beforeMb", before / 1024 / 1024);
            out.put("afterMb", after / 1024 / 1024);
            out.put("freedMb", Math.max(0, before - after) / 1024 / 1024);
            out.put("tookMs", ms);
            return new Done<>(out, "garbage collection: heap " + mb(before) + " -> " + mb(after) + " in " + ms + " ms");
        });
    }

    private static long used(MBeanServerConnection c, ObjectName mem) throws Exception {
        return ((Number) ((CompositeData) c.getAttribute(mem, "HeapMemoryUsage")).get("used")).longValue();
    }

    // ---------------------------------------------------------------- Java Flight Recorder
    /** Starts a recording with the JVM's "default" settings (low overhead) for the given time. */
    public Map<String, Object> startRecording(String instanceId, int seconds, String by) {
        int secs = Math.max(MIN_JFR_SECONDS, Math.min(MAX_JFR_SECONDS, seconds));
        return exclusive(instanceId, "flight recording", by, (in, c) -> {
            Recording old = recordings.get(in.getId());
            FlightRecorderMXBean fr = flightRecorder(c);
            if (old != null) {
                if (Instant.now().isBefore(old.endsAt())) {
                    throw new IllegalStateException("A recording is already running for " + in.displayName() + " (started by " + old.by() + ").");
                }
                closeQuietly(fr, old);   // a finished one that was not downloaded: replaced
                recordings.remove(in.getId());
            }
            long id = fr.newRecording();
            String name = "ebx-observability-" + in.getId() + "-" + System.currentTimeMillis();
            fr.setPredefinedConfiguration(id, "default");
            fr.setRecordingOptions(id, Map.of("name", name, "duration", secs + " s", "disk", "true"));
            fr.startRecording(id);
            Recording r = new Recording(id, name, Instant.now(), secs, by);
            recordings.put(in.getId(), r);
            return new Done<>(status(in, fr, r), "flight recording started for " + secs + " s");
        });
    }

    /** none, running (with the seconds left) or ready (to download). */
    public Map<String, Object> recordingStatus(String instanceId) {
        ObsConfig.Instance in = instance(instanceId);
        Recording r = recordings.get(in.getId());
        if (r == null) {
            return Map.of("state", "none");
        }
        try {
            FlightRecorderMXBean fr = flightRecorder(jmx.mbeanServer(in));
            if (Instant.now().isAfter(r.endsAt().plusMillis(KEEP_FINISHED_MS))) {
                closeQuietly(fr, r);
                recordings.remove(in.getId());
                return Map.of("state", "none");
            }
            return status(in, fr, r);
        } catch (Exception e) {
            return Map.of("state", "unknown", "error", message(e));
        }
    }

    private static Map<String, Object> status(ObsConfig.Instance in, FlightRecorderMXBean fr, Recording r) {
        String state = "unknown";
        long size = 0;
        for (RecordingInfo info : fr.getRecordings()) {
            if (info.getId() == r.id()) {
                state = info.getState();
                size = info.getSize();
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        boolean ready = "STOPPED".equalsIgnoreCase(state);
        out.put("state", ready ? "ready" : "unknown".equals(state) ? "gone" : "running");
        out.put("seconds", r.seconds());
        out.put("startedAt", r.startedAt());
        out.put("endsAt", r.endsAt());
        out.put("secondsLeft", Math.max(0, r.endsAt().getEpochSecond() - Instant.now().getEpochSecond()));
        out.put("by", r.by());
        out.put("sizeBytes", size);
        out.put("file", fileName(in, r));
        return out;
    }

    /** Streams the finished recording (.jfr) from the EBX JVM to {@code out}, then closes it there. */
    public void downloadRecording(String instanceId, OutputStream out, String by) throws IOException {
        ObsConfig.Instance in = instance(instanceId);
        Recording r = recordings.get(in.getId());
        if (r == null) {
            throw new IllegalArgumentException("No recording to download for " + in.displayName() + ".");
        }
        ReentrantLock lock = locks.computeIfAbsent(in.getId(), k -> new ReentrantLock());
        if (!lock.tryLock()) {
            throw new IllegalStateException("Another diagnostic action is running for " + in.displayName() + "; try again in a moment.");
        }
        long bytes = 0;
        try {
            FlightRecorderMXBean fr = flightRecorder(jmx.mbeanServer(in));
            Map<String, Object> st = status(in, fr, r);
            if (!"ready".equals(st.get("state"))) {
                throw new IllegalStateException("The recording is still running: " + st.get("secondsLeft") + " s left.");
            }
            long stream = fr.openStream(r.id(), Map.of("blockSize", "1048576"));
            try {
                byte[] block;
                while ((block = fr.readStream(stream)) != null) {
                    out.write(block);
                    bytes += block.length;
                }
                out.flush();
            } finally {
                fr.closeStream(stream);
            }
            closeQuietly(fr, r);
            recordings.remove(in.getId());
            event(in, "flight recording downloaded by " + by + " (" + mb(bytes) + ")", "INFO");
        } catch (IOException e) {
            throw e;
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("Could not read the recording: " + message(e), e);
        } finally {
            lock.unlock();
        }
    }

    /** Stops and discards a recording. */
    public void cancelRecording(String instanceId, String by) {
        ObsConfig.Instance in = instance(instanceId);
        Recording r = recordings.remove(in.getId());
        if (r == null) {
            return;
        }
        try {
            closeQuietly(flightRecorder(jmx.mbeanServer(in)), r);
        } catch (Exception e) {
            LOG.debug("closing recording on {}: {}", in.getId(), e.getMessage());
        }
        event(in, "flight recording discarded by " + by, "INFO");
    }

    public static String fileName(ObsConfig.Instance in, Recording r) {
        return in.getId() + "-" + r.startedAt().toString().replace(':', '-').replaceAll("\\.\\d+Z$", "Z") + ".jfr";
    }

    private static FlightRecorderMXBean flightRecorder(MBeanServerConnection c) throws Exception {
        ObjectName n = new ObjectName(JFR);
        if (!c.isRegistered(n)) {
            throw new IllegalStateException("This EBX JVM has no Flight Recorder over JMX: it needs Java 11 or later, or Java 8 update 262 or later (OpenJDK builds). Thread dumps, class histograms and garbage collection still work.");
        }
        return JMX.newMXBeanProxy(c, n, FlightRecorderMXBean.class);
    }

    private static void closeQuietly(FlightRecorderMXBean fr, Recording r) {
        try {
            fr.closeRecording(r.id());
        } catch (Exception ignored) {
            // already gone (EBX restarted)
        }
    }

    // ---------------------------------------------------------------- shared
    private interface Action<T> {
        Done<T> run(ObsConfig.Instance in, MBeanServerConnection c) throws Exception;
    }

    private record Done<T>(T result, String summary) { }

    /** Runs one action on one environment at a time, and records it as an event. */
    private <T> T exclusive(String instanceId, String what, String by, Action<T> action) {
        ObsConfig.Instance in = instance(instanceId);
        ReentrantLock lock = locks.computeIfAbsent(in.getId(), k -> new ReentrantLock());
        if (!lock.tryLock()) {
            throw new IllegalStateException("Another diagnostic action is running for " + in.displayName() + "; try again in a moment.");
        }
        try {
            Done<T> d = action.run(in, jmx.mbeanServer(in));
            event(in, d.summary() + " by " + by, "INFO");
            LOG.info("Diagnostics on {}: {} by {}", in.getId(), d.summary(), by);
            return d.result();
        } catch (IllegalStateException | IllegalArgumentException e) {
            throw e;
        } catch (InterruptedException e) {
            // cancelled from the screen (thread dumps, support bundle): not a failure
            Thread.currentThread().interrupt();
            event(in, what + " cancelled (started by " + by + ")", "INFO");
            throw new CancellationException(what + " cancelled.");
        } catch (Exception e) {
            String m = what + " failed: " + message(e);
            event(in, m + " (asked by " + by + ")", "WARN");
            throw new IllegalStateException(m, e);
        } finally {
            lock.unlock();
        }
    }

    /** Refuses at once an unknown environment, or one without JMX, before a background action is queued for it. */
    public String checkReady(String instanceId) {
        ObsConfig.Instance in = instance(instanceId);
        if (!jmx.enabled(in)) {
            throw new IllegalStateException("Memory and threads monitoring (JMX) is off for " + in.displayName() + ": turn it on in its environment settings first.");
        }
        return in.getId();
    }

    private ObsConfig.Instance instance(String id) {
        ObsConfig.Instance in = id == null ? null : config.get().findInstance(id);
        if (in == null) {
            throw new IllegalArgumentException("Unknown environment '" + id + "'.");
        }
        return in;
    }

    private void event(ObsConfig.Instance in, String text, String level) {
        store.event(in.getId(), "diagnostics", "diagnostics", level, text, null, Instant.now());
    }

    private String header(ObsConfig.Instance in, String what) {
        return what + " of " + in.displayName() + " (" + in.getBaseUrl() + "), " + Instant.now() + ", taken by " + config.get().appName() + "\n\n";
    }

    private static String cap(String text) {
        if (text == null) {
            return "";
        }
        return text.length() > MAX_TEXT ? text.substring(0, MAX_TEXT) + "\n... (cut at " + (MAX_TEXT / 1024 / 1024) + " MB)\n" : text;
    }

    private static long lines(String text) {
        return text.chars().filter(ch -> ch == '\n').count();
    }

    private static String mb(long bytes) {
        return bytes >= 1024 * 1024 ? (bytes / 1024 / 1024) + " MB" : (bytes / 1024) + " KB";
    }

    private static String message(Throwable e) {
        Throwable t = e;
        while (t.getCause() != null && t.getCause() != t) {
            t = t.getCause();
        }
        return t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
    }

    /** Without the diagnostic command MBean: ThreadMXBean, formatted like jstack (full stacks, locks). */
    static String threadDumpFallback(MBeanServerConnection c) throws IOException {
        ThreadMXBean t = ManagementFactory.newPlatformMXBeanProxy(c, ManagementFactory.THREAD_MXBEAN_NAME, ThreadMXBean.class);
        StringBuilder sb = new StringBuilder();
        for (ThreadInfo i : t.dumpAllThreads(t.isObjectMonitorUsageSupported(), t.isSynchronizerUsageSupported())) {
            if (i == null) {
                continue;
            }
            sb.append('"').append(i.getThreadName()).append("\" #").append(i.getThreadId())
                    .append(i.isDaemon() ? " daemon" : "").append(" prio=").append(i.getPriority())
                    .append("\n   java.lang.Thread.State: ").append(i.getThreadState()).append('\n');
            StackTraceElement[] st = i.getStackTrace();
            for (int n = 0; n < st.length; n++) {
                sb.append("\tat ").append(st[n]).append('\n');
                if (n == 0 && i.getLockInfo() != null) {
                    sb.append("\t- ").append(i.getThreadState() == Thread.State.BLOCKED ? "blocked on " : "waiting on ").append(i.getLockInfo()).append('\n');
                }
                for (var m : i.getLockedMonitors()) {
                    if (m.getLockedStackDepth() == n) {
                        sb.append("\t- locked ").append(m).append('\n');
                    }
                }
            }
            if (i.getLockedSynchronizers().length > 0) {
                sb.append("\n   Locked ownable synchronizers:\n");
                for (var l : i.getLockedSynchronizers()) {
                    sb.append("\t- ").append(l).append('\n');
                }
            }
            sb.append('\n');
        }
        return sb.toString();
    }
}
