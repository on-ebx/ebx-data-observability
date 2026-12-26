package com.on.ebx.observability.collect;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * What a failed line of the Test button (environment wizard and first-run setup) means and what to do, in plain words,
 * from the technical error of that line. Every text is a fixed sentence (no values), so the screens show it in the
 * chosen language from messages*.properties ({@link #TEXTS}, checked by TestAdviceTest). The technical error stays
 * shown in small, for whoever needs it.
 */
public final class TestAdvice {

    static final String NOTHING_ANSWERS = "Nothing answers at this address. Check that EBX is started, and that the address and port are the ones of its server (for example http://localhost:8080).";
    static final String UNKNOWN_HOST = "This machine does not know the host name in the address. Check its spelling, or use the server's IP address.";
    static final String TOO_SLOW = "EBX did not answer in time. It may still be starting: test again in a minute. Otherwise a firewall may block the way from this machine.";
    static final String NOT_TRUSTED = "The HTTPS certificate of EBX is not trusted by the Java that runs this service. Trust it below, or use the plain HTTP address of EBX.";
    static final String NOT_EBX = "Something answers at this address, but not EBX. Check the port, and give the server address only (http://host:port), without /ebx at the end.";
    static final String NOT_READY = "EBX answers but is not ready: it may be starting, or a part of it failed. Test again in a minute; if it stays, look at EBX's kernel.log.";
    static final String STOPPED = "EBX runs but is stopped or waits for another EBX that holds the repository. Check EBX itself; this service only watches it.";
    static final String SIGN_IN_REFUSED = "EBX refused this user or password. Check them by signing in to EBX with the same account; it needs read access to the data to watch.";
    static final String DB_WINDOWS = "The database uses Windows sign-in (integratedSecurity=true), which this service cannot use as it is. Give a SQL Server user and password in the JDBC fields, or add Microsoft's mssql-jdbc_auth library to this service (see the README).";
    static final String DB_LOGIN = "The database refused the user or password. Use the ones EBX uses (ebx.properties, or the server's jdbc/EBX_REPOSITORY), or a read-only account.";
    static final String DB_UNREACHABLE = "The database server cannot be reached from this machine. Check its host and port in the JDBC URL, and a firewall between this machine and the database.";
    static final String DB_MISSING = "The database named in the JDBC URL does not exist on that server. Check its name.";
    static final String DB_H2_LOCKED = "EBX keeps its embedded H2 database file open, so it cannot be checked from here. Untick Check its database.";
    static final String DB_NO_DRIVER = "This service has no database driver for this JDBC URL. It reads PostgreSQL, Oracle, SQL Server and H2 (jdbc:postgresql:, jdbc:oracle:, jdbc:sqlserver:, jdbc:h2:).";
    static final String JMX_NOT_FOUND = "The Java process of EBX was not found on this machine. This service must run under the same OS account (and group on Linux) as EBX's server; or check the project folder and port in the memory settings, or use a JMX port.";
    static final String JMX_REFUSED = "Nothing answers on the JMX port. Check the host and port, and that EBX's Java was started with the JMX options.";
    static final String JMX_LOGIN = "The JMX port refused the user or password. Use the ones set for EBX's Java (jmxremote.password).";
    static final String FOLDER = "This folder does not exist, or the OS account of this service cannot read it. Check the path, and give that account read access.";

    /** Every sentence this class gives, for the translation check. */
    static final List<String> TEXTS = List.of(NOTHING_ANSWERS, UNKNOWN_HOST, TOO_SLOW, NOT_TRUSTED, NOT_EBX, NOT_READY, STOPPED,
            SIGN_IN_REFUSED, DB_WINDOWS, DB_LOGIN, DB_UNREACHABLE, DB_MISSING, DB_H2_LOCKED, DB_NO_DRIVER, JMX_NOT_FOUND, JMX_REFUSED,
            JMX_LOGIN, FOLDER);

    private static final Pattern REFUSED = Pattern.compile("connectexception|connection refused|connect timed out|no route to host|network is unreachable");
    private static final Pattern SLOW = Pattern.compile("timeout|timed out");

    private TestAdvice() { }

    /** The advice for each failed line of a test result (health, signIn, database, jmx, logs, serverLogs); empty when all is well. */
    public static Map<String, String> of(EnvironmentCheck.Result r) {
        Map<String, String> m = new LinkedHashMap<>();
        if (r.health() != null && !"UP".equals(r.health().status())) {
            put(m, "health", health(r.health().httpStatus(), r.health().error()));
        }
        if (r.signIn() != null && !"OK".equals(r.signIn().status()) && !"OFF".equals(r.signIn().status())) {
            put(m, "signIn", signIn(r.signIn().status(), r.signIn().error()));
        }
        if (r.database() != null && ("DOWN".equals(r.database().status()) || "ERROR".equals(r.database().status()))) {
            put(m, "database", database(r.database().error()));
        }
        if (r.jmx() != null && !"OK".equals(r.jmx().status())) {
            put(m, "jmx", jmx(r.jmx().error()));
        }
        if (r.logs() != null && r.logs().startsWith("folder not found")) {
            m.put("logs", FOLDER);
        }
        if (r.serverLogs() != null && r.serverLogs().startsWith("folder not found")) {
            m.put("serverLogs", FOLDER);
        }
        return m;
    }

    private static void put(Map<String, String> m, String key, String advice) {
        if (advice != null) {
            m.put(key, advice);
        }
    }

    static String health(int http, String error) {
        String e = low(error);
        if (e.contains("pkix") || e.contains("certification path") || e.contains("sslhandshake") || e.contains("certificate")) {
            return NOT_TRUSTED;
        }
        if (e.contains("unknownhost") || e.contains("unresolved") || e.contains("name or service not known")) {
            return UNKNOWN_HOST;
        }
        if (http == 0 && REFUSED.matcher(e).find()) {
            return e.contains("timed out") && !e.contains("connect timed out") ? TOO_SLOW : NOTHING_ANSWERS;
        }
        if (http == 0 && SLOW.matcher(e).find()) {
            return TOO_SLOW;
        }
        if (http == 404 || http == 401 || http == 403 || http == 405) {
            return NOT_EBX;
        }
        if (http == 503 || http >= 500) {
            return NOT_READY;
        }
        if (e.contains("standby") || e.contains("stopped") || e.contains("another ebx holds")) {
            return STOPPED;
        }
        return null;
    }

    static String signIn(String status, String error) {
        if ("AUTH".equals(status)) {
            return SIGN_IN_REFUSED;
        }
        return health(0, error);
    }

    static String database(String error) {
        String e = low(error);
        if (e.contains("integrated authentication")) {
            return DB_WINDOWS;
        }
        if (e.contains("login failed") || e.contains("password authentication failed") || e.contains("ora-01017") || e.contains("access denied")
                || e.contains("wrong user name or password") || e.contains("invalid username/password")) {
            return DB_LOGIN;
        }
        if (e.contains("database may be already in use") || e.contains("locked by another process")) {
            return DB_H2_LOCKED;
        }
        if (e.contains("no suitable driver")) {
            return DB_NO_DRIVER;
        }
        if (e.contains("does not exist") || e.contains("cannot open database") || e.contains("ora-12514") || e.contains("unknown database")) {
            return DB_MISSING;
        }
        if (REFUSED.matcher(e).find() || SLOW.matcher(e).find() || e.contains("tcp/ip connection") || e.contains("unknownhost")
                || e.contains("ora-12541") || e.contains("io error")) {
            return DB_UNREACHABLE;
        }
        return null;
    }

    static String jmx(String error) {
        String e = low(error);
        if (e.contains("no local java process") || e.contains("cannot attach") || e.contains("attachnotsupported") || e.contains("same os user")) {
            return JMX_NOT_FOUND;
        }
        if (e.contains("authentication failed") || e.contains("invalid credentials") || e.contains("securityexception")) {
            return JMX_LOGIN;
        }
        if (REFUSED.matcher(e).find() || e.contains("non-jrmp") || e.contains("no such object")) {
            return JMX_REFUSED;
        }
        return null;
    }

    private static String low(String s) {
        return s == null ? "" : s.toLowerCase(Locale.ROOT);
    }
}
