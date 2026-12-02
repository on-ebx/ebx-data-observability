package com.on.ebx.observability.collect;

import com.on.ebx.observability.config.ConnectionRules;
import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.config.SecretResolver;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.net.MalformedURLException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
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
import javax.management.MBeanServerConnection;
import javax.management.ObjectName;
import javax.management.openmbean.CompositeData;
import javax.management.openmbean.TabularData;
import javax.management.remote.JMXConnector;
import javax.management.remote.JMXConnectorFactory;
import javax.management.remote.JMXServiceURL;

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
    private final Map<String, Prev> previous = new ConcurrentHashMap<>();
    private final Map<String, Integer> lastDeadlock = new ConcurrentHashMap<>();
    private final Map<String, Long> lastDeadlockScan = new ConcurrentHashMap<>();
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
            } catch (Exception e) {
                // a JMX user with "readonly" access may not call operations; deadlock detection is then skipped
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
                for (ObjectName n : safeQuery(c, "Catalina:type=DataSource,*")) {
                    Object active = attr(c, n, "numActive");
                    Object idle = attr(c, n, "numIdle");
                    Object max = attr(c, n, "maxTotal");
                    if (max == null) {
                        max = attr(c, n, "maxActive");
                    }
                    if (active != null || max != null) {
                        String nm = n.getKeyProperty("name");
                        out.add(new Snapshot.ConnectionPool(nm == null ? n.getKeyProperty("context") : nm.replace("\"", ""),
                                active instanceof Integer i ? i : null, idle instanceof Integer i2 ? i2 : null, max instanceof Integer i3 ? i3 : null));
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
        connectors.put(in.getId(), connector);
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
    private JMXConnector connect(Callable<String> address, Map<String, ?> env, Duration timeout) throws Exception {
        Object loader = env.get(JMXConnectorFactory.PROTOCOL_PROVIDER_CLASS_LOADER);
        Future<JMXConnector> f;
        try {
            f = connectPool.submit(() -> {
                JMXServiceURL url = new JMXServiceURL(address.call());
                Thread t = Thread.currentThread();
                ClassLoader before = t.getContextClassLoader();
                if (loader instanceof ClassLoader cl) {
                    t.setContextClassLoader(cl);   // the client's own classes are found through it while connecting
                }
                try {
                    return JMXConnectorFactory.connect(url, env);
                } finally {
                    t.setContextClassLoader(before);
                }
            });
        } catch (RejectedExecutionException full) {
            throw new IllegalStateException(MAX_CONNECTING + " JMX connections are still waiting for an answer; not trying another one now "
                    + "(restart the EBX servers that stopped answering, or this service)");
        }
        try {
            return f.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            f.cancel(true);
            throw new IllegalStateException("no answer within " + timeout.toSeconds() + " s (JMX connection or local attach)");
        } catch (ExecutionException e) {
            throw e.getCause() instanceof Exception ex ? ex : e;
        }
    }

    /** Closes the JMX connection of an environment (a check stuck on it then gets an error and ends). */
    public void reset(String id) {
        drop(id);
    }

    private void drop(String id) {
        JMXConnector c = connectors.remove(id);
        if (c != null) {
            try {
                c.close();
            } catch (Exception ignored) {
                // already broken
            }
        }
    }
}
