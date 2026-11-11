package com.on.ebx.observability.collect;

import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.config.SecretResolver;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import javax.management.MBeanServerConnection;
import javax.management.ObjectName;
import javax.management.openmbean.CompositeData;
import javax.management.remote.JMXConnector;
import javax.management.remote.JMXConnectorFactory;
import javax.management.remote.JMXServiceURL;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * Reads the JVM and Tomcat of an EBX environment over remote JMX:
 * heap and old generation after GC, GC time, threads and deadlocks,
 * CPU, uptime (restart detection) and the Tomcat connector thread pool.
 * Read-only: no MBean operation that changes state is invoked.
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
    private final ExecutorService connectPool = Executors.newCachedThreadPool(r -> {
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
            return collect(in.getId(), c);
        } catch (Exception e) {
            drop(in.getId());
            String msg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
            return Snapshot.Jvm.error("JMX: " + e.getClass().getSimpleName() + ": " + msg);
        }
    }

    private Snapshot.Jvm collect(String id, MBeanServerConnection c) throws Exception {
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

        Integer busy = null;
        Integer maxThreads = null;
        try {
            for (ObjectName pool : c.queryNames(new ObjectName("Catalina:type=ThreadPool,*"), null)) {
                Object b = c.getAttribute(pool, "currentThreadsBusy");
                Object mx = c.getAttribute(pool, "maxThreads");
                if (b instanceof Integer bi) {
                    busy = (busy == null ? 0 : busy) + bi;
                }
                if (mx instanceof Integer mi && mi > 0) {
                    maxThreads = (maxThreads == null ? 0 : maxThreads) + mi;
                }
            }
        } catch (Exception ignored) {
            // not a Tomcat JVM
        }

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
                tomcat = str(attr(c, "Catalina:type=Server", "serverInfo"));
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
                Object props = attr(c, rt, "SystemProperties");
                if (props instanceof javax.management.openmbean.TabularData td) {
                    for (Object row : td.values()) {
                        if (row instanceof CompositeData cd) {
                            String k = String.valueOf(cd.get("key"));
                            String v = String.valueOf(cd.get("value"));
                            if (k.equals("ebx.home")) {
                                ebxHome = v;
                            } else if (k.equals("catalina.base")) {
                                catalina = v;
                            } else if (k.equals("ebx.version") || k.equals("ebx.product.version")) {
                                ebxVersion = v;
                            }
                        }
                    }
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

    /** Full edition: memory pools, collectors, classes, file handles, Tomcat requests, sessions and connection pools. */
    public Snapshot.JvmDetail detail(ObsConfig.Instance in) {
        JMXConnector conn = connectors.get(in.getId());
        if (!enabled(in) || conn == null) {
            return null;
        }
        try {
            MBeanServerConnection c = conn.getMBeanServerConnection();
            java.util.List<Snapshot.MemoryPool> pools = new java.util.ArrayList<>();
            for (ObjectName n : c.queryNames(new ObjectName("java.lang:type=MemoryPool,*"), null)) {
                Object u = attr(c, n, "Usage");
                if (u instanceof CompositeData cd) {
                    long used = (Long) cd.get("used");
                    long max = (Long) cd.get("max");
                    pools.add(new Snapshot.MemoryPool(n.getKeyProperty("name"), str(attr(c, n, "Type")), used / MB,
                            max > 0 ? max / MB : null, max > 0 ? 100d * used / max : null));
                }
            }
            java.util.List<Snapshot.Collector> gcs = new java.util.ArrayList<>();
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
            java.util.List<Snapshot.RequestStats> reqs = new java.util.ArrayList<>();
            for (ObjectName n : safeQuery(c, "Catalina:type=GlobalRequestProcessor,*")) {
                reqs.add(new Snapshot.RequestStats(n.getKeyProperty("name"), lng(attr(c, n, "requestCount")),
                        lng(attr(c, n, "errorCount")), lng(attr(c, n, "processingTime")), lng(attr(c, n, "maxTime"))));
            }
            int sessions = 0;
            boolean anySession = false;
            for (ObjectName n : safeQuery(c, "Catalina:type=Manager,*")) {
                Object a = attr(c, n, "activeSessions");
                if (a instanceof Integer i) {
                    sessions += i;
                    anySession = true;
                }
            }
            java.util.List<Snapshot.ConnectionPool> dsPools = new java.util.ArrayList<>();
            for (ObjectName n : safeQuery(c, "Catalina:type=DataSource,*")) {
                Object active = attr(c, n, "numActive");
                Object idle = attr(c, n, "numIdle");
                Object max = attr(c, n, "maxTotal");
                if (max == null) {
                    max = attr(c, n, "maxActive");
                }
                if (active != null || max != null) {
                    String nm = n.getKeyProperty("name");
                    dsPools.add(new Snapshot.ConnectionPool(nm == null ? n.getKeyProperty("context") : nm.replace("\"", ""),
                            active instanceof Integer i ? i : null, idle instanceof Integer i2 ? i2 : null, max instanceof Integer i3 ? i3 : null));
                }
            }
            return new Snapshot.JvmDetail(pools, gcs, classes instanceof Integer i ? i.longValue() : lng(classes),
                    peak instanceof Integer p ? p : null, daemon instanceof Integer d ? d : null, lng(open), lng(maxFd), reqs,
                    anySession ? sessions : null, dsPools);
        } catch (Exception e) {
            return null;
        }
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
        if (!j.isLocal()) {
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
                    connector = connect(locator.connectorAddress(j.getLocalMatch(), j.getLocalHttpPort()), Map.of(), timeout);
                    how = "local attach (JMX port " + j.getPort() + " did not answer)";
                } catch (Exception attachError) {
                    throw new IllegalStateException("JMX port: " + rootMessage(portError) + "; local attach: " + rootMessage(attachError));
                }
            }
        } else {
            connector = connect(locator.connectorAddress(j.getLocalMatch(), j.getLocalHttpPort()), Map.of(), timeout);
            how = "local attach";
        }
        connectors.put(in.getId(), connector);
        LOG.info("JMX connected to {} ({})", in.getId(), how);
        return connector.getMBeanServerConnection();
    }

    private Map<String, Object> credentials(ObsConfig.Jmx j) {
        Map<String, Object> env = new HashMap<>();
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

    private JMXConnector connect(String address, Map<String, ?> env, Duration timeout) throws Exception {
        JMXServiceURL url = new JMXServiceURL(address);
        Future<JMXConnector> f = connectPool.submit(() -> JMXConnectorFactory.connect(url, env));
        try {
            return f.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (java.util.concurrent.TimeoutException e) {
            f.cancel(true);
            throw new IllegalStateException("no answer from " + address + " within " + timeout.toSeconds() + " s");
        } catch (java.util.concurrent.ExecutionException e) {
            throw e.getCause() instanceof Exception ex ? ex : e;
        }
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
