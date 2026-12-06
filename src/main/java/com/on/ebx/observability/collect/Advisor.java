package com.on.ebx.observability.collect;

import com.on.ebx.observability.config.ObsConfig;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Explains every status that is not OK in plain words, with a suggested fix.
 * Shown as tooltips and in the "What needs attention" list of each environment,
 * and available to AI assistants through MCP.
 *
 * <p>The screens translate these texts: each sentence written here has the same English text in
 * static/i18n/messages.properties, whole or with {0}, {1} where a value goes (AdvisorTextsTest checks it). Write whole
 * sentences, not sentences put together from pieces, so that each language can order its words.
 */
public final class Advisor {

    private Advisor() { }

    public static List<Snapshot.Advice> advise(ObsConfig cfg, ObsConfig.Instance in, Snapshot s) {
        List<Snapshot.Advice> a = new ArrayList<>();
        String id = in.getId();
        AppServer server = AppServer.of(s.getAppServer()) == null ? AppServer.TOMCAT : AppServer.of(s.getAppServer());
        String srv = server.label();

        Snapshot.Health h = s.getHealth();
        switch (h.status()) {
            case "UNREACHABLE" -> a.add(new Snapshot.Advice("ERROR", "ebx", "EBX does not answer at " + in.getBaseUrl() + ": " + h.error(),
                    "Start the " + srv + " that runs EBX, or check the URL and port in obs.instances[n].base-url. If it runs on another host, check the firewall."));
            case "DOWN" -> a.add(new Snapshot.Advice("ERROR", "ebx", h.error(),
                    h.httpStatus() == 503 ? "EBX is starting, stopping, or failed to start. Look at kernel.log in the EBX log folder for the first ERROR."
                            : "Check that the URL points at EBX and that the ebx-dataservices web application is deployed."));
            case Probes.STARTING -> a.add(new Snapshot.Advice("INFO", "ebx", h.error(),
                    "Nothing to do while it starts. If it is still not up after the grace time, a critical alert is raised: then look at kernel.log in the EBX log folder for the first ERROR."));
            case Probes.STANDBY -> a.add(new Snapshot.Advice("INFO", "ebx", h.error(),
                    "Nothing to fix: this is the expected state of a DR environment. It takes over when the main EBX releases the repository."));
            case "UP" -> {
                if (in.getSlowThreshold() != null && h.latencyMs() > in.getSlowThreshold().toMillis()) {
                    a.add(new Snapshot.Advice("WARNING", "ebx", "EBX answered in " + h.latencyMs() + " ms (limit " + in.getSlowThreshold().toMillis() + " ms).",
                            "Look at heap and GC below; busy " + srv + " request threads or a slow repository database usually explains it."));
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

        // the EBX user is used by data health only: a refusal shows there
        if (s.getChecks() != null && s.getChecks().stream().anyMatch(Probes::refused)) {
            a.add(new Snapshot.Advice("WARNING", "signin", "EBX refused user '" + in.getUser() + "' for the data health checks.",
                    "Check that the user exists in this EBX, can read the checked tables, and that the password reference resolves to its password."));
        }

        Snapshot.Jvm j = s.getJvm();
        if (j != null && "ERROR".equals(j.status())) {
            a.add(new Snapshot.Advice("WARNING", "jvm", j.error(), jmxFix(in, server, j.error())));
        } else if (j != null && "OK".equals(j.status())) {
            ObsConfig.Thresholds th = cfg.getThresholds();
            Double p = j.oldGenAfterGcPercent() != null ? j.oldGenAfterGcPercent() : j.heapPercent();
            if (p != null && p >= th.getHeapWarningPercent()) {
                a.add(new Snapshot.Advice(p >= th.getHeapCriticalPercent() ? "ERROR" : "WARNING", "jvm",
                        String.format("Heap %.0f %% used%s.", p, j.oldGenAfterGcPercent() != null ? " after the last garbage collection" : ""),
                        "Raise -Xmx for this " + srv + ", or look for a large import, export or validation running now. If it keeps growing after GC, take a heap dump."));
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
                        "Requests are queuing. Look for long-running requests in the access log, or " + switch (server) {
                            case JBOSS -> "raise task-max-threads of the io subsystem worker the HTTP listener uses (default).";
                            case LIBERTY -> "set maxThreads on the executor element of server.xml.";
                            default -> "raise maxThreads on the HTTP connector.";
                        }));
            }
        }

        if (in.getLogDir() != null && "shared-folder".equalsIgnoreCase(in.getLogs()) && !s.getLogs().enabled()) {
            a.add(new Snapshot.Advice("WARNING", "logs", "EBX log folder not reachable: " + in.getLogDir(),
                    "Check the path in obs.instances[n].log-dir and that this service's user can read it."));
        }
        if (in.getServer() != null && in.getServer().getLogDir() != null && !s.getTomcat().enabled()) {
            a.add(new Snapshot.Advice("WARNING", "tomcat", srv + " log folder not reachable: " + in.getServer().getLogDir(),
                    "Check the path in obs.instances[n].server.log-dir and that this service's user can read it."));
        }
        if (s.getTomcat().enabled() && s.getTomcat().requests() > 0 && s.getTomcat().errors5xx() > 0) {
            a.add(new Snapshot.Advice("WARNING", "tomcat", s.getTomcat().errors5xx() + " of " + s.getTomcat().requests() + " requests failed with HTTP 5xx.",
                    switch (server) {
                        case JBOSS -> "Look at server.log and kernel.log around the same time for the stack trace.";
                        case LIBERTY -> "Look at messages.log, the ffdc folder and kernel.log around the same time for the stack trace.";
                        default -> "Look at the Tomcat localhost log and kernel.log around the same time for the stack trace.";
                    }));
        }

        if (s.getDataNote() != null && cfg.getChecks().stream().anyMatch(c -> c.appliesTo(id))) {
            a.add(new Snapshot.Advice("INFO", "data", s.getDataNote(), Probes.STANDBY.equals(h.status())
                    ? "Nothing to fix: the checks run again when this environment takes over."
                    : "Nothing to fix here. Keep the data checks for this environment until it runs EBX 6, or remove them on the Data health tab."));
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
        ObsConfig.Thresholds th = cfg.getThresholds();
        for (Snapshot.Disk disk : s.getDisks()) {
            String what = DiskProbe.LOGS.equals(disk.kind()) ? "EBX log folder" : "EBX repository folder";
            // "The EBX log folder ..." and "The EBX repository folder ...": each a sentence of its own in messages.properties
            if ("ERROR".equals(disk.status())) {
                a.add(new Snapshot.Advice("WARNING", "disk", "The " + what + " could not be checked: " + disk.error() + ".",
                        "Check that the folder exists and that this service's account can read it (obs.instances[n].log-dir, "
                                + "ebx-properties or storage.repository-dir). Over a network share, check the share."));
            } else if (disk.usedPercent() != null && disk.usedPercent() >= th.getDiskWarningPercent()) {
                a.add(new Snapshot.Advice(disk.usedPercent() >= th.getDiskCriticalPercent() ? "ERROR" : "WARNING", "disk",
                        "The disk of the " + what + " is " + Math.round(disk.usedPercent()) + " % full.",
                        DiskProbe.LOGS.equals(disk.kind())
                                ? "Archive or delete old EBX and server log files, or give the disk more space."
                                : "EBX writes its indexes there and stops when the disk is full: free space (old backups, archives, exports) or extend the disk."));
            } else if (disk.slowInARow() >= 3) {
                a.add(new Snapshot.Advice("WARNING", "disk", "The disk of the " + what + " has been slow for " + disk.slowInARow() + " checks.",
                        "Exclude the EBX repository folder from antivirus scans, look for other heavy disk activity on that server, "
                                + "and ask the storage team about the volume (SAN, network share). If the disk is fine for EBX, raise the "
                                + "limits (Configuration > Monitoring: disk read and write limits)."));
            }
        }
        Snapshot.License lic = s.getEbx() == null ? null : s.getEbx().license();
        if (lic != null && !"OK".equals(lic.status())) {
            String why = switch (lic.status()) {
                case "EXPIRED" -> "The EBX license has expired.";
                case "MISSING" -> "EBX has no license key.";
                // the days left and the end date are in the license circle at the top of the details: only what to do here
                default -> "Renew the EBX license";
            };
            a.add(new Snapshot.Advice("WARNING".equals(lic.status()) ? "WARNING" : "ERROR", "license", why,
                    "Ask your ON EBX contact for a new license key, and put it in the license file EBX reads (ebx.license.file in "
                            + "ebx.properties). EBX checks the license when it starts."));
        }
        Snapshot.Reclaim rc = s.getReclaim();
        if (rc != null && "OK".equals(rc.status()) && rc.reclaimableMb() != null && cfg.isFullEdition()
                && rc.reclaimableMb() >= cfg.getFull().getDatabase().getReclaimNoteMb()) {
            a.add(new Snapshot.Advice("INFO", "database", "The repository database could give back about "
                    + Math.round(rc.reclaimableMb()) + " MB" + (rc.tables().isEmpty() ? "" : ", mostly in " + rc.tables().get(0).table()) + ".",
                    rc.how()));
        }
        if (th.getSlowCheck() != null) {
            // a starting EBX's health wait is expected (CollectorService.slowChecks)
            CollectorService.slowChecks(s.getTimings(), th.getSlowCheck(), Probes.STARTING.equals(s.getHealth().status())).forEach((name, ms) ->
                    a.add(new Snapshot.Advice("WARNING", "timing", name + " took " + String.format("%.1f s", ms / 1000d) + ".",
                            "EBX or the database answers slowly. Check heap, GC and " + srv + " threads; the check is cut off at the environment timeout ("
                                    + in.getTimeout().toSeconds() + " s).")));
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
        return jmxFix(in, AppServer.TOMCAT, error);
    }

    static String jmxFix(ObsConfig.Instance in, AppServer server, String error) {
        String e = error == null ? "" : error.toLowerCase(Locale.ROOT);
        String srv = server.label();
        if (e.contains("client jar") || e.contains("unsupported protocol")) {
            return "A JBoss EAP / WildFly URL (service:jmx:remote+http://host:9990) needs jmx.client-jar set to the server's "
                    + "bin/client/jboss-client.jar, and a management user (add-user) in jmx.user / jmx.password.";
        }
        if (e.contains("attach api")) {
            return "Neither the JDK Attach API nor its Byte Buddy backup works on this Java: check that the JNA files are in the build, run the service with a JDK, or open a JMX port on " + srv + " and set jmx.host / jmx.port.";
        }
        if (e.contains("no local java process")) {
            return "Check that this EBX " + srv + " is running, under the same Windows/Linux user as this service, and that jmx.local-match ("
                    + (in.getJmx().getLocalMatch() == null ? "blank" : in.getJmx().getLocalMatch()) + ") and jmx.local-http-port fit. "
                    + "Configuration > Edit > Find local JVMs lists the candidates.";
        }
        if (e.contains("connection refused") || e.contains("no answer")) {
            return switch (server) {
                case JBOSS -> "No JMX listener there. For JBoss EAP / WildFly use service:jmx:remote+http://host:9990 (the management port) with jmx.client-jar, or jmx.local=true on the same machine.";
                case LIBERTY -> "No JMX listener there. Add the localConnector-1.0 feature and use jmx.local=true on the same machine, or add -Dcom.sun.management.jmxremote.port to jvm.options.";
                default -> "No JMX listener on that port. Add -Dcom.sun.management.jmxremote.port to the Tomcat options, or use jmx.local=true on the same machine.";
            };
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
