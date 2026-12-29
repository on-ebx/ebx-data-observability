package com.on.ebx.observability.collect;

import com.on.ebx.observability.config.EbxPropertiesReader;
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
                if (d.latencyMs() > cfg.thresholdsInUse().getDbSlow().toMillis()) {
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
            ObsConfig.Thresholds th = cfg.thresholdsInUse();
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
            String what = t.label() + " in " + t.dataspace();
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
        ObsConfig.Thresholds th = cfg.thresholdsInUse();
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
        Snapshot.Threads tr = s.getThreads();
        if (tr != null && !tr.checked()) {
            a.add("readonly".equals(tr.notChecked())
                    ? new Snapshot.Advice("INFO", "threads", "Deadlocks and stuck threads are not looked for: the JMX user may only read.",
                        "Give the JMX user read and write access (readwrite in jmxremote.access), or use JMX on the same machine (jmx.local=true). "
                                + "Looking at threads only reads them: nothing changes in EBX.")
                    : new Snapshot.Advice("INFO", "threads", "Deadlocks and stuck threads could not be looked for over JMX.",
                        "Check the JMX settings of this environment; it is tried again every minute."));
        }
        if (tr != null && tr.stuck() != null && !tr.stuck().isEmpty()) {
            int n = tr.stuck().size();
            String after = human(cfg.thresholdsInUse().getStuckThreadAfter().toSeconds());
            a.add(new Snapshot.Advice(n >= 10 ? "ERROR" : "WARNING", "threads",
                    n == 1 ? "1 request thread has been stuck for more than " + after + "." : n + " request threads have been stuck for more than " + after + ".",
                    "See below what each waits for: the database (look at its long queries and locks), a lock (the thread holding it is named) "
                            + "or an outside call. Take a thread dump in Diagnostics before restarting EBX, for support."));
        }
        a.addAll(connectionAdvice(cfg, in.getEnvironment(), s.getConnections()));
        cpuAdvice(s.getPlatform(), a);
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

    /** A pool allowing at least this many connections is worth sizing down when it never uses a quarter of them. */
    static final int LARGE_POOL = 20;
    /** Days of figures needed before a pool's size is judged. */
    static final int SIZING_DAYS = 3;

    /**
     * Suggestions on the database connections of EBX, per data source (see {@link ConnectionWatch}): a pool instead of
     * ebx.properties, transactions left open, stale connections, a pool too large or too small for what EBX used over
     * the last days, how a pool is set, the database close to its limit, and sessions the pool does not explain.
     */
    static List<Snapshot.Advice> connectionAdvice(ObsConfig cfg, Snapshot.Connections cs) {
        return connectionAdvice(cfg, null, cs);
    }

    /**
     * The same, for an environment of this type (dev, test, uat, prod...). An H2 repository is for development: on a
     * dev environment nothing is said of it (connecting without a pool is fine there); elsewhere the advice is to move to
     * a production database with a pool, instead of a pool in front of H2. A pool that waits without limit is only
     * mentioned on production when H2 is involved (the repository on H2, or the pool in front of H2): elsewhere it is a
     * development set-up and the advice would be noise.
     */
    static List<Snapshot.Advice> connectionAdvice(ObsConfig cfg, String environment, Snapshot.Connections cs) {
        List<Snapshot.Advice> a = new ArrayList<>();
        if (cs == null) {
            return a;
        }
        String repoProduct = cs.dataSources().stream().filter(Snapshot.DataSourceUse::repository).map(Snapshot.DataSourceUse::product)
                .filter(x -> x != null).findFirst().orElse(null);
        boolean h2 = "h2".equals(repoProduct);
        boolean dev = environment != null && (environment.trim().equalsIgnoreCase("dev") || environment.trim().equalsIgnoreCase("development"));
        // not known (no environment given): treated as production, so nothing is hidden by mistake
        boolean prod = environment == null || environment.trim().equalsIgnoreCase("prod") || environment.trim().equalsIgnoreCase("production");
        if (h2 && !dev) {
            a.add(new Snapshot.Advice(prod ? "WARNING" : "INFO", "database", "The EBX repository is an H2 database: H2 is meant for development and evaluation.",
                    "For a shared environment (test, UAT, production), move the repository to PostgreSQL, Oracle or SQL Server, reached through "
                            + "a connection pool of the application server (the data source jdbc/EBX_REPOSITORY). Plan the move of the content with ON EBX support."));
        }
        if ("direct".equals(cs.mode()) && !h2) {
            a.add(new Snapshot.Advice("INFO", "database", "EBX connects to its repository from ebx.properties (ebx.persistence.url), without a connection pool of the application server.",
                    "Define the data source jdbc/EBX_REPOSITORY with a pool in the application server (Tomcat: conf/context.xml or the context file of EBX), "
                            + "then remove ebx.persistence.url from ebx.properties. A pool can be sized, tests its connections, recovers after a database "
                            + "restart, and this service can then show how it is used."));
        }
        if (cs.waiting() >= 2) {
            a.add(new Snapshot.Advice("WARNING", "database", cs.waiting() + " threads are waiting for a database connection.",
                    "The pool is full: raise its maximum, or find the requests that hold connections for long (Stuck threads, and the database's long queries)."));
        }
        String stale = human(cfg.thresholdsInUse().getStaleConnectionAfter().toSeconds());
        for (Snapshot.DataSourceUse d : cs.dataSources()) {
            String n = d.name();
            Snapshot.Sessions ss = d.sharedWith() == null ? d.sessions() : null;
            Snapshot.Pool p = d.pool();
            if (ss != null && "OK".equals(ss.status())) {
                if (ss.idleInTransaction() > 0 && ss.oldestIdleInTransactionSeconds() != null
                        && ss.oldestIdleInTransactionSeconds() >= cfg.thresholdsInUse().getIdleInTransactionAfter().toSeconds()) {
                    String age = human(ss.oldestIdleInTransactionSeconds());
                    a.add(new Snapshot.Advice("WARNING", "database", ss.idleInTransactionHost() != null
                            ? "A connection of " + n + " from " + ss.idleInTransactionHost() + " has been idle in a transaction for " + age + "."
                            : "A connection of " + n + " has been idle in a transaction for " + age + ".",
                            "Some code opened a transaction and did not end it: it holds locks, so other requests wait, and on PostgreSQL it stops the "
                                    + "database's clean-up. A thread dump in Diagnostics shows which code; if it stays, end that session in the database."));
                }
                if (ss.stale() >= 5) {
                    a.add(new Snapshot.Advice("INFO", "database", ss.stale() + " connections of " + n + " have been idle for more than " + stale + ".",
                            p != null ? "The pool keeps more connections than EBX needs: let it close idle ones (Tomcat: timeBetweenEvictionRunsMillis and "
                                    + "minEvictableIdleTimeMillis, or a lower maxIdle; JBoss: idle-timeout-minutes)."
                                    : "EBX keeps them open itself: a pool of the application server can close idle connections."));
                }
                if (ss.databaseMax() != null && ss.databaseMax() > 0 && ss.databaseTotal() != null && ss.databaseTotal() * 10 >= ss.databaseMax() * 9) {
                    a.add(new Snapshot.Advice("WARNING", "database", "The database holds " + ss.databaseTotal() + " of its " + ss.databaseMax() + " connections.",
                            "New connections will soon be refused: lower the pools of EBX and of other programs, or raise the database's limit "
                                    + "(max_connections on PostgreSQL, sessions on Oracle)."));
                }
                if (p != null && p.max() != null && p.max() > 0 && ss.total() > p.max() + 2 && ss.byHost().isEmpty()) {
                    a.add(new Snapshot.Advice("INFO", "database", "The database shows " + ss.total() + " sessions of the user of " + n
                            + ", more than its pool allows (" + p.max() + ").",
                            "Another program, or another EBX, signs in with the same database user: give each its own user, so their connections can be told apart."));
                }
            } else if (ss != null && "NOT_CHECKED".equals(ss.status())) {
                a.add(new Snapshot.Advice("INFO", "database", "The connections of " + n + " could not be looked at in the database.", ss.error()));
            }
            if (p == null) {
                continue;
            }
            if (p.max() != null && p.max() > 0 && d.fullMinutes() >= 3) {
                a.add(new Snapshot.Advice("WARNING", "database", n + " was full for " + d.fullMinutes() + " minutes in the last 24 hours.",
                        "Requests then wait for a connection. Raise its maximum, or look at the slow queries that hold connections "
                                + "(Stuck threads, and the database's long queries)."));
            } else if (p.max() != null && p.max() >= LARGE_POOL && d.peakDays() >= SIZING_DAYS) {
                double peak = d.dailyPeaks().stream().filter(v -> v != null).mapToDouble(Double::doubleValue).max().orElse(0);
                if (peak * 4 <= p.max()) {
                    long suggest = Math.max(10, Math.round(Math.ceil(peak * 2 / 5) * 5));
                    a.add(new Snapshot.Advice("INFO", "database", "In " + d.peakDays() + " days " + n + " never had more than " + Math.round(peak)
                            + " connections in use; its maximum is " + p.max() + ".",
                            "A maximum of about " + suggest + " is enough and frees database resources."));
                }
            }
            if (Boolean.FALSE.equals(p.validates())) {
                a.add(new Snapshot.Advice("INFO", "database", n + " does not test its connections before use.",
                        "After a database restart or a network cut EBX would get broken connections: set testOnBorrow=true with validationQuery="
                                + EbxPropertiesReader.validationQuery("jdbc:" + (d.product() == null ? "postgresql" : d.product()) + ":") + " (Tomcat), "
                                + "or validate-on-match (JBoss)."));
            }
            // below production with H2 (EBX on H2 directly from ebx.properties, or a pool in front of H2) it would be noise
            if (p.maxWaitMs() != null && p.maxWaitMs() < 0 && (prod || !(h2 || "h2".equals(d.product())))) {
                a.add(new Snapshot.Advice("INFO", "database", "Requests wait without limit when " + n + " is full.",
                        "Set maxWaitMillis (Tomcat), for example 30000, so a request fails with a clear error instead of hanging."));
            }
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

    /**
     * A tip, never an alert, when the processors of EBX's machine are held well below their speed (a limit under 90 %
     * of it): the Windows power plan or heat, or a BIOS limit on Linux. A normal power-saving that speeds up under load
     * is not reported: only a limit is.
     */
    static void cpuAdvice(Snapshot.Platform p, List<Snapshot.Advice> a) {
        Snapshot.Cpu cpu = p == null ? null : p.cpu();
        if (cpu == null || !cpu.heldBack()) {
            return;
        }
        a.add(new Snapshot.Advice("INFO", "cpu", "The processors are held at " + cpu.limitMhz() + " MHz of their " + cpu.topMhz() + " MHz.",
                "windows".equals(cpu.limitBy())
                        ? "Set the Windows power plan of this server to High performance (or the maximum processor state to 100 %), and "
                                + "check its cooling. A held-back processor slows every request of EBX."
                        : "Ask the server team to check the BIOS power settings of this server (a power-saving profile) and its cooling. "
                                + "A held-back processor slows every request of EBX."));
    }
}
