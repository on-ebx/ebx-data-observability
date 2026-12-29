package com.on.ebx.observability.collect;

import com.on.ebx.observability.config.ConnectionRules;
import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.config.SecretResolver;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.lang.management.ThreadInfo;
import java.net.MalformedURLException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.management.MBeanServerConnection;
import javax.management.ObjectName;
import javax.management.openmbean.CompositeData;
import javax.management.openmbean.TabularData;
import javax.management.remote.JMXConnector;
import javax.management.remote.JMXConnectorFactory;
import javax.management.remote.JMXServiceURL;
import java.util.HashSet;
import javax.management.Attribute;
import javax.management.MBeanAttributeInfo;

/**
 * Reads the JVM and application server (Tomcat, JBoss EAP / WildFly or WebSphere Liberty) of an EBX environment over JMX:
 * heap and old generation after GC, GC time, threads and deadlocks, CPU, uptime (restart detection) and the
 * server's request thread pool. Read-only: no MBean operation that changes state is invoked.
 */
@Component
public class JmxProbe {

    private static final Logger LOG = LoggerFactory.getLogger(JmxProbe.class);
    private static final double MB = 1024d * 1024d;

    private record Prev(long gcTimeMs, long gcCount, long uptimeMs, long at) { }

    private final SecretResolver secrets;
    private final LocalJvmLocator locator;
    private final Map<String, JMXConnector> connectors = new ConcurrentHashMap<>();
    /** environment id -> the address its connector was opened with: a changed address closes it */
    private final Map<String, String> addresses = new ConcurrentHashMap<>();
    /** environment id -> lock held while connecting, so two callers never open two connections */
    private final Map<String, Object> connectLocks = new ConcurrentHashMap<>();
    private final Map<String, Prev> previous = new ConcurrentHashMap<>();
    private final Map<String, Integer> lastDeadlock = new ConcurrentHashMap<>();
    private final Map<String, Long> lastDeadlockScan = new ConcurrentHashMap<>();
    /** environment id -> why deadlocks could not be looked for (the JMX user may not call operations), when so */
    private final Map<String, String> deadlockNotChecked = new ConcurrentHashMap<>();
    /** environment id -> its threads as last seen, and what is tracked between looks */
    private final Map<String, Snapshot.Threads> lastThreads = new ConcurrentHashMap<>();
    private final Map<String, Long> lastThreadScan = new ConcurrentHashMap<>();
    private final Map<String, ThreadWatch> watches = new ConcurrentHashMap<>();
    /** How often the threads are looked at: once a minute keeps it light on EBX (tests shorten it). */
    private volatile Duration threadScanEvery = Duration.ofMinutes(1);
    private final Map<String, Snapshot.Platform> platformCache = new ConcurrentHashMap<>();
    private final Map<String, Long> platformCachedAt = new ConcurrentHashMap<>();
    /** environment id -> the application server its MBeans show */
    private final Map<String, AppServer> detected = new ConcurrentHashMap<>();
    /** client jar path -> class loader, for JMX protocols Java does not include (JBoss's remote+http) */
    private final Map<String, ClassLoader> clientLoaders = new ConcurrentHashMap<>();
    /**
     * Connections being made, at most {@link #MAX_CONNECTING} at a time: a connect that never returns (an RMI stub with an
     * old address, a server that accepts but does not answer) keeps its thread after the timeout, so the pool is bounded
     * and a new connect is refused at once while it is full, instead of adding threads without end.
     */
    static final int MAX_CONNECTING = 16;
    private final ExecutorService connectPool = new ThreadPoolExecutor(0, MAX_CONNECTING, 60, TimeUnit.SECONDS,
            new SynchronousQueue<>(), r -> {
                Thread t = new Thread(r, "obs-jmx-connect");
                t.setDaemon(true);
                return t;
            });

    public JmxProbe(SecretResolver secrets, LocalJvmLocator locator) {
        this.secrets = secrets;
        this.locator = locator;
    }

    @PreDestroy
    void close() {
        connectors.values().forEach(c -> {
            try {
                c.close();
            } catch (Exception ignored) {
                // closing anyway
            }
        });
        connectPool.shutdownNow();
        poolReaders.shutdownNow();
    }

    /** Sets how often threads are looked at (tests: every check). */
    public void threadScanEvery(Duration every) {
        this.threadScanEvery = every;
    }

    /**
     * The threads of an environment's JVM, looked at at most once a minute (in between, the last look): stuck request
     * threads, long EBX tasks, lock contention, and whether deadlocks could be looked for. Three light JMX calls: the
     * states of all threads, then the top frames of the request and EBX threads, then (Tomcat) the running requests.
     * expected: code expected to keep a request busy for long (obs.thresholds.expected-long-work), on top of the EBX
     * add-ons. Null when JMX is off or not connected.
     */
    public Snapshot.Threads threads(ObsConfig.Instance in, Duration stuckAfter, String expected, boolean restarted) {
        if (!enabled(in) || connectors.get(in.getId()) == null) {
            return null;
        }
        String id = in.getId();
        ThreadWatch watch = watches.computeIfAbsent(id, k -> new ThreadWatch());
        if (restarted) {
            watch.reset();
        }
        Long last = lastThreadScan.get(id);
        long now = System.currentTimeMillis();
        if (last != null && now - last < threadScanEvery.toMillis() && lastThreads.containsKey(id)) {
            return lastThreads.get(id);
        }
        lastThreadScan.put(id, now);
        Snapshot.Threads t;
        try {
            t = lookAtThreads(in, connection(in), watch, stuckAfter, ThreadWatch.expected(expected));
        } catch (SecurityException e) {
            t = Snapshot.Threads.notChecked(notAllowed(e), Instant.ofEpochMilli(now));
        } catch (Exception e) {
            String why = deadlockNotChecked.get(id) != null ? deadlockNotChecked.get(id) : notAllowed(e);
            t = Snapshot.Threads.notChecked(why, Instant.ofEpochMilli(now));
        }
        lastThreads.put(id, t);
        return t;
    }

    /**
     * Frames read for the request and EBX threads that are busy: deep enough to see the servlet container and an add-on
     * under EBX's own frames.
     */
    static final int STACK_DEPTH = 400;
    /** Frames read first for every request and EBX thread: enough to tell an idle pool thread (most of them) from a busy one. */
    static final int SHALLOW_DEPTH = 12;

    /**
     * One look at the threads, kept light for EBX: the states of all threads without frames, then a few top frames of the
     * request and EBX threads, then the deep frames and processor times of the busy ones only (an idle pool thread is
     * never read twice), and Tomcat's running requests only when a request thread is busy.
     */
    private Snapshot.Threads lookAtThreads(ObsConfig.Instance in, MBeanServerConnection c, ThreadWatch watch, Duration stuckAfter, List<String> expected)
            throws Exception {
        ObjectName threading = new ObjectName("java.lang:type=Threading");
        long[] ids = (long[]) c.getAttribute(threading, "AllThreadIds");
        CompositeData[] states = (CompositeData[]) c.invoke(threading, "getThreadInfo", new Object[] {ids, 0}, new String[] {"[J", "int"});
        List<Long> wanted = new ArrayList<>();
        for (CompositeData cd : states) {
            if (cd != null) {
                ThreadInfo i = ThreadInfo.from(cd);
                if (ThreadWatch.REQUEST.matcher(i.getThreadName()).matches() || i.getThreadName().startsWith("ebx-")) {
                    wanted.add(i.getThreadId());
                }
            }
        }
        Map<Long, ThreadInfo> framed = frames(c, threading, wanted, SHALLOW_DEPTH);
        List<Long> busy = new ArrayList<>();
        boolean busyRequest = false;
        for (ThreadInfo i : framed.values()) {
            if (!ThreadWatch.idle(ThreadWatch.T.of(i, null))) {
                busy.add(i.getThreadId());
                busyRequest |= !i.getThreadName().startsWith("ebx-");
            }
        }
        framed.putAll(frames(c, threading, busy, STACK_DEPTH));
        // processor times of the busy EBX threads only (whether they work or rest between rounds)
        List<Long> ebxBusy = busy.stream().filter(id -> framed.get(id) != null && framed.get(id).getThreadName().startsWith("ebx-")).toList();
        Map<Long, Long> cpu = new HashMap<>();
        if (!ebxBusy.isEmpty()) {
            try {
                long[] times = (long[]) c.invoke(threading, "getThreadCpuTime", new Object[] {ebxBusy.stream().mapToLong(Long::longValue).toArray()},
                        new String[] {"[J"});
                for (int k = 0; k < times.length && k < ebxBusy.size(); k++) {
                    if (times[k] >= 0) {
                        cpu.put(ebxBusy.get(k), times[k]);
                    }
                }
            } catch (Exception e) {
                // not every JVM offers CPU time per thread: a thread found running then counts as working
            }
        }
        List<ThreadWatch.T> all = new ArrayList<>();
        for (CompositeData cd : states) {
            if (cd != null) {
                ThreadInfo base = ThreadInfo.from(cd);
                all.add(ThreadWatch.T.of(framed.getOrDefault(base.getThreadId(), base), cpu.get(base.getThreadId())));
            }
        }
        Map<String, ThreadWatch.Running> running = busyRequest && server(in) == AppServer.TOMCAT ? tomcatRequests(c) : null;
        Snapshot.Threads t = watch.look(all, running, Instant.now(), stuckAfter, expected);
        String dead = deadlockNotChecked.get(in.getId());
        return dead == null ? t : new Snapshot.Threads(false, dead, t.blocked(), t.busiestLock(), t.busiestLockOwner(), t.busiestLockWaiters(),
                t.stuck(), t.longRequests(), t.longTasks(), t.waitingForConnection(), t.scannedAt());
    }

    /** The given threads with up to depth top frames, by id (one call). */
    private static Map<Long, ThreadInfo> frames(MBeanServerConnection c, ObjectName threading, List<Long> threadIds, int depth) throws Exception {
        Map<Long, ThreadInfo> out = new HashMap<>();
        if (threadIds.isEmpty()) {
            return out;
        }
        CompositeData[] withFrames = (CompositeData[]) c.invoke(threading, "getThreadInfo",
                new Object[] {threadIds.stream().mapToLong(Long::longValue).toArray(), depth}, new String[] {"[J", "int"});
        for (CompositeData cd : withFrames) {
            if (cd != null) {
                ThreadInfo i = ThreadInfo.from(cd);
                out.put(i.getThreadId(), i);
            }
        }
        return out;
    }

    /**
     * What each Tomcat request thread serves right now and for how long (Catalina RequestProcessor), by thread name.
     * Only the address, never the query string (it may hold values people typed).
     */
    static Map<String, ThreadWatch.Running> tomcatRequests(MBeanServerConnection c) {
        Map<String, ThreadWatch.Running> out = new HashMap<>();
        String[] wanted = {"stage", "workerThreadName", "requestProcessingTime", "currentUri"};
        for (ObjectName n : AppServer.query(c, "Catalina:type=RequestProcessor,*")) {
            // one call per request processor, not one per attribute
            Map<String, Object> a = attributes(c, n, wanted);
            Object stage = a.get("stage");
            Object thread = a.get("workerThreadName");
            Object ms = a.get("requestProcessingTime");
            // stage 3: the request is being served (not reading it, not idle between keep-alive requests)
            if (thread != null && ms instanceof Number m && stage instanceof Number st && st.intValue() == 3) {
                Object uri = a.get("currentUri");
                out.put(thread.toString(), new ThreadWatch.Running(thread.toString(), m.longValue(), uri == null ? null : uri.toString()));
            }
        }
        return out;
    }

    /** Several attributes of an MBean in one call (those it has); empty when it does not answer. */
    static Map<String, Object> attributes(MBeanServerConnection c, ObjectName n, String... names) {
        Map<String, Object> out = new HashMap<>();
        try {
            for (Object o : c.getAttributes(n, names)) {
                if (o instanceof Attribute at) {
                    out.put(at.getName(), at.getValue());
                }
            }
        } catch (Exception e) {
            // not answered: nothing from this one
        }
        return out;
    }

    /** Why a JMX operation was refused, in words: the JMX user may only read. */
    static String notAllowed(Exception e) {
        String m = String.valueOf(e.getMessage()).toLowerCase(Locale.ROOT);
        if (e instanceof SecurityException || m.contains("access denied") || m.contains("not allowed") || m.contains("readonly")) {
            return "readonly";
        }
        return "error";
    }

    /** The (cached) JMX connection to an environment's JVM, for the admin diagnostics. */
    public MBeanServerConnection mbeanServer(ObsConfig.Instance in) throws Exception {
        if (!enabled(in)) {
            throw new IllegalStateException("Memory and threads monitoring (JMX) is off for " + in.displayName() + ": turn it on in its environment settings first.");
        }
        try {
            return connection(in);
        } catch (Exception e) {
            drop(in.getId());
            throw e;
        }
    }

    public boolean enabled(ObsConfig.Instance in) {
        return in.getJmx() != null && in.getJmx().isEnabled() && (in.getJmx().isLocal() || in.getJmx().serviceUrl() != null);
    }

    public Snapshot.Jvm read(ObsConfig.Instance in) {
        if (!enabled(in)) {
            drop(in.getId());   // JMX switched off: its connection is not kept open
            return Snapshot.Jvm.off();
        }
        try {
            MBeanServerConnection c = connection(in);
            return collect(in, c);
        } catch (Exception e) {
            drop(in.getId());
            String msg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
            return Snapshot.Jvm.error("JMX: " + e.getClass().getSimpleName() + ": " + msg);
        }
    }

    /** The application server the environment's MBeans show (null before the first JMX connection). */
    public AppServer detected(String id) {
        return detected.get(id);
    }

    /** The server of an environment: as set in its properties, else as found over JMX, else from its log folder. */
    public AppServer server(ObsConfig.Instance in) {
        return AppServer.resolve(in, detected.get(in.getId()));
    }

    private Snapshot.Jvm collect(ObsConfig.Instance in, MBeanServerConnection c) throws Exception {
        String id = in.getId();
        CompositeData heap = (CompositeData) c.getAttribute(new ObjectName("java.lang:type=Memory"), "HeapMemoryUsage");
        CompositeData nonHeap = (CompositeData) c.getAttribute(new ObjectName("java.lang:type=Memory"), "NonHeapMemoryUsage");
        long used = (Long) heap.get("used");
        long max = (Long) heap.get("max");
        long committed = (Long) heap.get("committed");
        long limit = max > 0 ? max : committed;
        Double heapPct = limit > 0 ? 100d * used / limit : null;

        // old generation usage right after the last collection: the honest "memory pressure" signal
        Double oldAfterGc = null;
        Set<ObjectName> pools = c.queryNames(new ObjectName("java.lang:type=MemoryPool,*"), null);
        for (ObjectName pool : pools) {
            String name = pool.getKeyProperty("name");
            if (name != null && (name.contains("Old Gen") || name.contains("Tenured") || name.equals("ZHeap") || name.contains("ZGC Old"))) {
                Object cu = c.getAttribute(pool, "CollectionUsage");
                if (cu instanceof CompositeData cd) {
                    long u = (Long) cd.get("used");
                    long m = (Long) cd.get("max");
                    if (m > 0) {
                        oldAfterGc = 100d * u / m;
                    }
                }
            }
        }

        long gcTime = 0;
        long gcCount = 0;
        for (ObjectName gc : c.queryNames(new ObjectName("java.lang:type=GarbageCollector,*"), null)) {
            Object t = c.getAttribute(gc, "CollectionTime");
            Object n = c.getAttribute(gc, "CollectionCount");
            if (t instanceof Long lt && lt > 0) {
                gcTime += lt;
            }
            if (n instanceof Long ln && ln > 0) {
                gcCount += ln;
            }
        }
        ObjectName runtime = new ObjectName("java.lang:type=Runtime");
        long uptime = (Long) c.getAttribute(runtime, "Uptime");

        ObjectName threading = new ObjectName("java.lang:type=Threading");
        Integer threads = (Integer) c.getAttribute(threading, "ThreadCount");
        // a full thread scan: done at most once a minute so frequent checks stay light on EBX
        Integer deadlocked = lastDeadlock.get(id);
        Long lastScan = lastDeadlockScan.get(id);
        if (lastScan == null || System.currentTimeMillis() - lastScan > 60_000) {
            lastDeadlockScan.put(id, System.currentTimeMillis());
            try {
                long[] dead = (long[]) c.invoke(threading, "findDeadlockedThreads", null, null);
                deadlocked = dead == null ? 0 : dead.length;
                lastDeadlock.put(id, deadlocked);
                deadlockNotChecked.remove(id);
            } catch (Exception e) {
                // a JMX user with "readonly" access may not call operations: deadlocks are then not looked for, and said so
                deadlocked = null;
                lastDeadlock.remove(id);
                deadlockNotChecked.put(id, notAllowed(e));
            }
        }

        Double cpu = null;
        ObjectName os = new ObjectName("java.lang:type=OperatingSystem");
        try {
            Object v = c.getAttribute(os, "ProcessCpuLoad");
            if (v instanceof Double d && d >= 0) {
                cpu = d * 100;
            }
        } catch (Exception ignored) {
            // not available on every JVM
        }

        int[] pool = requestThreads(c, server(in));
        Integer busy = pool == null ? null : pool[0];
        Integer maxThreads = pool == null || pool[1] <= 0 ? null : pool[1];

        long now = System.currentTimeMillis();
        Prev p = previous.get(id);
        Double gcPct = null;
        Long gcDelta = null;
        boolean restarted = false;
        if (p != null) {
            if (uptime < p.uptimeMs()) {
                restarted = true;
            } else {
                long wall = Math.max(1, now - p.at());
                gcPct = Math.min(100d, 100d * Math.max(0, gcTime - p.gcTimeMs()) / wall);
                gcDelta = Math.max(0, gcCount - p.gcCount());
            }
        }
        previous.put(id, new Prev(gcTime, gcCount, uptime, now));

        return new Snapshot.Jvm("OK", used / MB, limit / MB, heapPct, oldAfterGc, ((Long) nonHeap.get("used")) / MB,
                gcPct, gcDelta, threads, deadlocked, cpu, uptime / 1000, busy, maxThreads, restarted, null);
    }

    /**
     * Busy and maximum request threads of the server: [busy, max] (max 0 when the server sets no limit), or null.
     * Tomcat: the connector thread pools. JBoss: the XNIO worker of its HTTP listeners. Liberty: the Default Executor
     * (it has no fixed maximum: it grows as needed). Liberty needs the monitor-1.0 feature for these figures.
     */
    static int[] requestThreads(MBeanServerConnection c, AppServer server) {
        int busy = 0;
        int max = 0;
        boolean found = false;
        switch (server) {
            case TOMCAT -> {
                boolean shared = false;
                for (ObjectName pool : AppServer.query(c, "Catalina:type=ThreadPool,*")) {
                    Object b = AppServer.attr(c, pool, "currentThreadsBusy");
                    if (!(b instanceof Integer bi)) {
                        continue;
                    }
                    if (bi < 0) {
                        // the connector runs on a shared <Executor> and answers -1: its threads are counted once below
                        shared = true;
                        continue;
                    }
                    busy += bi;
                    found = true;
                    if (AppServer.attr(c, pool, "maxThreads") instanceof Integer mi && mi > 0) {
                        max += mi;
                    }
                }
                if (shared) {
                    for (ObjectName ex : AppServer.query(c, "Catalina:type=Executor,*")) {
                        if (AppServer.attr(c, ex, "activeCount") instanceof Integer ac && ac >= 0) {
                            busy += ac;
                            found = true;
                        }
                        if (AppServer.attr(c, ex, "maxThreads") instanceof Integer mi && mi > 0) {
                            max += mi;
                        }
                    }
                }
            }
            case JBOSS -> {
                Set<String> workers = new LinkedHashSet<>();
                for (String kind : new String[] {"http-listener", "https-listener", "ajp-listener"}) {
                    for (ObjectName l : AppServer.query(c, "jboss.as:subsystem=undertow,server=*," + kind + "=*")) {
                        Object w = AppServer.attr(c, l, "worker");
                        if (w != null) {
                            workers.add(w.toString());
                        }
                    }
                }
                if (workers.isEmpty()) {
                    workers.add("default");
                }
                for (ObjectName n : AppServer.query(c, "org.xnio:type=Xnio,*")) {
                    String w = n.getKeyProperty("worker");
                    // one MBean per worker, plus one per listening address that has no thread figures
                    if (w == null || n.getKeyProperty("address") != null || !workers.contains(w.replace("\"", ""))) {
                        continue;
                    }
                    Object b = AppServer.attr(c, n, "BusyWorkerThreadCount");
                    Object mx = AppServer.attr(c, n, "MaxWorkerPoolSize");
                    if (b instanceof Number bn) {
                        busy += bn.intValue();
                        found = true;
                    }
                    if (mx instanceof Number mn && mn.intValue() > 0) {
                        max += mn.intValue();
                    }
                }
            }
            case LIBERTY -> {
                for (ObjectName n : AppServer.query(c, "WebSphere:type=ThreadPoolStats,*")) {
                    if (!"Default Executor".equals(String.valueOf(n.getKeyProperty("name")).replace("\"", ""))) {
                        continue;
                    }
                    Object b = AppServer.attr(c, n, "ActiveThreads");
                    if (b instanceof Number bn) {
                        busy += bn.intValue();
                        found = true;
                    }
                }
            }
            default -> { }
        }
        return found ? new int[] {busy, max} : null;
    }

    /**
     * Versions, heap and machine memory. Static facts are re-read every 10 minutes;
     * heap and free RAM on every call. Null when JMX is off or not connected.
     */
    public Snapshot.Platform platform(ObsConfig.Instance in, String ebxVersionFromLogs) {
        if (!enabled(in)) {
            return null;
        }
        JMXConnector conn = connectors.get(in.getId());
        if (conn == null) {
            return null;
        }
        try {
            MBeanServerConnection c = conn.getMBeanServerConnection();
            Snapshot.Platform cached = platformCache.get(in.getId());
            Long at = platformCachedAt.get(in.getId());
            ObjectName rt = new ObjectName("java.lang:type=Runtime");
            ObjectName os = new ObjectName("java.lang:type=OperatingSystem");
            String ebxVersion = cached != null && cached.ebxVersion() != null ? cached.ebxVersion() : ebxVersionFromLogs;
            String tomcat = cached == null ? null : cached.tomcatVersion();
            String java = cached == null ? null : cached.javaVersion();
            String vendor = cached == null ? null : cached.javaVendor();
            String osName = cached == null ? null : cached.os();
            Integer cpus = cached == null ? null : cached.cpus();
            Double ram = cached == null ? null : cached.machineRamMb();
            Long start = cached == null ? null : cached.startTime();
            String pid = cached == null ? null : cached.pid();
            String ebxHome = cached == null ? null : cached.ebxHome();
            String catalina = cached == null ? null : cached.catalinaBase();
            if (cached == null || at == null || System.currentTimeMillis() - at > 600_000) {
                tomcat = serverVersion(c, server(in));
                java = str(attr(c, rt, "SpecVersion"));
                String vmVersion = str(attr(c, rt, "VmVersion"));
                if (vmVersion != null) {
                    java = vmVersion;
                }
                vendor = str(attr(c, rt, "VmVendor"));
                osName = str(attr(c, os, "Name"));
                String osVersion = str(attr(c, os, "Version"));
                if (osName != null && osVersion != null) {
                    osName = osName + " " + osVersion;
                }
                Object n = attr(c, os, "AvailableProcessors");
                cpus = n instanceof Integer i ? i : null;
                Object total = attr(c, os, "TotalMemorySize");
                if (!(total instanceof Long)) {
                    total = attr(c, os, "TotalPhysicalMemorySize");
                }
                ram = total instanceof Long l ? l / MB : null;
                Object st = attr(c, rt, "StartTime");
                start = st instanceof Long l ? l : null;
                String name = str(attr(c, rt, "Name"));
                pid = name != null && name.contains("@") ? name.substring(0, name.indexOf('@')) : null;
                Properties sys = systemProperties(c);
                if (sys.getProperty("ebx.home") != null) {
                    ebxHome = sys.getProperty("ebx.home");
                }
                String v = sys.getProperty("ebx.version", sys.getProperty("ebx.product.version"));
                if (v != null) {
                    ebxVersion = v;
                }
                String base = server(in).baseDir(sys);
                if (base != null) {
                    catalina = base;
                }
                platformCachedAt.put(in.getId(), System.currentTimeMillis());
            }
            if (ebxVersion == null) {
                ebxVersion = ebxVersionFromLogs;
            }
            Object free = attr(c, os, "FreeMemorySize");
            if (!(free instanceof Long)) {
                free = attr(c, os, "FreePhysicalMemorySize");
            }
            Object load = attr(c, os, "SystemLoadAverage");
            CompositeData heap = (CompositeData) c.getAttribute(new ObjectName("java.lang:type=Memory"), "HeapMemoryUsage");
            long max = (Long) heap.get("max");
            Object up = attr(c, rt, "Uptime");
            Snapshot.Platform p = new Snapshot.Platform(ebxVersion, tomcat, java, vendor, osName, cpus, ram,
                    free instanceof Long l ? l / MB : null, max > 0 ? max / MB : null, ((Long) heap.get("used")) / MB,
                    ((Long) heap.get("committed")) / MB, start, up instanceof Long u ? u / 1000 : null, pid, ebxHome, catalina,
                    load instanceof Double d && d >= 0 ? d : null);
            platformCache.put(in.getId(), p);
            return p;
        } catch (Exception e) {
            return platformCache.get(in.getId());
        }
    }

    /** The JVM's system properties, read from the Runtime MBean (empty when they cannot be read). */
    static Properties systemProperties(MBeanServerConnection c) {
        Properties p = new Properties();
        try {
            Object props = c.getAttribute(new ObjectName("java.lang:type=Runtime"), "SystemProperties");
            if (props instanceof TabularData td) {
                for (Object row : td.values()) {
                    if (row instanceof CompositeData cd && cd.get("key") != null && cd.get("value") != null) {
                        p.setProperty(String.valueOf(cd.get("key")), String.valueOf(cd.get("value")));
                    }
                }
            }
        } catch (Exception ignored) {
            // read-only users may not see them
        }
        return p;
    }

    /** "Apache Tomcat/10.1.34", "JBoss EAP 8.0.0.GA" / "WildFly 36.0.1.Final", "Liberty 25.0.0.10", or null. */
    static String serverVersion(MBeanServerConnection c, AppServer server) {
        try {
            switch (server) {
                case TOMCAT -> {
                    return str(attr(c, "Catalina:type=Server", "serverInfo"));
                }
                case JBOSS -> {
                    Object name = attr(c, "jboss.as:management-root=server", "productName");
                    Object version = attr(c, "jboss.as:management-root=server", "productVersion");
                    if (version == null) {
                        version = attr(c, "jboss.as:management-root=server", "releaseVersion");
                    }
                    return name == null && version == null ? "JBoss" : (name == null ? "JBoss" : name) + (version == null ? "" : " " + version);
                }
                case LIBERTY -> {
                    Object version = attr(c, "WebSphere:feature=kernel,name=ServerInfo", "LibertyVersion");
                    return "Liberty" + (version == null ? "" : " " + version);
                }
                default -> {
                    return null;
                }
            }
        } catch (Exception e) {
            return null;
        }
    }

    /** Full edition: memory pools, collectors, classes, file handles, the server's requests, sessions and connection pools. */
    public Snapshot.JvmDetail detail(ObsConfig.Instance in) {
        JMXConnector conn = connectors.get(in.getId());
        if (!enabled(in) || conn == null) {
            return null;
        }
        try {
            MBeanServerConnection c = conn.getMBeanServerConnection();
            List<Snapshot.MemoryPool> pools = new ArrayList<>();
            for (ObjectName n : c.queryNames(new ObjectName("java.lang:type=MemoryPool,*"), null)) {
                Object u = attr(c, n, "Usage");
                if (u instanceof CompositeData cd) {
                    long used = (Long) cd.get("used");
                    long max = (Long) cd.get("max");
                    pools.add(new Snapshot.MemoryPool(n.getKeyProperty("name"), str(attr(c, n, "Type")), used / MB,
                            max > 0 ? max / MB : null, max > 0 ? 100d * used / max : null));
                }
            }
            List<Snapshot.Collector> gcs = new ArrayList<>();
            for (ObjectName n : c.queryNames(new ObjectName("java.lang:type=GarbageCollector,*"), null)) {
                Object cnt = attr(c, n, "CollectionCount");
                Object t = attr(c, n, "CollectionTime");
                gcs.add(new Snapshot.Collector(n.getKeyProperty("name"), cnt instanceof Long l ? l : null, t instanceof Long l2 ? l2 : null));
            }
            Object classes = attr(c, "java.lang:type=ClassLoading", "LoadedClassCount");
            Object peak = attr(c, "java.lang:type=Threading", "PeakThreadCount");
            Object daemon = attr(c, "java.lang:type=Threading", "DaemonThreadCount");
            Object open = attr(c, "java.lang:type=OperatingSystem", "OpenFileDescriptorCount");
            Object maxFd = attr(c, "java.lang:type=OperatingSystem", "MaxFileDescriptorCount");
            AppServer server = server(in);
            List<Snapshot.RequestStats> reqs = requests(c, server);
            Integer sessions = sessions(c, server);
            List<Snapshot.ConnectionPool> dsPools = connectionPools(c, server);
            return new Snapshot.JvmDetail(pools, gcs, classes instanceof Integer i ? i.longValue() : lng(classes),
                    peak instanceof Integer p ? p : null, daemon instanceof Integer d ? d : null, lng(open), lng(maxFd), reqs,
                    sessions, dsPools);
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Request counters per connector. Tomcat: GlobalRequestProcessor (times in ms). JBoss: the Undertow listeners
     * (times in ns, and only with statistics-enabled=true on the undertow subsystem). Liberty: the servlets of each
     * application, added up per application (monitor-1.0 feature; average response time in ns).
     */
    static List<Snapshot.RequestStats> requests(MBeanServerConnection c, AppServer server) {
        List<Snapshot.RequestStats> out = new ArrayList<>();
        switch (server) {
            case TOMCAT -> {
                for (ObjectName n : safeQuery(c, "Catalina:type=GlobalRequestProcessor,*")) {
                    out.add(new Snapshot.RequestStats(n.getKeyProperty("name"), lng(attr(c, n, "requestCount")),
                            lng(attr(c, n, "errorCount")), lng(attr(c, n, "processingTime")), lng(attr(c, n, "maxTime"))));
                }
            }
            case JBOSS -> {
                for (String kind : new String[] {"http-listener", "https-listener", "ajp-listener"}) {
                    for (ObjectName n : safeQuery(c, "jboss.as:subsystem=undertow,server=*," + kind + "=*")) {
                        Long count = lng(attr(c, n, "requestCount"));
                        if (count == null) {
                            continue;
                        }
                        out.add(new Snapshot.RequestStats(n.getKeyProperty(kind), count, lng(attr(c, n, "errorCount")),
                                nanosToMs(lng(attr(c, n, "processingTime"))), nanosToMs(lng(attr(c, n, "maxProcessingTime")))));
                    }
                }
            }
            case LIBERTY -> {
                Map<String, long[]> byApp = new TreeMap<>();
                Map<String, Double> totalNs = new HashMap<>();
                for (ObjectName n : safeQuery(c, "WebSphere:type=ServletStats,*")) {
                    Long count = lng(attr(c, n, "RequestCount"));
                    if (count == null) {
                        continue;
                    }
                    Object app = attr(c, n, "AppName");
                    String key = app != null ? app.toString() : String.valueOf(n.getKeyProperty("name")).replaceAll("\\..*$", "");
                    byApp.computeIfAbsent(key, k -> new long[1])[0] += count;
                    Object avg = attr(c, n, "ResponseTime");
                    if (avg instanceof Number a && a.doubleValue() > 0) {
                        totalNs.merge(key, a.doubleValue() * count, Double::sum);
                    }
                }
                byApp.forEach((app, count) -> out.add(new Snapshot.RequestStats(app, count[0], null,
                        totalNs.containsKey(app) ? Math.round(totalNs.get(app) / 1_000_000d) : null, null)));
            }
            default -> { }
        }
        return out;
    }

    /** Active HTTP sessions over all applications, or null when the server shows none. */
    static Integer sessions(MBeanServerConnection c, AppServer server) {
        String pattern;
        String attribute;
        switch (server) {
            case TOMCAT -> { pattern = "Catalina:type=Manager,*"; attribute = "activeSessions"; }
            case JBOSS -> { pattern = "jboss.as:subsystem=undertow,*"; attribute = "activeSessions"; }
            case LIBERTY -> { pattern = "WebSphere:type=SessionStats,*"; attribute = "LiveCount"; }
            default -> { return null; }
        }
        int total = 0;
        boolean any = false;
        for (ObjectName n : safeQuery(c, pattern)) {
            if (server == AppServer.JBOSS && n.getKeyProperty("deployment") == null) {
                continue;
            }
            Object a = attr(c, n, attribute);
            if (a instanceof Number num) {
                total += num.intValue();
                any = true;
            }
        }
        return any ? total : null;
    }

    /**
     * Database connection pools: in use, idle and maximum. Tomcat: its DataSource MBeans. JBoss: the datasources
     * subsystem's pool statistics (statistics-enabled=true). Liberty: ConnectionPoolStats (monitor-1.0; no maximum).
     */
    static List<Snapshot.ConnectionPool> connectionPools(MBeanServerConnection c, AppServer server) {
        List<Snapshot.ConnectionPool> out = new ArrayList<>();
        switch (server) {
            case TOMCAT -> {
                // the same safe reading as the connections panel: never starts a pool
                for (NamedPool p : tomcatPools(c)) {
                    if (p.pool().active() != null || p.pool().max() != null) {
                        out.add(new Snapshot.ConnectionPool(p.name(), p.pool().active(), p.pool().idle(), p.pool().max()));
                    }
                }
            }
            case JBOSS -> {
                for (String kind : new String[] {"data-source", "xa-data-source"}) {
                    for (ObjectName n : safeQuery(c, "jboss.as:subsystem=datasources," + kind + "=*,statistics=pool")) {
                        Integer inUse = integer(attr(c, n, "InUseCount"));
                        Integer available = integer(attr(c, n, "AvailableCount"));
                        if (inUse == null && available == null) {
                            continue;
                        }
                        out.add(new Snapshot.ConnectionPool(n.getKeyProperty(kind), inUse, integer(attr(c, n, "IdleCount")),
                                inUse != null && available != null ? inUse + available : null));
                    }
                }
            }
            case LIBERTY -> {
                for (ObjectName n : safeQuery(c, "WebSphere:type=ConnectionPoolStats,*")) {
                    Integer managed = integer(attr(c, n, "ManagedConnectionCount"));
                    Integer free = integer(attr(c, n, "FreeConnectionCount"));
                    if (managed == null) {
                        continue;
                    }
                    out.add(new Snapshot.ConnectionPool(String.valueOf(n.getKeyProperty("name")).replace("\"", ""),
                            free == null ? managed : Math.max(0, managed - free), free, null));
                }
            }
            default -> { }
        }
        return out;
    }

    /** A connection pool of the application server, with the database address and user it signs in with (when said). */
    public record NamedPool(String name, Snapshot.Pool pool, String url, String user) { }

    /** What the pools said: the pools, or why none are given (slow: no answer in time; waiting: an earlier read still runs). */
    public record PoolRead(List<NamedPool> pools, String problem) { }

    /** Longest wait for the pools of one environment: a read over JMX cannot be cancelled, so it must not hold the check. */
    static final Duration POOLS_TIMEOUT = Duration.ofSeconds(5);
    /** After a read without answer, the pools of that environment are not read again for this long. */
    static final Duration POOLS_BACK_OFF = Duration.ofMinutes(15);
    private final ExecutorService poolReaders = new ThreadPoolExecutor(0, 4, 60, TimeUnit.SECONDS, new SynchronousQueue<>(), r -> {
        Thread t = new Thread(r, "obs-jmx-pools");
        t.setDaemon(true);
        return t;
    });
    private final Map<String, Future<List<NamedPool>>> poolReads = new ConcurrentHashMap<>();
    private final Map<String, Long> poolsBackOff = new ConcurrentHashMap<>();

    /**
     * The connection pools of the application server and how they are set, for the connections panel (both editions),
     * within {@link #POOLS_TIMEOUT}: a pool whose own lock is held (one busy opening connections to a database that does
     * not answer) blocks the server's answer, and that must never hold up the check of the environment. After a read
     * without answer the pools are left alone for {@link #POOLS_BACK_OFF}. Tomcat: the DataSource MBeans (DBCP, or the
     * Tomcat JDBC pool). JBoss: the datasources, their pool statistics and settings. Liberty: ConnectionPoolStats (counts
     * only). Empty when JMX is off, not connected or shows none.
     */
    public PoolRead dataSourcePools(ObsConfig.Instance in) {
        if (!enabled(in) || connectors.get(in.getId()) == null) {
            return new PoolRead(List.of(), null);
        }
        Duration limit = in.getTimeout() != null && in.getTimeout().compareTo(POOLS_TIMEOUT) < 0 ? in.getTimeout() : POOLS_TIMEOUT;
        return readWithin(in.getId(), in.logTag(), limit, () -> readPools(in));
    }

    /** One read of the pools within the limit, or none (see {@link #dataSourcePools}); a read without answer backs off. */
    PoolRead readWithin(String id, String tag, Duration limit, Callable<List<NamedPool>> read) {
        Future<List<NamedPool>> earlier = poolReads.get(id);
        if (earlier != null && !earlier.isDone()) {
            return new PoolRead(List.of(), "waiting");
        }
        Long until = poolsBackOff.get(id);
        if (until != null && System.currentTimeMillis() < until) {
            return new PoolRead(List.of(), "slow");
        }
        Future<List<NamedPool>> f;
        try {
            f = poolReaders.submit(read);
        } catch (RejectedExecutionException full) {
            return new PoolRead(List.of(), "waiting");
        }
        poolReads.put(id, f);
        try {
            return new PoolRead(f.get(limit.toMillis(), TimeUnit.MILLISECONDS), null);
        } catch (TimeoutException e) {
            f.cancel(true);
            poolsBackOff.put(id, System.currentTimeMillis() + POOLS_BACK_OFF.toMillis());
            LOG.warn("{} The connection pools of the application server gave no answer over JMX within {} s (a pool may be busy opening "
                    + "connections); they are read again in {} min.", tag, limit.toSeconds(), POOLS_BACK_OFF.toMinutes());
            return new PoolRead(List.of(), "slow");
        } catch (Exception e) {
            return new PoolRead(List.of(), null);
        }
    }

    private List<NamedPool> readPools(ObsConfig.Instance in) throws Exception {
        MBeanServerConnection c = connection(in);
        AppServer server = server(in);
        if (server == AppServer.TOMCAT) {
            return tomcatPools(c);
        }
        if (server == AppServer.JBOSS) {
            return jbossPools(c);
        }
        List<NamedPool> out = new ArrayList<>();
        for (Snapshot.ConnectionPool p : connectionPools(c, server)) {
            out.add(new NamedPool(p.name(), new Snapshot.Pool(p.active(), p.idle(), p.max(), null, null, null, null, null), null, null));
        }
        return out;
    }

    /**
     * Tomcat's pools, read without ever starting one: the counters of a Tomcat JDBC pool (org.apache.tomcat.jdbc.pool)
     * are read from its own tomcat.jdbc MBean, which exists only once the pool runs, because asking its DataSource for
     * them would create the pool and open its connections. DBCP gives its counters without that. Other pool classes are
     * only listed by name.
     */
    static List<NamedPool> tomcatPools(MBeanServerConnection c) {
        List<NamedPool> out = new ArrayList<>();
        Map<String, ObjectName> running = new HashMap<>();
        for (ObjectName n : safeQuery(c, "tomcat.jdbc:*")) {
            String nm = n.getKeyProperty("name");
            if (nm != null && "ConnectionPool".equals(n.getKeyProperty("type"))) {
                running.put(nm.replace("\"", ""), n);
            }
        }
        for (ObjectName n : safeQuery(c, "Catalina:type=DataSource,*")) {
            String nm = n.getKeyProperty("name");
            String name = nm == null ? n.getKeyProperty("context") : nm.replace("\"", "");
            // which pool it is, from what the MBean describes (never by asking it for a value): Tomcat's MBean class is often
            // its generic model MBean, so the attribute names tell: DBCP has maxTotal, the Tomcat JDBC pool fairQueue
            String cls = className(c, n);
            Set<String> names = attributeNames(c, n);
            boolean tomcatJdbc = names.contains("fairqueue") || names.contains("jdbcinterceptors") || cls != null && cls.contains(".jdbc.pool.");
            boolean dbcp = !tomcatJdbc && (names.contains("maxtotal") || cls != null && cls.contains(".dbcp"));
            if (!dbcp && !tomcatJdbc) {
                out.add(new NamedPool(name, new Snapshot.Pool(null, null, null, null, null, null, null, null), null, null));
                continue;
            }
            // the settings, and the counters of a DBCP pool, in one call (a Tomcat JDBC pool is never asked for its counters)
            List<String> wanted = new ArrayList<>(List.of("maxTotal", "maxActive", "minIdle", "maxIdle", "maxWaitMillis", "maxWait", "testOnBorrow",
                    "testWhileIdle", "testOnConnect", "timeBetweenEvictionRunsMillis", "url", "username"));
            if (dbcp) {
                wanted.addAll(List.of("numActive", "numIdle"));
            }
            Map<String, Object> a = new HashMap<>();
            List<String> both = new ArrayList<>();
            wanted.forEach(x -> {
                both.add(x);
                both.add(cap(x));
            });
            attributes(c, n, both.toArray(new String[0])).forEach((k, v) -> a.putIfAbsent(Character.toLowerCase(k.charAt(0)) + k.substring(1), v));
            Integer active = integer(a.get("numActive"));
            Integer idle = integer(a.get("numIdle"));
            if (tomcatJdbc && running.containsKey(name)) {
                Map<String, Object> r = attributes(c, running.get(name), "Active", "Idle");
                active = integer(r.get("Active"));
                idle = integer(r.get("Idle"));
            }
            // testOnBorrow without a validation query still tests (JDBC 4 isValid)
            boolean validates = Boolean.TRUE.equals(a.get("testOnBorrow")) || Boolean.TRUE.equals(a.get("testWhileIdle"))
                    || Boolean.TRUE.equals(a.get("testOnConnect"));
            Object evict = a.get("timeBetweenEvictionRunsMillis");
            Object max = a.get("maxTotal") != null ? a.get("maxTotal") : a.get("maxActive");
            Object wait = a.get("maxWaitMillis") != null ? a.get("maxWaitMillis") : a.get("maxWait");
            out.add(new NamedPool(name, new Snapshot.Pool(active, idle, integer(max), integer(a.get("minIdle")), integer(a.get("maxIdle")), lng(wait), validates,
                    evict instanceof Number e ? e.longValue() > 0 : null), str(a.get("url")), str(a.get("username"))));
        }
        return out;
    }

    private static String cap(String name) {
        return Character.toUpperCase(name.charAt(0)) + name.substring(1);
    }

    /** The attribute names an MBean describes, in lower case (read from its description only). */
    private static Set<String> attributeNames(MBeanServerConnection c, ObjectName n) {
        Set<String> out = new HashSet<>();
        try {
            for (MBeanAttributeInfo a : c.getMBeanInfo(n).getAttributes()) {
                out.add(a.getName().toLowerCase(Locale.ROOT));
            }
        } catch (Exception e) {
            // nothing described: nothing read
        }
        return out;
    }

    /** The class of the object behind an MBean (Tomcat's MBeans name the pool class they wrap), or null. */
    private static String className(MBeanServerConnection c, ObjectName n) {
        try {
            return c.getMBeanInfo(n).getClassName();
        } catch (Exception e) {
            return null;
        }
    }

    static List<NamedPool> jbossPools(MBeanServerConnection c) {
        List<NamedPool> out = new ArrayList<>();
        for (String kind : new String[] {"data-source", "xa-data-source"}) {
            for (ObjectName n : safeQuery(c, "jboss.as:subsystem=datasources," + kind + "=*")) {
                if (n.getKeyProperty("statistics") != null) {
                    continue;
                }
                String name = n.getKeyProperty(kind);
                Integer inUse = null;
                Integer idle = null;
                for (ObjectName st : safeQuery(c, "jboss.as:subsystem=datasources," + kind + "=" + name + ",statistics=pool")) {
                    inUse = integer(attr(c, st, "InUseCount"));
                    idle = integer(attr(c, st, "IdleCount"));
                }
                Object timeout = attr(c, n, "blockingTimeoutWaitMillis");
                Object idleMin = attr(c, n, "idleTimeoutMinutes");
                boolean validates = Boolean.TRUE.equals(attr(c, n, "validateOnMatch")) || Boolean.TRUE.equals(attr(c, n, "backgroundValidation"));
                Object jndi = attr(c, n, "jndiName");
                out.add(new NamedPool(jndi instanceof String j && !j.isBlank() ? j : name,
                        new Snapshot.Pool(inUse, idle, integer(attr(c, n, "maxPoolSize")), integer(attr(c, n, "minPoolSize")), null,
                                // JBoss waits 30 s by default when it is not set
                                timeout instanceof Number t ? t.longValue() : 30_000L, validates, idleMin instanceof Number m ? m.longValue() > 0 : Boolean.TRUE),
                        str(attr(c, n, "connectionUrl")), str(attr(c, n, "userName"))));
            }
        }
        return out;
    }

    private static Long nanosToMs(Long ns) {
        return ns == null ? null : ns / 1_000_000L;
    }

    private static Integer integer(Object o) {
        return o instanceof Number n ? n.intValue() : null;
    }

    private static Set<ObjectName> safeQuery(MBeanServerConnection c, String pattern) {
        try {
            return c.queryNames(new ObjectName(pattern), null);
        } catch (Exception e) {
            return Set.of();
        }
    }

    private static Object attr(MBeanServerConnection c, String name, String attribute) {
        try {
            return attr(c, new ObjectName(name), attribute);
        } catch (Exception e) {
            return null;
        }
    }

    private static Object attr(MBeanServerConnection c, ObjectName name, String attribute) {
        try {
            return c.getAttribute(name, attribute);
        } catch (Exception e) {
            return null;
        }
    }

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }

    private static Long lng(Object o) {
        return o instanceof Number n ? n.longValue() : null;
    }

    private MBeanServerConnection connection(ObsConfig.Instance in) throws Exception {
        synchronized (connectLocks.computeIfAbsent(in.getId(), k -> new Object())) {
            return openConnection(in);
        }
    }

    /** What the JMX connection of an environment is opened with: when it changes, the connection is opened again. */
    static String address(ObsConfig.Instance in) {
        ObsConfig.Jmx j = in.getJmx();
        String logDir = in.getServer() == null ? null : in.getServer().getLogDir();
        return j.isLocal() + "|" + j.serviceUrl() + "|" + j.getUser() + "|" + j.getClientJar() + "|" + j.getLocalMatch() + "|"
                + j.getLocalHttpPort() + "|" + logDir;
    }

    private MBeanServerConnection openConnection(ObsConfig.Instance in) throws Exception {
        String address = address(in);
        if (connectors.containsKey(in.getId()) && !address.equals(addresses.get(in.getId()))) {
            drop(in.getId());   // its address changed in the settings
        }
        JMXConnector existing = connectors.get(in.getId());
        if (existing != null) {
            try {
                MBeanServerConnection c = existing.getMBeanServerConnection();
                c.getMBeanCount();
                return c;
            } catch (Exception stale) {
                drop(in.getId());
            }
        }
        ObsConfig.Jmx j = in.getJmx();
        Duration timeout = in.getTimeout() == null ? Duration.ofSeconds(10) : in.getTimeout();
        JMXConnector connector;
        String how;
        String libertyAddress = j.isLocal() && j.serviceUrl() == null ? libertyLocalAddress(in) : null;
        JMXConnector viaLiberty = null;
        if (libertyAddress != null) {
            try {
                viaLiberty = connect(libertyAddress, Map.of(), timeout);
            } catch (Exception e) {
                LOG.debug("Liberty local connector of {} did not answer ({}); trying attach", in.getId(), rootMessage(e));
            }
        }
        if (viaLiberty != null) {
            connector = viaLiberty;
            how = "Liberty local connector";
        } else if (!j.isLocal()) {
            connector = connect(j.serviceUrl(), credentials(j), timeout);
            how = j.serviceUrl();
        } else if (j.serviceUrl() != null) {
            // local mode with a JMX port as well: try the port first, then attach like VisualVM
            JMXConnector viaPort = null;
            Exception portError = null;
            try {
                viaPort = connect(j.serviceUrl(), credentials(j), timeout);
            } catch (Exception e) {
                portError = e;
            }
            if (viaPort != null) {
                connector = viaPort;
                how = j.serviceUrl();
            } else {
                try {
                    connector = connect(() -> locator.connectorAddress(j.getLocalMatch(), j.getLocalHttpPort()), Map.of(), timeout);
                    how = "local attach (JMX port " + j.getPort() + " did not answer)";
                } catch (Exception attachError) {
                    throw new IllegalStateException("JMX port: " + rootMessage(portError) + "; local attach: " + rootMessage(attachError));
                }
            }
        } else {
            connector = connect(() -> locator.connectorAddress(j.getLocalMatch(), j.getLocalHttpPort()), Map.of(), timeout);
            how = "local attach";
        }
        addresses.put(in.getId(), address);
        JMXConnector replaced = connectors.put(in.getId(), connector);
        if (replaced != null && replaced != connector) {
            closeQuietly(replaced);
        }
        MBeanServerConnection mbs = connector.getMBeanServerConnection();
        AppServer found = AppServer.fromMBeans(mbs);
        if (found != null) {
            detected.put(in.getId(), found);
        }
        LOG.info("JMX connected to {} ({}{})", in.getId(), how, found == null ? "" : ", " + found.label());
        return mbs;
    }

    /**
     * Liberty with the localConnector-1.0 feature writes its JMX address to logs/state/com.ibm.ws.jmx.local.address.
     * Reading it works whatever Java runs Liberty (an IBM Semeru / OpenJ9 JVM cannot be attached to from HotSpot).
     * Looked for under the server log folder and the jmx.local-match folder. Null when there is no such file.
     */
    static String libertyLocalAddress(ObsConfig.Instance in) {
        AppServer set = in.getServer() == null ? null : AppServer.of(in.getServer().effectiveType());
        if (set != null && set != AppServer.LIBERTY) {
            return null;
        }
        List<Path> candidates = new ArrayList<>();
        String logDir = in.getServer() == null ? null : in.getServer().getLogDir();
        String match = in.getJmx() == null ? null : in.getJmx().getLocalMatch();
        try {
            if (logDir != null && !logDir.isBlank()) {
                candidates.add(Path.of(logDir.trim(), "state", "com.ibm.ws.jmx.local.address"));
            }
            if (match != null && !match.isBlank() && !match.trim().chars().allMatch(Character::isDigit)) {
                Path m = Path.of(match.trim());
                candidates.add(m.resolve("logs").resolve("state").resolve("com.ibm.ws.jmx.local.address"));
                candidates.add(m.resolve("state").resolve("com.ibm.ws.jmx.local.address"));
                candidates.add(m);
            }
        } catch (Exception badPath) {
            return null;
        }
        for (Path f : candidates) {
            try {
                if (Files.isRegularFile(f) && f.getFileName().toString().equals("com.ibm.ws.jmx.local.address")) {
                    String address = Files.readString(f).trim();
                    if (address.startsWith("service:jmx:")) {
                        return address;
                    }
                }
            } catch (Exception ignored) {
                // not readable: try the next one
            }
        }
        return null;
    }

    private Map<String, Object> credentials(ObsConfig.Jmx j) {
        Map<String, Object> env = new HashMap<>();
        ClassLoader loader = clientLoader(j.getClientJar());
        if (loader != null) {
            env.put(JMXConnectorFactory.PROTOCOL_PROVIDER_CLASS_LOADER, loader);
        }
        if (j.getUser() != null && !j.getUser().isBlank()) {
            String pwd = secrets.resolve(j.getPassword());
            env.put(JMXConnector.CREDENTIALS, new String[] {j.getUser(), pwd == null ? "" : pwd});
        }
        return env;
    }

    private static String rootMessage(Throwable e) {
        if (e == null) {
            return "not tried";
        }
        Throwable t = e;
        while (t.getCause() != null && t.getCause() != t) {
            t = t.getCause();
        }
        return t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
    }

    /**
     * A class loader over the server's JMX client jar (jmx.client-jar), for a protocol Java does not include:
     * JBoss EAP / WildFly's service:jmx:remote+http://host:9990 needs JBOSS_HOME/bin/client/jboss-client.jar.
     */
    private ClassLoader clientLoader(String jar) {
        if (jar == null || jar.isBlank()) {
            return null;
        }
        String path = jar.trim();
        // only the JBoss / WildFly client is loaded into this service (ConnectionRules)
        String refused = ConnectionRules.clientJarProblem(path);
        if (refused != null) {
            throw new IllegalStateException(refused);
        }
        return clientLoaders.computeIfAbsent(path, p -> {
            Path f = Path.of(p);
            try {
                return new URLClassLoader(new URL[] {f.toUri().toURL()}, JmxProbe.class.getClassLoader());
            } catch (MalformedURLException e) {
                throw new IllegalStateException("JMX client jar: " + e.getMessage());
            }
        });
    }

    private JMXConnector connect(String address, Map<String, ?> env, Duration timeout) throws Exception {
        return connect(() -> address, env, timeout);
    }

    /**
     * Connects within the timeout. The address is found inside it too: for local attach that means attaching to the
     * Java processes of this machine, which can block when one of them does not answer (stopping, suspended).
     */
    JMXConnector connect(Callable<String> address, Map<String, ?> env, Duration timeout) throws Exception {
        Object loader = env.get(JMXConnectorFactory.PROTOCOL_PROVIDER_CLASS_LOADER);
        // set once by whoever is first: the connect handing its connector over, or the caller giving up waiting
        AtomicBoolean settled = new AtomicBoolean();
        Future<JMXConnector> f;
        try {
            f = connectPool.submit(() -> {
                JMXServiceURL url = new JMXServiceURL(address.call());
                Thread t = Thread.currentThread();
                ClassLoader before = t.getContextClassLoader();
                if (loader instanceof ClassLoader cl) {
                    t.setContextClassLoader(cl);   // the client's own classes are found through it while connecting
                }
                JMXConnector c;
                try {
                    c = open(url, env);
                } finally {
                    t.setContextClassLoader(before);
                }
                if (!settled.compareAndSet(false, true)) {
                    closeQuietly(c);   // connected after the caller gave up (connect ignores interrupts): nobody else would close it
                }
                return c;
            });
        } catch (RejectedExecutionException full) {
            throw new IllegalStateException(MAX_CONNECTING + " JMX connections are still waiting for an answer; not trying another one now "
                    + "(restart the EBX servers that stopped answering, or this service)");
        }
        try {
            return f.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException | InterruptedException e) {
            giveUp(f, settled);
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
                throw e;
            }
            throw new IllegalStateException("no answer within " + timeout.toSeconds() + " s (JMX connection or local attach)");
        } catch (ExecutionException e) {
            throw e.getCause() instanceof Exception ex ? ex : e;
        }
    }

    /** Stops waiting for a connect; a connector it handed over just now is closed. */
    private static void giveUp(Future<JMXConnector> f, AtomicBoolean settled) {
        if (settled.compareAndSet(false, true)) {
            f.cancel(true);
            return;
        }
        try {
            closeQuietly(f.get(1, TimeUnit.SECONDS));
        } catch (Exception ignored) {
            // it ended without a connector
        }
    }

    /** Opens a JMX connection (tests replace it). */
    JMXConnector open(JMXServiceURL url, Map<String, ?> env) throws IOException {
        return JMXConnectorFactory.connect(url, env);
    }

    private static void closeQuietly(JMXConnector c) {
        if (c != null) {
            try {
                c.close();
            } catch (Exception ignored) {
                // already broken
            }
        }
    }

    /** Forgets an environment removed from the settings: closes its JMX connection and drops what was kept for it. */
    public void forget(String id) {
        drop(id);
        connectLocks.remove(id);
        for (Map<String, ?> m : List.of(previous, lastDeadlock, lastDeadlockScan, deadlockNotChecked, lastThreads, lastThreadScan, watches,
                platformCache, platformCachedAt, detected, poolsBackOff)) {
            m.remove(id);
        }
        Future<List<NamedPool>> f = poolReads.remove(id);
        if (f != null) {
            f.cancel(true);
        }
    }

    /** Closes the JMX connection of an environment (a check stuck on it then gets an error and ends). */
    public void reset(String id) {
        drop(id);
    }

    private void drop(String id) {
        addresses.remove(id);
        closeQuietly(connectors.remove(id));
    }
}
