package com.on.ebx.observability.collect;

import java.lang.management.ThreadInfo;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import javax.management.MBeanServerConnection;
import javax.management.ObjectName;
import javax.management.openmbean.CompositeData;

/**
 * Stuck-thread analysis on demand (administrators, Diagnostics): a few looks at every thread of an EBX JVM a few
 * seconds apart, then what did not move. It gives the thread states, the threads that used the most processor time
 * between the first and the last look, the threads that stayed on exactly the same code in every look (waiting for the
 * database, a lock or an outside call, or busy on the same code), and the locks several threads wait for in the first
 * and the last look.
 *
 * <p>Same rules as {@link ThreadWatch} so it raises no false alarm: idle pool threads, threads resting between rounds
 * and this service's own JMX connection are left out. It only reads: Java offers no safe way to stop a thread from
 * outside, so none is offered. The JMX part is {@link #run}; {@link #analyse} is plain logic, tested with made-up threads.
 */
public final class ThreadAnalysis {

    /** Looks taken, and the time between two: about ten seconds in all, run in the background. */
    public static final int LOOKS = 3;
    public static final Duration GAP = Duration.ofSeconds(5);
    /** Frames read per thread: enough to see the EBX code under the driver or server frames. */
    static final int DEPTH = 32;
    /** Rows kept in each list: the screen shows the worst first. */
    static final int MAX_LISTED = 20;
    /** Share of one processor from which a thread counts among the busiest. */
    static final double BUSY_SHARE = 0.05;
    /** A thread on the same code in every look, using this share of a processor or more, is busy on it (a long loop). */
    static final double SPINNING_SHARE = 0.5;
    /** Causes that make a thread that did not move worth showing (see {@link ThreadWatch#cause}). */
    static final Set<String> HELD = Set.of("lock", "database", "network", "sending");
    /** Threads of this service's own JMX connection and of Java's housekeeping: never shown. */
    private static final String[] OWN = {"RMI ", "JMX ", "Attach Listener", "Signal Dispatcher", "Reference Handler", "Finalizer",
            "Common-Cleaner", "process reaper", "Notification Thread"};

    /**
     * The analysis. seconds: time between the first and the last look; states: thread count per state in the last look;
     * cpuMeasured: false when the JVM gives no processor time per thread (busiest is then empty).
     */
    public record Result(Instant at, int seconds, int looks, int total, Map<String, Integer> states, boolean cpuMeasured,
                         List<Busy> busiest, List<Held> unchanged, List<Pile> locks) { }

    /** A thread using the processor: its share of one processor over the analysis, in percent. */
    public record Busy(String thread, double cpuPercent, String state, String where, List<String> stack) { }

    /** A thread on the same code in every look. kind: request, ebx or other; cause: see {@link ThreadWatch#cause}. */
    public record Held(String thread, String kind, String cause, String state, String where, String detail, Double cpuPercent,
                       List<String> stack) { }

    /** A lock several threads wait for, with the thread that holds it. */
    public record Pile(String lock, String holder, int waiters, List<String> threads) { }

    private ThreadAnalysis() { }

    /** Takes the looks over JMX (one thread-info call and one processor-time call each) and analyses them. */
    public static Result run(MBeanServerConnection c, int looks, Duration gap) throws Exception {
        ObjectName threading = new ObjectName("java.lang:type=Threading");
        List<Map<Long, ThreadWatch.T>> seen = new ArrayList<>();
        long first = 0;
        long last = 0;
        for (int n = 0; n < Math.max(2, looks); n++) {
            if (n > 0) {
                Thread.sleep(gap.toMillis());
            }
            last = System.nanoTime();
            if (n == 0) {
                first = last;
            }
            seen.add(look(c, threading));
        }
        return analyse(seen, last - first, Instant.now());
    }

    /** Every thread with its top frames, lock and processor time, by id. */
    private static Map<Long, ThreadWatch.T> look(MBeanServerConnection c, ObjectName threading) throws Exception {
        long[] ids = (long[]) c.getAttribute(threading, "AllThreadIds");
        CompositeData[] infos = (CompositeData[]) c.invoke(threading, "getThreadInfo", new Object[] {ids, DEPTH}, new String[] {"[J", "int"});
        long[] cpu = null;
        try {
            cpu = (long[]) c.invoke(threading, "getThreadCpuTime", new Object[] {ids}, new String[] {"[J"});
        } catch (Exception e) {
            // not every JVM gives processor time per thread: the busiest list stays empty
        }
        Map<Long, ThreadWatch.T> out = new LinkedHashMap<>();
        for (int k = 0; k < infos.length; k++) {
            if (infos[k] != null) {
                ThreadInfo i = ThreadInfo.from(infos[k]);
                Long nanos = cpu != null && k < cpu.length && cpu[k] >= 0 ? cpu[k] : null;
                out.put(i.getThreadId(), ThreadWatch.T.of(i, nanos));
            }
        }
        return out;
    }

    /** The analysis of looks taken windowNanos apart (first to last), in the order they were taken. */
    static Result analyse(List<Map<Long, ThreadWatch.T>> looks, long windowNanos, Instant at) {
        Map<Long, ThreadWatch.T> first = looks.get(0);
        Map<Long, ThreadWatch.T> last = looks.get(looks.size() - 1);
        Map<String, Integer> states = new LinkedHashMap<>();
        for (Thread.State st : Thread.State.values()) {
            states.put(st.name(), 0);
        }
        last.values().forEach(t -> states.merge(t.state().name(), 1, Integer::sum));
        Map<Long, Double> share = new HashMap<>();
        for (ThreadWatch.T t : last.values()) {
            ThreadWatch.T before = first.get(t.id());
            if (windowNanos > 0 && before != null && t.cpuNanos() != null && before.cpuNanos() != null) {
                share.put(t.id(), Math.max(0, t.cpuNanos() - before.cpuNanos()) / (double) windowNanos);
            }
        }
        int seconds = (int) Math.round(windowNanos / 1e9);
        return new Result(at, seconds, looks.size(), last.size(), states, !share.isEmpty(), busiest(last, share), unchanged(looks, share),
                piles(first, last));
    }

    private static List<Busy> busiest(Map<Long, ThreadWatch.T> last, Map<Long, Double> share) {
        return last.values().stream()
                .filter(t -> !own(t.name()) && share.getOrDefault(t.id(), 0.0) >= BUSY_SHARE)
                .sorted(Comparator.comparingDouble((ThreadWatch.T t) -> share.get(t.id())).reversed())
                .limit(MAX_LISTED)
                .map(t -> {
                    Snapshot.Stuck d = ThreadWatch.describe(t, "request", 0, null, null);
                    return new Busy(t.name(), percent(share.get(t.id())), t.state().name(), d.where(), d.stack());
                })
                .toList();
    }

    /** Threads in every look, never idle, on the same top frames, waiting for something or busy on the same code. */
    private static List<Held> unchanged(List<Map<Long, ThreadWatch.T>> looks, Map<Long, Double> share) {
        List<Held> out = new ArrayList<>();
        for (ThreadWatch.T t : looks.get(looks.size() - 1).values()) {
            if (own(t.name()) || !sameInEveryLook(t.id(), looks)) {
                continue;
            }
            String cause = ThreadWatch.cause(t);
            Double cpu = share.get(t.id());
            boolean spinning = "running".equals(cause) && cpu != null && cpu >= SPINNING_SHARE;
            boolean waitsForThread = "waiting".equals(cause) && t.lockOwner() != null;
            if (!HELD.contains(cause) && !spinning && !waitsForThread) {
                continue;
            }
            String kind = ThreadWatch.REQUEST.matcher(t.name()).matches() ? "request" : t.name().startsWith("ebx-") ? "ebx" : "other";
            Snapshot.Stuck d = ThreadWatch.describe(t, "request", 0, null, null);
            out.add(new Held(t.name(), kind, cause, t.state().name(), d.where(), t.lockOwner(), cpu == null ? null : percent(cpu), d.stack()));
        }
        // requests first (people wait for them), then EBX's own work
        out.sort(Comparator.comparingInt((Held h) -> "request".equals(h.kind()) ? 0 : "ebx".equals(h.kind()) ? 1 : 2).thenComparing(Held::thread));
        return out.size() > MAX_LISTED ? List.copyOf(out.subList(0, MAX_LISTED)) : out;
    }

    private static boolean sameInEveryLook(long id, List<Map<Long, ThreadWatch.T>> looks) {
        String signature = null;
        for (Map<Long, ThreadWatch.T> look : looks) {
            ThreadWatch.T t = look.get(id);
            if (t == null || ThreadWatch.idle(t)) {
                return false;
            }
            String s = ThreadWatch.signature(t.stack());
            if (s.isEmpty() || signature != null && !signature.equals(s)) {
                return false;
            }
            signature = s;
        }
        return true;
    }

    /** Locks two threads or more wait for in the last look, held by the same thread since the first look. */
    private static List<Pile> piles(Map<Long, ThreadWatch.T> first, Map<Long, ThreadWatch.T> last) {
        Set<String> before = new HashSet<>();
        first.values().stream().filter(ThreadAnalysis::waitsForLock).forEach(t -> before.add(key(t)));
        Map<String, List<ThreadWatch.T>> byLock = new LinkedHashMap<>();
        last.values().stream().filter(ThreadAnalysis::waitsForLock).forEach(t -> byLock.computeIfAbsent(key(t), k -> new ArrayList<>()).add(t));
        return byLock.entrySet().stream()
                .filter(e -> e.getValue().size() >= 2 && before.contains(e.getKey()))
                .sorted(Comparator.comparingInt((Map.Entry<String, List<ThreadWatch.T>> e) -> e.getValue().size()).reversed())
                .limit(MAX_LISTED)
                .map(e -> {
                    ThreadWatch.T t = e.getValue().get(0);
                    return new Pile(t.lockName(), t.lockOwner(), e.getValue().size(), e.getValue().stream().map(ThreadWatch.T::name).limit(5).toList());
                })
                .toList();
    }

    private static boolean waitsForLock(ThreadWatch.T t) {
        return t.lockName() != null && t.lockOwner() != null && t.state() != Thread.State.RUNNABLE;
    }

    private static String key(ThreadWatch.T t) {
        return Objects.toString(t.lockName()) + "|" + Objects.toString(t.lockOwner());
    }

    private static boolean own(String name) {
        for (String p : OWN) {
            if (name.startsWith(p)) {
                return true;
            }
        }
        return false;
    }

    private static double percent(double share) {
        return Math.round(share * 1000) / 10.0;
    }
}
