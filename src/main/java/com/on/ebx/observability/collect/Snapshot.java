package com.on.ebx.observability.collect;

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

    public record TableCheck(String subject, String dataspace, String dataset, String table, Long rows, Long ageSeconds,
                             boolean ageApproximate, Long freshnessLimitSeconds, Double baseline, String status, String error) { }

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
     */
    public record Platform(String ebxVersion, String tomcatVersion, String javaVersion, String javaVendor, String os,
                           Integer cpus, Double machineRamMb, Double machineFreeRamMb, Double maxHeapMb, Double usedHeapMb,
                           Double committedHeapMb, Long startTime, Long uptimeSeconds, String pid, String ebxHome,
                           String catalinaBase, Double systemLoad) { }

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
    public record License(String status, String text, String expires, Long daysLeft, Instant seenAt) { }

    /**
     * Start-up times, from the Java process start (VM start time) to "EBX(R) started and initialized.", in seconds:
     * the last one (and when EBX was ready), and the average of the last ones (count of them, oldest first).
     */
    public record Startups(Double lastSeconds, Instant lastAt, Double averageSeconds, int count, List<Double> recentSeconds) { }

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
    private Ebx ebx;
    private String edition = "lite";
    private Platform platform;
    private JvmDetail jvmDetail;
    private Map<String, Long> timings = new LinkedHashMap<>();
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
    public Ebx getEbx() { return ebx; }
    public void setEbx(Ebx ebx) { this.ebx = ebx; }
    public List<Disk> getDisks() { return disks; }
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
