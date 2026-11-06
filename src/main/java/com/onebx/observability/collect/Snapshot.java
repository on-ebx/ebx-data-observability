package com.onebx.observability.collect;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/** Latest collected state of one EBX environment. */
public class Snapshot {

    public record Health(String status, int httpStatus, long latencyMs, String error) { }

    public record Database(String status, String product, long latencyMs, String error) { }

    public record Scheduler(String status, String state, int failedExecutions, String error) { }

    public record Workflow(String status, long latencyMs, String error) { }

    public record Logs(boolean enabled, int errors, int warnings, int ignored, Long heartbeatMs, String lastError) { }

    public record TableCheck(String subject, String dataspace, String dataset, String table, Long rows, Long ageSeconds,
                             boolean ageApproximate, Long freshnessLimitSeconds, Double baseline, String status, String error) { }

    private String id;
    private String environment;
    private String baseUrl;
    private Instant collectedAt;
    private long cycleMs;
    private Health health = new Health("UNKNOWN", 0, 0, null);
    private Database database = new Database("OFF", null, 0, null);
    private Scheduler scheduler = new Scheduler("UNKNOWN", null, 0, null);
    private Workflow workflow = new Workflow("UNKNOWN", 0, null);
    private Logs logs = new Logs(false, 0, 0, 0, null, null);
    private List<TableCheck> checks = new ArrayList<>();
    private String overall = "UNKNOWN";
    private int openCritical;
    private int openWarning;

    public String getId() { return id; }
    public void setId(String id) { this.id = id; }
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
    public Scheduler getScheduler() { return scheduler; }
    public void setScheduler(Scheduler scheduler) { this.scheduler = scheduler; }
    public Workflow getWorkflow() { return workflow; }
    public void setWorkflow(Workflow workflow) { this.workflow = workflow; }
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
}
