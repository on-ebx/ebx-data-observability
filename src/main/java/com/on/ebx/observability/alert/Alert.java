package com.on.ebx.observability.alert;

import java.time.Instant;

/** One alert occurrence: opened once, updated while it lasts, then resolved. */
public class Alert {

    public enum Severity { CRITICAL, WARNING }

    public enum Status { OPEN, RESOLVED, SUPPRESSED }

    private String id;
    private String instance;
    private String environment;
    private String ruleKey;
    private Severity severity;
    private Status status;
    private String title;
    private String detail;
    private Instant firstSeen;
    private Instant lastSeen;
    private Instant lastNotified;
    private Instant resolvedAt;
    private long occurrences;
    private String suppressedBy;

    public String key() {
        return instance + "|" + ruleKey;
    }

    public String getId() { return id; }
    public void setId(String id) { this.id = id; }
    public String getInstance() { return instance; }
    public void setInstance(String instance) { this.instance = instance; }
    public String getEnvironment() { return environment; }
    public void setEnvironment(String environment) { this.environment = environment; }
    public String getRuleKey() { return ruleKey; }
    public void setRuleKey(String ruleKey) { this.ruleKey = ruleKey; }
    public Severity getSeverity() { return severity; }
    public void setSeverity(Severity severity) { this.severity = severity; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }
    public String getTitle() { return title; }
    public void setTitle(String title) { this.title = title; }
    public String getDetail() { return detail; }
    public void setDetail(String detail) { this.detail = detail; }
    public Instant getFirstSeen() { return firstSeen; }
    public void setFirstSeen(Instant firstSeen) { this.firstSeen = firstSeen; }
    public Instant getLastSeen() { return lastSeen; }
    public void setLastSeen(Instant lastSeen) { this.lastSeen = lastSeen; }
    public Instant getLastNotified() { return lastNotified; }
    public void setLastNotified(Instant lastNotified) { this.lastNotified = lastNotified; }
    public Instant getResolvedAt() { return resolvedAt; }
    public void setResolvedAt(Instant resolvedAt) { this.resolvedAt = resolvedAt; }
    public long getOccurrences() { return occurrences; }
    public void setOccurrences(long occurrences) { this.occurrences = occurrences; }
    public String getSuppressedBy() { return suppressedBy; }
    public void setSuppressedBy(String suppressedBy) { this.suppressedBy = suppressedBy; }
}
