package com.on.ebx.observability.collect;

import com.on.ebx.observability.config.ObsConfig;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Latest collected state of one EBX environment. */
public class Snapshot {

    public record Health(String status, int httpStatus, long latencyMs, String error) { }

    public record Database(String status, String product, long latencyMs, String error) { }


    /** The EBX user signing in to the data service (Test button only). */
    public record SignIn(String status, long latencyMs, String error) { }

    public record Logs(boolean enabled, int errors, int warnings, int ignored, Long heartbeatMs, String lastError) { }

    /**
     * One watched table. label: the table's name as people know it (its EBX label, kept when the table was picked), else
     * the last part of its path; the path itself (table) is for administrators.
     */
    public record TableCheck(String subject, String dataspace, String dataset, String table, Long rows, Long ageSeconds,
                             boolean ageApproximate, Long freshnessLimitSeconds, Double baseline, String status, String error, String label) {

        public TableCheck {
            if (label == null || label.isBlank()) {
                label = ObsConfig.Check.lastPart(table);
            }
        }

        /** Without a label: the last part of the path is shown. */
        public TableCheck(String subject, String dataspace, String dataset, String table, Long rows, Long ageSeconds,
                          boolean ageApproximate, Long freshnessLimitSeconds, Double baseline, String status, String error) {
            this(subject, dataspace, dataset, table, rows, ageSeconds, ageApproximate, freshnessLimitSeconds, baseline, status, error, null);
        }
    }

    /**
     * JVM of the application server that runs EBX, read over JMX. Sizes in MB, percentages 0-100. tomcatBusyThreads and
     * tomcatMaxThreads are the server's request threads, whichever server it is (the names stay for existing dashboards).
     */
    public record Jvm(String status, Double heapUsedMb, Double heapMaxMb, Double heapPercent, Double oldGenAfterGcPercent,
                      Double nonHeapUsedMb, Double gcTimePercent, Long gcCount, Integer threads, Integer deadlocked,
                      Double cpuPercent, Long uptimeSeconds, Integer tomcatBusyThreads, Integer tomcatMaxThreads,
                      Boolean restarted, String error) {
        public static Jvm off() {
            return new Jvm("OFF", null, null, null, null, null, null, null, null, null, null, null, null, null, null, null);
        }

        public static Jvm error(String message) {
            return new Jvm("ERROR", null, null, null, null, null, null, null, null, null, null, null, null, null, null, message);
        }
    }

    /**
     * Application server logs (Tomcat, JBoss or Liberty; the name "tomcat" stays in JSON for existing users):
     * errors in its logs and request statistics from its access log.
     */
    public record Tomcat(boolean enabled, int errors, int warnings, long requests, long errors5xx, long errors4xx,
                         Double avgResponseMs, String lastError) {
        public static Tomcat off() {
            return new Tomcat(false, 0, 0, 0, 0, 0, null, null);
        }
    }

    /**
     * Platform facts: versions, memory, machine. Read over JMX (and the EBX log for the EBX version).
     * tomcatVersion is the application server and its version, catalinaBase its folder, whichever server it is.
     * cpu: the processor of EBX's machine (null when it could not be read).
     */
    public record Platform(String ebxVersion, String tomcatVersion, String javaVersion, String javaVendor, String os,
                           Integer cpus, Double machineRamMb, Double machineFreeRamMb, Double maxHeapMb, Double usedHeapMb,
                           Double committedHeapMb, Long startTime, Long uptimeSeconds, String pid, String ebxHome,
                           String catalinaBase, Double systemLoad, Cpu cpu) { }

    /**
     * The processor of EBX's machine, from Java's own VM.info (see {@link CpuInfo}). model: as the machine names it
     * ("Intel Xeon Gold 6338 CPU @ 2.00GHz"); baseGhz: the speed in that name, when there is one. maxMhz, currentMhz and
     * limitMhz: the most it may run at, what it ran at when read, and the most it is allowed now (Windows: power plan
     * or heat; Linux: the BIOS limit), each null when the machine does not say. limitBy: "windows" or "bios".
     * readAt: when it was read (epoch ms).
     */
    public record Cpu(String model, Double baseGhz, Integer maxMhz, Integer currentMhz, Integer limitMhz, String limitBy, Long readAt) {
        /** The highest speed known, in MHz: the Windows maximum, else the speed in the model's name. */
        public Integer topMhz() {
            return maxMhz != null && maxMhz > 0 ? maxMhz : baseGhz != null ? (int) Math.round(baseGhz * 1000) : null;
        }

        /** True when the processor is held well below its speed (a limit under 90 % of the top speed). */
        public boolean heldBack() {
            Integer top = topMhz();
            return limitMhz != null && limitMhz > 0 && top != null && limitMhz < 0.9 * top;
        }
    }

    /** Full edition: detailed JMX. */
    public record MemoryPool(String name, String type, Double usedMb, Double maxMb, Double percent) { }

    public record Collector(String name, Long count, Long timeMs) { }

    public record RequestStats(String connector, Long requestCount, Long errorCount, Long processingTimeMs, Long maxTimeMs) { }

    public record ConnectionPool(String name, Integer active, Integer idle, Integer max) { }

    public record JvmDetail(List<MemoryPool> pools, List<Collector> collectors, Long classesLoaded, Integer peakThreads,
                            Integer daemonThreads, Long openFiles, Long maxFiles, List<RequestStats> requests,
                            Integer activeSessions, List<ConnectionPool> connectionPools) { }

    /** Why something is not OK, and what to do about it. */
    public record Advice(String level, String component, String reason, String fix) { }


    /**
     * One disk of EBX: kind "repository" (ebx.repository.directory) or "logs" (the EBX log folder). Sizes in MB.
     * readMs: reading the test file straight from the disk (with the test off: a small part of the folder's newest file);
     * writeMs: writing the test file and forcing it to the disk (null when the test is off). Both in ms, to 0.01 ms.
     * fillMbPerHour: how fast the free space shrinks (negative: it grows), over the last hour; slowInARow: checks in a
     * row that were slow or did not answer. No path: viewers see this.
     */
    /**
     * The search indexes EBX 6 keeps in its repository folder (the indexes* folders), measured in the background every
     * 30 minutes: their size, folders and files. approximate: the count stopped at its limit of files, so the size is
     * at least this.
     */
    public record Indexes(long sizeMb, int folders, long files, boolean approximate, Instant measuredAt, long tookMs) { }

    /**
     * The size of an EBX folder itself (kind: repository or logs), as opposed to the use of its disk: all its files,
     * measured in the background every 30 minutes with the index folders. approximate: the count stopped at its limit
     * of files, so the size is at least this. No path: viewers see this.
     */
    public record FolderSize(String kind, long sizeMb, long files, boolean approximate, Instant measuredAt, long tookMs) { }

    public record Disk(String kind, String status, Long totalMb, Long freeMb, Double usedPercent, Double readMs, Double writeMs,
                       Double fillMbPerHour, boolean writeTest, String error, int slowInARow) { }

    /**
     * What EBX writes in kernel.log when it starts (null when its log folder cannot be read): its license and how long
     * it takes to start.
     */
    public record Ebx(License license, Startups startups) { }

    /**
     * The license, from the last "EBX(R) license [...]" line. status: OK, WARNING or CRITICAL (that many days left or
     * fewer, obs.thresholds.license-*-days), EXPIRED or MISSING. text: the kind of license as EBX names it; expires: the
     * end date (yyyy-MM-dd) when the line gives it, else null; seenAt: when EBX wrote the line.
     */
    /**
     * The EBX license: status, what kind it is in words, end date, days left, when kernel.log said so; trial for an
     * evaluation or trial license; and the days left from which it is a warning and critical (this environment's limits).
     */
    public record License(String status, String text, String expires, Long daysLeft, Instant seenAt, boolean trial, Integer warningDays,
                          Integer criticalDays) {

        public License(String status, String text, String expires, Long daysLeft, Instant seenAt) {
            this(status, text, expires, daysLeft, seenAt, false, null, null);
        }
    }

    /**
     * Start-up times, from the Java process start (VM start time) to "EBX(R) started and initialized.", in seconds:
     * the last one (and when EBX was ready), and the average of the last ones (count of them, oldest first).
     */
    public record Startups(Double lastSeconds, Instant lastAt, Double averageSeconds, int count, List<Double> recentSeconds) { }

    /**
     * The threads of the EBX JVM, looked at once a minute over JMX (null when JMX is off or not answering).
     * checked: false when the JMX user may only read attributes, so neither deadlocks nor stuck threads can be looked
     * for; notChecked says why. blocked: threads waiting to enter a lock right now; busiestLock, its owner and how many
     * wait for it, when the same lock and holder were seen in two looks in a row. stuck: request threads waiting for the
     * repository database, a lock or an outside call for longer than obs.thresholds.stuck-thread-after (the only ones
     * alerted on); longRequests: requests busy that long on other work, or on work expected to be long (the EBX add-ons,
     * obs.thresholds.expected-long-work), information only; longTasks: EBX's own threads working (using the processor,
     * the database or a lock) on one task that long, information only. Threads resting between tasks are left out.
     */
    public record Threads(boolean checked, String notChecked, int blocked, String busiestLock, String busiestLockOwner, int busiestLockWaiters,
                          List<Stuck> stuck, List<Stuck> longRequests, List<Stuck> longTasks, int waitingForConnection, Instant scannedAt) {
        /** Threads that were not looked at, and why (readonly or error). */
        public static Threads notChecked(String why, Instant at) {
            return new Threads(false, why, 0, null, null, 0, List.of(), List.of(), List.of(), 0, at);
        }
    }

    /**
     * The database connections of EBX, looked at once a minute, in both editions. mode: how EBX reaches its repository:
     * pool (the application server's datasource jdbc/EBX_REPOSITORY), direct (ebx.persistence.url in ebx.properties: no
     * pool of the server) or settings (the address given in this service's settings: unknown). dataSources: each data
     * source in use (the repository first), waiting: threads waiting right now for a connection from a pool;
     * poolsProblem: why the application server's pools are not shown (slow: no answer over JMX in time, read again
     * later; waiting: an earlier read still waits), else null.
     */
    public record Connections(String mode, List<DataSourceUse> dataSources, int waiting, String poolsProblem, Instant checkedAt) { }

    /**
     * One data source and its connections. name: its JNDI name (jdbc/EBX_REPOSITORY...) or ebx.properties; repository:
     * the one of the EBX repository; pool: what the application server's pool says (null without one, or without JMX);
     * sessions: what the database says of this data source's user (null when its address is not known); sharedWith: an
     * other data source with the same database and user (their sessions cannot be told apart); dailyPeaks: the most
     * connections in use each day, oldest first, over the last days (peakDays of them with figures); fullMinutes: minutes
     * in the last 24 hours with the pool at its maximum.
     */
    public record DataSourceUse(String name, boolean repository, Pool pool, Sessions sessions, String sharedWith, String product,
                                List<Double> dailyPeaks, int peakDays, int fullMinutes) { }

    /**
     * A connection pool of the application server, over JMX. active / idle / max: connections in use, waiting in the pool,
     * and the most it opens; minIdle / maxIdle: how many idle ones it keeps; maxWaitMs: how long a request waits for a
     * connection when it is full (negative: without limit); validates: it tests connections before use (or while idle);
     * evictsIdle: it closes connections idle for long. Null when the server does not say.
     */
    public record Pool(Integer active, Integer idle, Integer max, Integer minIdle, Integer maxIdle, Long maxWaitMs, Boolean validates,
                       Boolean evictsIdle) { }

    /**
     * The sessions of a data source's user in its database, other than this service's. status: OK, NOT_CHECKED (the user
     * may not see the other sessions; error says what to grant), UNSUPPORTED (a database type without this) or ERROR.
     * active: running a statement; idle: open, unused; stale: idle for longer than obs.thresholds.stale-connection-after
     * (counted in idle too); idleInTransaction: a transaction left open (holds locks); the oldest of each (seconds), and the
     * machine of the oldest idle transaction. databaseTotal / databaseMax: all sessions of the database and its limit.
     * byHost: sessions per client machine (when there are several).
     */
    public record Sessions(String status, int active, int idle, int stale, int idleInTransaction, Long oldestIdleSeconds,
                           Long oldestIdleInTransactionSeconds, String idleInTransactionHost, Integer databaseTotal, Integer databaseMax,
                           Map<String, Integer> byHost, String error) {
        /** All sessions of this user (active, idle and idle in a transaction). */
        public int total() {
            return active + idle + idleInTransaction;
        }

        public static Sessions failed(String status, String error) {
            return new Sessions(status, 0, 0, 0, 0, null, null, null, null, null, Map.of(), error);
        }
    }

    /**
     * One thread on the same work for long. kind: request (stuck, alerted on), expected (a request running work expected
     * to be long: detail names it), busy (a request on other work) or ebx (one of EBX's own threads). cause: lock
     * (waiting for a lock: detail is the thread that holds it), database (waiting for the repository database or one of
     * its connections), network (waiting for an outside call), sending (sending the answer to the browser), waiting
     * (waiting for another thread) or running. where: the first frame of EBX or project code;
     * uri: the request being served, when the server says (Tomcat); stack: its top frames, for a support case.
     */
    public record Stuck(String thread, String kind, long seconds, String cause, String detail, String where, String uri, List<String> stack) { }

    /**
     * Where the memory left after garbage collection is heading, from the old generation after GC over the last hours.
     * Shown for information, never alerted on. status: LEARNING (not enough clean-ups seen yet), STEADY (not rising) or
     * RISING (what is left after each clean-up of the old generation keeps rising). percentPerHour: how fast it rises;
     * hoursToFull: at this pace (null unless rising); percent: the latest figure; minutes: how long the figures span.
     */
    public record HeapForecast(String status, Double percentPerHour, Double hoursToFull, Double percent, int minutes) { }

    /** One table that could give space back, with what the database's statistics say. */
    public record ReclaimTable(String table, Double sizeMb, Double reclaimableMb, Long deadRows, String lastCleaned) { }

    /**
     * Full edition: space the repository database could give back (PostgreSQL dead rows, SQL Server unused pages,
     * Oracle space above the data), estimated from its statistics; never cleaned by the service.
     */
    public record Reclaim(String status, String product, Double reclaimableMb, Double databaseMb, List<ReclaimTable> tables,
                          String how, String error) { }

    /** Full edition: deeper repository database statistics. */
    public record DeepDatabase(String status, String product, Integer connections, Integer maxConnections, Integer longQueries,
                               Integer blockedSessions, Double sizeMb, String error) { }

    private String id;
    /** tomcat, jboss or liberty */
    private String appServer = "tomcat";
    /** Tomcat, JBoss or Liberty: for screens */
    private String appServerName = "Tomcat";
    public String getAppServer() { return appServer; }
    public void setAppServer(String appServer) { this.appServer = appServer; }
    public String getAppServerName() { return appServerName; }
    public void setAppServerName(String appServerName) { this.appServerName = appServerName; }
    /** why data health does not run here (EBX 5.9 and 5.10), or null */
    private String dataNote;
    /** set when the check of this environment has not finished for too long: what it is waiting on; this result is old */
    private String stuck;
    public String getStuck() { return stuck; }
    public void setStuck(String stuck) { this.stuck = stuck; }
    /** true for EBX 5.9 and 5.10: no data health */
    private boolean ebx5;
    public String getDataNote() { return dataNote; }
    public void setDataNote(String dataNote) { this.dataNote = dataNote; }
    private String environment;
    private String baseUrl;
    private Instant collectedAt;
    private long cycleMs;
    private Health health = new Health("UNKNOWN", 0, 0, null);
    private Database database = new Database("OFF", null, 0, null);
    private Logs logs = new Logs(false, 0, 0, 0, null, null);
    private List<TableCheck> checks = new ArrayList<>();
    private Jvm jvm = Jvm.off();
    private Tomcat tomcat = Tomcat.off();
    private DeepDatabase deepDatabase;
    private Reclaim reclaim;
    private List<Disk> disks = new ArrayList<>();
    private Indexes indexes;
    private List<FolderSize> folderSizes = new ArrayList<>();
    private Ebx ebx;
    private Threads threads;
    private Connections connections;
    private HeapForecast heapForecast;
    private String edition = "lite";
    private Platform platform;
    private JvmDetail jvmDetail;
    private Map<String, Long> timings = new LinkedHashMap<>();
    /** the same, in microseconds, so the screens can show a check under 1 ms (0.42 ms) instead of 0 ms */
    private Map<String, Long> timingsMicros = new LinkedHashMap<>();
    private List<Advice> advice = new ArrayList<>();
    private Instant dataCollectedAt;
    private String ebxUrl;
    private String overall = "UNKNOWN";
    private int openCritical;
    private int openWarning;
    /** set while an administrator has switched this environment's alerts off: who, since when, until when, why */
    private AlertsOff alertsOff;
    public record AlertsOff(String by, String at, String until, String reason, int wouldCritical, int wouldWarning) { }
    public AlertsOff getAlertsOff() { return alertsOff; }
    public void setAlertsOff(AlertsOff alertsOff) { this.alertsOff = alertsOff; }

    public Platform getPlatform() { return platform; }
    public void setPlatform(Platform platform) { this.platform = platform; }
    public JvmDetail getJvmDetail() { return jvmDetail; }
    public void setJvmDetail(JvmDetail jvmDetail) { this.jvmDetail = jvmDetail; }
    public Map<String, Long> getTimings() { return timings; }
    public void setTimings(Map<String, Long> timings) { this.timings = timings; }
    public Map<String, Long> getTimingsMicros() { return timingsMicros; }
    public void setTimingsMicros(Map<String, Long> timingsMicros) { this.timingsMicros = timingsMicros; }
    public List<Advice> getAdvice() { return advice; }
    public void setAdvice(List<Advice> advice) { this.advice = advice; }
    public Instant getDataCollectedAt() { return dataCollectedAt; }
    public void setDataCollectedAt(Instant dataCollectedAt) { this.dataCollectedAt = dataCollectedAt; }
    public String getEbxUrl() { return ebxUrl; }
    public void setEbxUrl(String ebxUrl) { this.ebxUrl = ebxUrl; }
    public Jvm getJvm() { return jvm; }
    public void setJvm(Jvm jvm) { this.jvm = jvm; }
    public Tomcat getTomcat() { return tomcat; }
    public void setTomcat(Tomcat tomcat) { this.tomcat = tomcat; }
    public Threads getThreads() { return threads; }
    public Connections getConnections() { return connections; }
    public void setConnections(Connections connections) { this.connections = connections; }
    public void setThreads(Threads threads) { this.threads = threads; }
    public HeapForecast getHeapForecast() { return heapForecast; }
    public void setHeapForecast(HeapForecast heapForecast) { this.heapForecast = heapForecast; }
    public Ebx getEbx() { return ebx; }
    public void setEbx(Ebx ebx) { this.ebx = ebx; }
    public List<Disk> getDisks() { return disks; }
    public Indexes getIndexes() { return indexes; }
    public void setIndexes(Indexes indexes) { this.indexes = indexes; }
    public List<FolderSize> getFolderSizes() { return folderSizes; }
    public void setFolderSizes(List<FolderSize> folderSizes) { this.folderSizes = folderSizes == null ? new ArrayList<>() : folderSizes; }
    public void setDisks(List<Disk> disks) { this.disks = disks == null ? new ArrayList<>() : disks; }
    public Reclaim getReclaim() { return reclaim; }
    public void setReclaim(Reclaim reclaim) { this.reclaim = reclaim; }
    public DeepDatabase getDeepDatabase() { return deepDatabase; }
    public void setDeepDatabase(DeepDatabase deepDatabase) { this.deepDatabase = deepDatabase; }
    public String getEdition() { return edition; }
    public void setEdition(String edition) { this.edition = edition; }
    public String getId() { return id; }
    public void setId(String id) { this.id = id; }
    /** Name shown on screens: the environment's label, or its id. */
    private String label;
    public String getLabel() { return label != null ? label : id; }
    public void setLabel(String label) { this.label = label; }
    public String getEnvironment() { return environment; }
    public void setEnvironment(String environment) { this.environment = environment; }
    public String getBaseUrl() { return baseUrl; }
    public void setBaseUrl(String baseUrl) { this.baseUrl = baseUrl; }
    public Instant getCollectedAt() { return collectedAt; }
    public void setCollectedAt(Instant collectedAt) { this.collectedAt = collectedAt; }
    public long getCycleMs() { return cycleMs; }
    public void setCycleMs(long cycleMs) { this.cycleMs = cycleMs; }
    public Health getHealth() { return health; }
    public void setHealth(Health health) { this.health = health; }
    public Database getDatabase() { return database; }
    public void setDatabase(Database database) { this.database = database; }
    public Logs getLogs() { return logs; }
    public void setLogs(Logs logs) { this.logs = logs; }
    public List<TableCheck> getChecks() { return checks; }
    public void setChecks(List<TableCheck> checks) { this.checks = checks; }
    public String getOverall() { return overall; }
    public void setOverall(String overall) { this.overall = overall; }
    public int getOpenCritical() { return openCritical; }
    public void setOpenCritical(int openCritical) { this.openCritical = openCritical; }
    public int getOpenWarning() { return openWarning; }
    public void setOpenWarning(int openWarning) { this.openWarning = openWarning; }

    public boolean isEbx5() { return ebx5; }

    public void setEbx5(boolean ebx5) { this.ebx5 = ebx5; }
}
