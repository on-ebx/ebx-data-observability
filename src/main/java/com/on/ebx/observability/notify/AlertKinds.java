package com.on.ebx.observability.notify;

import java.util.List;
import java.util.Set;

/**
 * The kind of an alert, from its rule: what administrators choose delivery by (send now, in the digest, or dashboard
 * only) and wait-before-send by, and what the "What to do" text falls back to when a rule has none of its own.
 */
public final class AlertKinds {

    public static final String EBX = "ebx";
    public static final String DATABASE = "database";
    public static final String MEMORY = "memory";
    public static final String THREADS = "threads";
    public static final String DISK = "disk";
    public static final String LICENSE = "license";
    public static final String LOGS = "logs";
    public static final String DATA = "data";
    public static final String FAILOVER = "failover";
    public static final String OTHER = "other";

    /** Every kind, in the order the screens show them. */
    public static final List<String> ALL = List.of(EBX, DATABASE, MEMORY, THREADS, DISK, LICENSE, LOGS, DATA, FAILOVER, OTHER);

    /**
     * The kinds that follow from EBX being down (its database, memory, threads, logs and data checks fail or go quiet
     * with it): while EBX is down they are told inside the "EBX is down" message, not one by one.
     */
    public static final Set<String> FOLLOW_EBX_DOWN = Set.of(DATABASE, MEMORY, THREADS, LOGS, DATA, OTHER);

    private AlertKinds() {
    }

    /** The kind of this rule key (ebx-down, db-slow, disk-full:logs, table-stale:..., log-errors:...). */
    public static String of(String ruleKey) {
        String r = ruleKey == null ? "" : ruleKey;
        if (r.equals("ebx-license")) {
            return LICENSE;
        }
        if (r.equals("ebx-memory") || r.startsWith("jvm-heap") || r.startsWith("jvm-gc")) {
            return MEMORY;
        }
        if (r.startsWith("jvm-deadlock") || r.startsWith("jvm-stuck") || r.startsWith("tomcat-threads")) {
            return THREADS;
        }
        if (r.startsWith("ebx-")) {
            return EBX;
        }
        if (r.startsWith("db-")) {
            return DATABASE;
        }
        if (r.startsWith("disk-")) {
            return DISK;
        }
        if (r.startsWith("log-") || r.startsWith("tomcat-errors") || r.startsWith("tomcat-fatal") || r.equals("http-5xx")) {
            return LOGS;
        }
        if (r.startsWith("table-") || r.startsWith("slow-check")) {
            return DATA;
        }
        if (r.startsWith("failover")) {
            return FAILOVER;
        }
        return OTHER;
    }

    /** The rule without its subject (table-stale:Customer -> table-stale), for texts and the noise report. */
    public static String base(String ruleKey) {
        if (ruleKey == null) {
            return "";
        }
        int i = ruleKey.indexOf(':');
        return i < 0 ? ruleKey : ruleKey.substring(0, i);
    }
}
