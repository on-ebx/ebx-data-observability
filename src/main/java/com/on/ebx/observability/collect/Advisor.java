package com.on.ebx.observability.collect;

import com.on.ebx.observability.config.ObsConfig;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Explains every status that is not OK in plain words, with a suggested fix.
 * Shown as tooltips and in the "What needs attention" list of each environment,
 * and available to AI assistants through MCP.
 */
public final class Advisor {

    private Advisor() { }

    public static List<Snapshot.Advice> advise(ObsConfig cfg, ObsConfig.Instance in, Snapshot s) {
        List<Snapshot.Advice> a = new ArrayList<>();
        String id = in.getId();

        Snapshot.Health h = s.getHealth();
        switch (h.status()) {
            case "UNREACHABLE" -> a.add(new Snapshot.Advice("ERROR", "ebx", "EBX does not answer at " + in.getBaseUrl() + ": " + h.error(),
                    "Start the Tomcat that runs EBX, or check the URL and port in obs.instances[n].base-url. If it runs on another host, check the firewall."));
            case "DOWN" -> a.add(new Snapshot.Advice("ERROR", "ebx", h.error(),
                    h.httpStatus() == 503 ? "EBX is starting, stopping, or failed to start. Look at kernel.log in the EBX log folder for the first ERROR."
                            : "Check that the URL points at EBX and that the ebx-dataservices web application is deployed."));
            case "UP" -> {
                if (in.getSlowThreshold() != null && h.latencyMs() > in.getSlowThreshold().toMillis()) {
                    a.add(new Snapshot.Advice("WARNING", "ebx", "EBX answered in " + h.latencyMs() + " ms (limit " + in.getSlowThreshold().toMillis() + " ms).",
                            "Look at heap and GC below; a busy Tomcat thread pool or a slow repository database usually explains it."));
                }
            }
            default -> { }
        }

        Snapshot.Database d = s.getDatabase();
        switch (d.status()) {
            case "DOWN" -> a.add(new Snapshot.Advice("ERROR", "database", "The repository database does not answer: " + d.error(), databaseFix(d.product(), d.error())));
            case "ERROR" -> a.add(new Snapshot.Advice("WARNING", "database", d.error(),
                    "Check ebx-properties (or database.url) for this environment. Set database.enabled=false if this database must not be monitored."));
            case "UP" -> {
                if (d.latencyMs() > cfg.getThresholds().getDbSlow().toMillis()) {
                    a.add(new Snapshot.Advice("WARNING", "database", "Connect and query took " + d.latencyMs() + " ms.",
                            "The database host may be busy or far away; compare with its own monitoring."));
                }
            }
            default -> { }
        }

        Snapshot.Workflow wf = s.getWorkflow();
        switch (wf.status()) {
            case "AUTH" -> a.add(new Snapshot.Advice("WARNING", "workflow", "EBX refused user '" + in.getUser() + "'.",
                    "Check that the user exists in this EBX and that the password reference resolves to its password."));
            case "UNAVAILABLE" -> a.add(new Snapshot.Advice("INFO", "workflow", wf.error(), "Nothing to fix; this EBX version has no workflow REST service."));
            case "ERROR" -> a.add(new Snapshot.Advice("WARNING", "workflow", wf.error(), "Check the workflow engine in EBX and workflow.log."));
            default -> { }
        }

        Snapshot.Jvm j = s.getJvm();
        if (j != null && "ERROR".equals(j.status())) {
            a.add(new Snapshot.Advice("WARNING", "jvm", j.error(), jmxFix(in, j.error())));
        } else if (j != null && "OK".equals(j.status())) {
            ObsConfig.Thresholds th = cfg.getThresholds();
            Double p = j.oldGenAfterGcPercent() != null ? j.oldGenAfterGcPercent() : j.heapPercent();
            if (p != null && p >= th.getHeapWarningPercent()) {
                a.add(new Snapshot.Advice(p >= th.getHeapCriticalPercent() ? "ERROR" : "WARNING", "jvm",
                        String.format("Heap %.0f %% used%s.", p, j.oldGenAfterGcPercent() != null ? " after the last garbage collection" : ""),
                        "Raise -Xmx for this Tomcat, or look for a large import, export or validation running now. If it keeps growing after GC, take a heap dump."));
            }
            if (j.gcTimePercent() != null && j.gcTimePercent() >= th.getGcTimePercent()) {
                a.add(new Snapshot.Advice("WARNING", "jvm", String.format("%.0f %% of the time is spent in garbage collection.", j.gcTimePercent()),
                        "Usually a heap that is too small for the work being done; raise -Xmx or spread heavy jobs out."));
            }
            if (j.deadlocked() != null && j.deadlocked() > 0) {
                a.add(new Snapshot.Advice("ERROR", "jvm", j.deadlocked() + " threads are deadlocked.",
                        "Take a thread dump (jstack " + (s.getPlatform() != null && s.getPlatform().pid() != null ? s.getPlatform().pid() : "<pid>")
                                + ") before restarting, and send it to support."));
            }
            if (j.tomcatBusyThreads() != null && j.tomcatMaxThreads() != null && j.tomcatMaxThreads() > 0
                    && 100d * j.tomcatBusyThreads() / j.tomcatMaxThreads() >= th.getTomcatThreadsPercent()) {
                a.add(new Snapshot.Advice("WARNING", "tomcat", j.tomcatBusyThreads() + " of " + j.tomcatMaxThreads() + " request threads busy.",
                        "Requests are queuing. Look for long-running requests in the access log, or raise maxThreads on the HTTP connector."));
            }
        }

        if (in.getLogDir() != null && "shared-folder".equalsIgnoreCase(in.getLogs()) && !s.getLogs().enabled()) {
            a.add(new Snapshot.Advice("WARNING", "logs", "EBX log folder not reachable: " + in.getLogDir(),
                    "Check the path in obs.instances[n].log-dir and that this service's user can read it."));
        }
        if (in.getTomcat() != null && in.getTomcat().getLogDir() != null && !s.getTomcat().enabled()) {
            a.add(new Snapshot.Advice("WARNING", "tomcat", "Tomcat log folder not reachable: " + in.getTomcat().getLogDir(),
                    "Check the path in obs.instances[n].tomcat.log-dir."));
        }
        if (s.getTomcat().enabled() && s.getTomcat().requests() > 0 && s.getTomcat().errors5xx() > 0) {
            a.add(new Snapshot.Advice("WARNING", "tomcat", s.getTomcat().errors5xx() + " of " + s.getTomcat().requests() + " requests failed with HTTP 5xx.",
                    "Look at the Tomcat localhost log and kernel.log around the same time for the stack trace."));
        }

        for (Snapshot.TableCheck t : s.getChecks()) {
            String what = t.table() + " in " + t.dataspace();
            switch (t.status()) {
                case "ERROR" -> a.add(new Snapshot.Advice("WARNING", "data:" + t.subject(), "Cannot read " + what + ": " + t.error(), dataFix(t.error())));
                case "STALE" -> a.add(new Snapshot.Advice("WARNING", "data:" + t.subject(), what + " has not changed for " + human(t.ageSeconds()) + ".",
                        "Check the job or interface that feeds this data. If it is normal for it to change rarely, raise or remove its freshness limit."));
                case "LOW", "HIGH", "DEVIATION" -> a.add(new Snapshot.Advice("WARNING", "data:" + t.subject(), what + " has " + t.rows() + " records"
                        + (t.baseline() != null ? String.format(" (24 h average %.0f)", t.baseline()) : "") + ".",
                        "A large import, purge or failed load can explain it. Check the dataspace history."));
                default -> { }
            }
        }
        if (cfg.getThresholds().getSlowCheck() != null) {
            long limit = cfg.getThresholds().getSlowCheck().toMillis();
            s.getTimings().forEach((name, ms) -> {
                if (ms > limit) {
                    a.add(new Snapshot.Advice("WARNING", "timing", name + " took " + String.format("%.1f s", ms / 1000d) + ".",
                            "EBX or the database answers slowly. Check heap, GC and Tomcat threads; the check is cut off at the environment timeout ("
                                    + in.getTimeout().toSeconds() + " s)."));
                }
            });
        }
        return a;
    }

    static String databaseFix(String product, String error) {
        String e = error == null ? "" : error.toLowerCase(Locale.ROOT);
        if ("h2".equals(product)) {
            if (e.contains("connection refused") || e.contains("connection is broken")) {
                return "Start the H2 server (for Fast Track: the \"Start H2 server\" launcher), then EBX.";
            }
            if (e.contains("locked") || e.contains("already in use")) {
                return "The H2 file is opened by EBX in embedded mode; set database.enabled=false for this environment.";
            }
        }
        if (e.contains("password") || e.contains("authentication") || e.contains("login failed")) {
            return "Check the database user and password reference used by this module.";
        }
        if (e.contains("timeout") || e.contains("timed out")) {
            return "The database host does not answer in time; check the network and the database load.";
        }
        return "Check that the database server is running and reachable from this host.";
    }

    static String jmxFix(ObsConfig.Instance in, String error) {
        String e = error == null ? "" : error.toLowerCase(Locale.ROOT);
        if (e.contains("attach api")) {
            return "Neither the JDK Attach API nor its Byte Buddy backup works on this Java: check that the JNA files are in the build, run the service with a JDK, or open a JMX port on Tomcat and set jmx.host / jmx.port.";
        }
        if (e.contains("no local java process")) {
            return "Check that this EBX Tomcat is running, under the same Windows/Linux user as this service, and that jmx.local-match ("
                    + (in.getJmx().getLocalMatch() == null ? "blank" : in.getJmx().getLocalMatch()) + ") and jmx.local-http-port fit. "
                    + "Configuration > Edit > Find local JVMs lists the candidates.";
        }
        if (e.contains("connection refused") || e.contains("no answer")) {
            return "No JMX listener on that port. Add -Dcom.sun.management.jmxremote.port to the Tomcat options, or use jmx.local=true on the same machine.";
        }
        if (e.contains("credentials") || e.contains("authentication")) {
            return "Check jmx.user and the jmx.password reference.";
        }
        return "Check the JMX settings for this environment.";
    }

    static String dataFix(String error) {
        String e = error == null ? "" : error.toLowerCase(Locale.ROOT);
        if (e.contains("404")) {
            return "The dataspace, dataset or table name is wrong, or the dataset has blocking errors. Pick it again in Configuration > Data health.";
        }
        if (e.contains("401") || e.contains("403")) {
            return "The monitoring user cannot read this data; give its role read access on the dataspace.";
        }
        return "Open the dataset in EBX and look for validation errors.";
    }

    static String human(Long seconds) {
        if (seconds == null) {
            return "an unknown time";
        }
        if (seconds < 120) {
            return seconds + " s";
        }
        if (seconds < 7200) {
            return (seconds / 60) + " min";
        }
        if (seconds < 172800) {
            return (seconds / 3600) + " h";
        }
        return (seconds / 86400) + " days";
    }
}
