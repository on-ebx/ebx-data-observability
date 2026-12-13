package com.on.ebx.observability.collect;

import java.lang.management.ThreadInfo;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Finds stuck request threads, long work and lock contention in the threads of one EBX JVM, from one look at them a
 * minute (see {@link JmxProbe#threads}). Kept apart from JMX so it can be tested with made-up threads.
 *
 * <p>Built to raise no false alarm: a request thread is stuck (the only case alerted on) when it waits for the
 * repository database (a query, or one of its connections), a lock or an outside call for longer than the limit,
 * staying on exactly the same top frames; on Tomcat the server says how long each request has run, which is used
 * instead. A request busy on other work (computing, sending a large answer to a slow browser), or running code expected
 * to be long (the EBX add-ons such as Match and Merge, and obs.thresholds.expected-long-work), is shown for information.
 * EBX's own threads are shown only while they work on one task (using the processor): the watchdogs, license checks,
 * heartbeats and supervisors that sleep between rounds are left out. A lock many threads wait for is named only when the
 * same lock and holder are seen in two looks in a row, not for a moment's pile-up.
 */
final class ThreadWatch {

    /** A thread as seen in one look: what it does and what it waits for. */
    record T(long id, String name, Thread.State state, StackTraceElement[] stack, String lockName, String lockOwner, Long cpuNanos) {
        static T of(ThreadInfo i, Long cpuNanos) {
            return new T(i.getThreadId(), i.getThreadName(), i.getThreadState(), i.getStackTrace(), i.getLockName(), i.getLockOwnerName(), cpuNanos);
        }
    }

    /** A request a server says it is serving (Tomcat's RequestProcessor): its thread, for how long, and its address. */
    record Running(String thread, long millis, String uri) { }

    /** What is known of a thread between looks. */
    private static final class Track {
        String signature;
        Instant since;
        String anchor;
        Instant anchorSince;
        Long cpuAtAnchor;
    }

    /** Names of the request threads of Tomcat (also a named Executor such as catalina-exec-), JBoss / WildFly and Liberty. */
    static final Pattern REQUEST = Pattern.compile("(?i)^(https?-.*-exec-\\d+|ajp-.*-exec-\\d+|.*-exec-\\d+|default task-\\d+|XNIO-\\d+ task-\\d+|Default Executor-thread-\\d+)$");
    /** Frames that show a thread serves a web request: the servlet containers. A pool thread named like one without them is not a request. */
    private static final String[] SERVLET = {"org.apache.catalina.", "org.apache.coyote.", "io.undertow.servlet.", "com.ibm.ws.webcontainer.",
            "jakarta.servlet.", "javax.servlet."};
    /** Code that keeps a request busy for long on purpose: the EBX add-ons (Match and Merge, data exchange, data quality...). */
    static final String ADDONS = "com.orchestranetworks.addon.";
    /** Frames of Java, the servers, drivers and libraries: what is left is EBX or project code. */
    private static final String[] PLATFORM = {"java.", "javax.", "jakarta.", "jdk.", "sun.", "com.sun.", "org.apache.", "org.jboss.", "io.undertow.",
            "org.wildfly.", "com.ibm.", "org.eclipse.", "org.springframework.", "org.postgresql.", "oracle.", "com.microsoft.sqlserver.", "org.h2.",
            "com.zaxxer.", "org.glassfish.", "org.xnio."};
    private static final String[] JDBC = {"org.postgresql.", "oracle.jdbc.", "com.microsoft.sqlserver.", "org.h2.", "java.sql.", "com.mysql.", "org.mariadb."};
    /** Top frames of a thread waiting for its next task in a pool: an idle thread. */
    private static final String[] IDLE = {"java.util.concurrent.ThreadPoolExecutor.getTask", "org.apache.tomcat.util.threads.TaskQueue.",
            "org.jboss.threads.EnhancedQueueExecutor$ThreadBody.run", "com.ibm.ws.threading.internal.BoundedBuffer.", "java.util.concurrent.LinkedBlockingQueue.take",
            "java.util.concurrent.SynchronousQueue.", "java.util.concurrent.ScheduledThreadPoolExecutor$DelayedWorkQueue.take",
            "java.util.concurrent.ForkJoinPool.awaitWork", "org.xnio.nio.WorkerThread.run", "sun.nio.ch.EPoll", "sun.nio.ch.WEPoll", "sun.nio.ch.KQueue"};
    /** Causes that make a long request stuck: waiting for the database, a lock or an outside call. */
    static final Set<String> STUCK_CAUSES = Set.of("database", "lock", "network");
    /** Share of the processor an EBX thread must use over its task to count as working (not resting between rounds). */
    static final double WORKING_CPU_SHARE = 0.10;
    /** Frames compared between looks: enough to tell one wait from another, few enough to stay cheap. */
    static final int SIGNATURE_FRAMES = 8;
    static final int STACK_SHOWN = 12;
    /** Frames kept for work shown for information only (long requests, EBX tasks): a smaller page for the screens. */
    static final int STACK_SHOWN_INFO = 6;

    private final Map<Long, Track> tracks = new HashMap<>();
    private String lastLock;
    private String lastLockOwner;

    /** The code expected to keep a request busy for long: the EBX add-ons, then the prefixes of the setting (comma-separated). */
    static List<String> expected(String setting) {
        List<String> out = new ArrayList<>(List.of(ADDONS));
        if (setting != null) {
            for (String p : setting.split(",")) {
                if (!p.isBlank()) {
                    out.add(p.trim());
                }
            }
        }
        return out;
    }

    /**
     * One look at the threads. threads: every thread (with a stack for the request and EBX threads); running: what
     * Tomcat says each request thread serves (null elsewhere); stuckAfter: the limit; expected: code expected to keep a
     * request busy for long (see {@link #expected}).
     */
    synchronized Snapshot.Threads look(List<T> threads, Map<String, Running> running, Instant now, Duration stuckAfter, List<String> expected) {
        Set<Long> seen = new HashSet<>();
        List<Snapshot.Stuck> stuck = new ArrayList<>();
        List<Snapshot.Stuck> longRequests = new ArrayList<>();
        List<Snapshot.Stuck> longTasks = new ArrayList<>();
        Map<String, int[]> waiters = new HashMap<>();
        Map<String, String> owners = new HashMap<>();
        int blocked = 0;
        int waitingForConnection = 0;
        for (T t : threads) {
            if (t.state() == Thread.State.BLOCKED) {
                blocked++;
                if (t.lockName() != null) {
                    waiters.computeIfAbsent(t.lockName(), k -> new int[1])[0]++;
                    if (t.lockOwner() != null) {
                        owners.put(t.lockName(), t.lockOwner());
                    }
                }
            }
            boolean ebx = t.name().startsWith("ebx-");
            if (!ebx && !REQUEST.matcher(t.name()).matches() || idle(t)) {
                continue;
            }
            boolean request = !ebx && any(t.stack(), SERVLET);
            if (!request && !ebx) {
                continue;
            }
            if ((t.state() == Thread.State.WAITING || t.state() == Thread.State.TIMED_WAITING) && t.stack() != null && connectionWait(t.stack())) {
                waitingForConnection++;
            }
            seen.add(t.id());
            Track k = tracks.computeIfAbsent(t.id(), x -> new Track());
            String sig = signature(t.stack());
            if (!sig.equals(k.signature)) {
                k.signature = sig;
                k.since = now;
            }
            String anchor = anchor(t.stack());
            if (anchor == null || !anchor.equals(k.anchor)) {
                k.anchor = anchor;
                k.anchorSince = now;
                k.cpuAtAnchor = t.cpuNanos();
            }
            if (request) {
                long seconds = -1;
                String uri = null;
                if (running != null && !running.isEmpty()) {
                    // the server knows how long the request has run: use it, not the frames
                    Running r = running.get(t.name());
                    if (r != null && r.millis() >= stuckAfter.toMillis()) {
                        seconds = r.millis() / 1000;
                        uri = r.uri();
                    }
                } else if (Duration.between(k.since, now).compareTo(stuckAfter) >= 0) {
                    seconds = Duration.between(k.since, now).toSeconds();
                }
                if (seconds >= 0) {
                    // the wait itself must last: on the same frames since the previous look, not caught for a moment
                    Duration steady = stuckAfter.compareTo(Duration.ofMinutes(1)) < 0 ? stuckAfter : Duration.ofMinutes(1);
                    String why = expectedBy(t.stack(), expected);
                    String cause = cause(t);
                    if (why != null) {
                        longRequests.add(describe(t, "expected", seconds, uri, why));
                    } else if (STUCK_CAUSES.contains(cause) && Duration.between(k.since, now).compareTo(steady) >= 0) {
                        stuck.add(describe(t, "request", seconds, uri, null));
                    } else {
                        longRequests.add(describe(t, "busy", seconds, uri, null));
                    }
                }
            } else if (anchor != null && Duration.between(k.anchorSince, now).compareTo(stuckAfter) >= 0 && working(t, k, now)) {
                longTasks.add(describe(t, "ebx", Duration.between(k.anchorSince, now).toSeconds(), null, null));
            }
        }
        tracks.keySet().retainAll(seen);
        String lock = null;
        int most = 0;
        for (Map.Entry<String, int[]> e : waiters.entrySet()) {
            if (e.getValue()[0] > most) {
                most = e.getValue()[0];
                lock = e.getKey();
            }
        }
        String owner = lock == null ? null : owners.get(lock);
        // named only when the same lock and holder were already there a minute ago
        boolean lasting = lock != null && lock.equals(lastLock) && Objects.equals(owner, lastLockOwner);
        lastLock = lock;
        lastLockOwner = owner;
        return new Snapshot.Threads(true, null, blocked, lasting ? lock : null, lasting ? owner : null, lasting ? most : 0,
                top(stuck, 20), top(longRequests, 10), top(longTasks, 10), waitingForConnection, now);
    }

    private static List<Snapshot.Stuck> top(List<Snapshot.Stuck> list, int max) {
        list.sort(Comparator.comparingLong(Snapshot.Stuck::seconds).reversed());
        return list.size() > max ? new ArrayList<>(list.subList(0, max)) : list;
    }

    /** The expected code a request runs (its package prefix, or the add-on as ebx-addon-xxx), or null. */
    static String expectedBy(StackTraceElement[] s, List<String> expected) {
        if (s == null || expected == null) {
            return null;
        }
        for (StackTraceElement e : s) {
            for (String p : expected) {
                if (e.getClassName().startsWith(p)) {
                    if (p.equals(ADDONS)) {
                        String rest = e.getClassName().substring(ADDONS.length());
                        int dot = rest.indexOf('.');
                        return dot > 0 ? "ebx-addon-" + rest.substring(0, dot) : "ebx-addon";
                    }
                    return p;
                }
            }
        }
        return null;
    }

    /**
     * Whether an EBX thread works on its task rather than resting between rounds (sleeping, waiting for a signal): it used
     * at least a tenth of the processor since the task began. Without processor times, a thread found running works.
     */
    static boolean working(T t, Track k, Instant now) {
        if (t.cpuNanos() == null || k.cpuAtAnchor == null) {
            return t.state() == Thread.State.RUNNABLE && !idle(t);
        }
        long wall = Duration.between(k.anchorSince, now).toNanos();
        return wall > 0 && (t.cpuNanos() - k.cpuAtAnchor) >= WORKING_CPU_SHARE * wall;
    }

    /** Forgets what was seen (the JVM restarted, or the environment is gone). */
    synchronized void reset() {
        tracks.clear();
        lastLock = null;
        lastLockOwner = null;
    }

    /** A thread waiting for its next task, or with nothing to show. */
    static boolean idle(T t) {
        StackTraceElement[] s = t.stack();
        if (s == null || s.length == 0) {
            return true;
        }
        if (t.state() == Thread.State.RUNNABLE || t.state() == Thread.State.BLOCKED) {
            // a poller blocked in select() is runnable but idle
            return frame(s[0]).startsWith("sun.nio.ch.") && (frame(s[0]).contains("Poll") || frame(s[0]).contains("select"));
        }
        for (int i = 0; i < Math.min(s.length, 12); i++) {
            String f = frame(s[i]);
            for (String idle : IDLE) {
                if (f.startsWith(idle)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** What the thread is waiting for, where in EBX or project code, and its top frames. expectedBy: the expected code it runs. */
    static Snapshot.Stuck describe(T t, String kind, long seconds, String uri, String expectedBy) {
        StackTraceElement[] s = t.stack() == null ? new StackTraceElement[0] : t.stack();
        String cause = cause(t);
        String detail = expectedBy != null ? expectedBy : "lock".equals(cause) || "waiting".equals(cause) ? t.lockOwner() : null;
        String where = null;
        for (StackTraceElement e : s) {
            if (!platform(e.getClassName())) {
                where = e.toString();
                break;
            }
        }
        List<String> stack = new ArrayList<>();
        int shown = "request".equals(kind) ? STACK_SHOWN : STACK_SHOWN_INFO;
        for (int i = 0; i < Math.min(s.length, shown); i++) {
            stack.add(s[i].toString());
        }
        return new Snapshot.Stuck(t.name(), kind, seconds, cause, detail, where, uri, stack);
    }

    /**
     * What a thread waits for: lock (a monitor, or a ReentrantLock another thread holds), sending (writing its answer to
     * the browser: a slow client, not EBX), database (a query, or one of its connections from the pool), network (an
     * outside call), waiting (another thread) or running.
     */
    static String cause(T t) {
        StackTraceElement[] s = t.stack() == null ? new StackTraceElement[0] : t.stack();
        boolean waits = t.state() == Thread.State.WAITING || t.state() == Thread.State.TIMED_WAITING;
        if (t.state() == Thread.State.BLOCKED || waits && t.lockOwner() != null && t.lockName() != null && t.lockName().contains("Reentrant")) {
            return "lock";
        }
        if (sending(s) && !any(s, JDBC)) {
            return "sending";
        }
        if (socketRead(s)) {
            return any(s, JDBC) ? "database" : "network";
        }
        if (waits && connectionWait(s)) {
            return "database";
        }
        return waits ? "waiting" : "running";
    }

    /** The top frames, joined: equal between looks when the thread has not moved. */
    static String signature(StackTraceElement[] s) {
        if (s == null) {
            return "";
        }
        return String.join("|", Arrays.stream(s).limit(SIGNATURE_FRAMES).map(StackTraceElement::toString).toList());
    }

    /** The outermost frame of EBX or project code: the task a thread works on, which stays while it works. */
    static String anchor(StackTraceElement[] s) {
        if (s == null) {
            return null;
        }
        for (int i = s.length - 1; i >= 0; i--) {
            if (!platform(s[i].getClassName())) {
                return s[i].getClassName() + "." + s[i].getMethodName();
            }
        }
        return null;
    }

    private static boolean platform(String cls) {
        for (String p : PLATFORM) {
            if (cls.startsWith(p)) {
                return true;
            }
        }
        return false;
    }

    /** Reading from a socket (the database or an outside service answering), within the top frames. */
    private static boolean socketRead(StackTraceElement[] s) {
        for (int i = 0; i < Math.min(s.length, 8); i++) {
            String f = frame(s[i]);
            if (f.contains("SocketInputStream.") || f.contains("NioSocketImpl.read") || f.contains("NioSocketImpl.timedRead")
                    || f.contains("SocketDispatcher.read") || f.contains("SocketChannelImpl.read") || f.contains("sun.nio.ch.Net.poll")) {
                return true;
            }
        }
        return false;
    }

    /** Writing to a socket, or the server's output to the browser, within the top frames. */
    private static boolean sending(StackTraceElement[] s) {
        for (int i = 0; i < Math.min(s.length, 12); i++) {
            String c = s[i].getClassName();
            String m = s[i].getMethodName();
            boolean output = c.contains("Socket") || c.startsWith("org.apache.coyote.") || c.startsWith("org.apache.tomcat.util.net.")
                    || c.startsWith("io.undertow.") || c.startsWith("org.xnio.") || c.startsWith("com.ibm.ws.tcpchannel.") || c.startsWith("com.ibm.ws.http.channel.");
            if (output && (m.startsWith("write") || m.startsWith("doWrite") || m.equals("flush") || m.startsWith("send"))) {
                return true;
            }
            if (c.startsWith("org.apache.tomcat.util.net.") && m.equals("awaitWriteComplete")) {
                return true;
            }
        }
        return false;
    }

    /** Waiting for a connection from a database pool (all taken). */
    private static boolean connectionWait(StackTraceElement[] s) {
        for (int i = 0; i < Math.min(s.length, 16); i++) {
            String c = s[i].getClassName();
            if (s[i].getMethodName().startsWith("getConnection") && (c.contains("Pool") || c.contains("DataSource") || c.startsWith("com.zaxxer.hikari.")
                    || c.startsWith("org.apache.tomcat.jdbc.") || c.startsWith("org.apache.commons.dbcp") || c.startsWith("org.jboss.jca.")
                    || c.startsWith("com.ibm.ws.rsadapter.") || c.startsWith("com.orchestranetworks."))) {
                return true;
            }
        }
        return false;
    }

    private static boolean any(StackTraceElement[] s, String[] prefixes) {
        for (StackTraceElement e : s) {
            for (String p : prefixes) {
                if (e.getClassName().startsWith(p)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static String frame(StackTraceElement e) {
        return e.getClassName() + "." + e.getMethodName();
    }
}
