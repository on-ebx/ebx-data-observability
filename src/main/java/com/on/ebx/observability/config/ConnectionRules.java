package com.on.ebx.observability.config;

import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What a database address or a JMX client jar may be. Both come from the settings (or from ebx.properties and the
 * application server's datasource), and both can make the service run code: some JDBC parameters load a class or run a
 * script while connecting (H2 INIT=RUNSCRIPT, PostgreSQL socketFactory, SQL Server trustManagerClass...), and a client
 * jar is loaded into the service. So only the databases EBX runs on are accepted, without those parameters, and only
 * the JBoss / WildFly client jars.
 */
public final class ConnectionRules {

    /** The databases EBX runs on (SAP HANA is reported as not supported elsewhere). */
    private static final List<String> SCHEMES = List.of("jdbc:postgresql:", "jdbc:oracle:", "jdbc:sqlserver:", "jdbc:h2:");

    /** name=value pairs after ?, & or ; (PostgreSQL, Oracle, SQL Server and H2 styles). */
    private static final Pattern PARAM = Pattern.compile("[?&;]\\s*([A-Za-z0-9_.\\-]+)\\s*=");

    /** The JMX client jars of JBoss EAP and WildFly (bin/client/jboss-client.jar, or the all-in-one client). */
    private static final Pattern CLIENT_JAR = Pattern.compile("(?i)(jboss-client|wildfly-client-all)[\\w.\\-]*\\.jar");

    private ConnectionRules() {
    }

    /** Why this JDBC address is refused, or null when it may be used. */
    public static String jdbcProblem(String url) {
        if (url == null || url.isBlank()) {
            return "No database address.";
        }
        String u = url.trim();
        for (int i = 0; i < u.length(); i++) {
            if (Character.isISOControl(u.charAt(i))) {
                return "The database address contains a line break or another control character.";
            }
        }
        String lower = u.toLowerCase(Locale.ROOT);
        if (SCHEMES.stream().noneMatch(lower::startsWith)) {
            return "Only PostgreSQL, Oracle, SQL Server and H2 database addresses are accepted (jdbc:postgresql:, jdbc:oracle:, "
                    + "jdbc:sqlserver:, jdbc:h2:).";
        }
        if (lower.startsWith("jdbc:h2:") && (lower.contains("runscript") || lower.contains("create alias") || lower.contains("create trigger"))) {
            return "This H2 database address runs a script or Java code while connecting; it is not accepted.";
        }
        Matcher m = PARAM.matcher(u);
        while (m.find()) {
            String name = m.group(1);
            if (dangerous(name.toLowerCase(Locale.ROOT))) {
                return "The database address parameter '" + name + "' is not accepted: it can load a class, run a script or write a "
                        + "file while connecting.";
            }
        }
        return null;
    }

    /**
     * Parameters that load a class, run a script or write a file while connecting: H2 INIT; PostgreSQL socketFactory,
     * sslfactory, sslhostnameverifier, sslpasswordcallback, authenticationPluginClassName, loggerFile; SQL Server
     * socketFactoryClass, trustManagerClass, accessTokenCallbackClass and their constructor arguments; Oracle class names.
     */
    static boolean dangerous(String name) {
        return name.equals("init")
                || name.contains("factory")
                || name.endsWith("class")
                || name.contains("classname")
                || name.contains("callback")
                || name.contains("verifier")
                || name.contains("constructorarg")
                || name.startsWith("logger")
                || name.equals("trace_level_file");
    }

    /**
     * Connects to an accepted JDBC address within the timeout; a refused one is an {@link SQLException} like any
     * connection problem. The timeout goes to the driver of this connection only (DriverManager.setLoginTimeout would
     * change it for every connection made at the same time by other checks).
     */
    public static Connection connect(String url, Properties props, Duration timeout) throws SQLException {
        String problem = jdbcProblem(url);
        if (problem != null) {
            throw new SQLException(problem);
        }
        return DriverManager.getConnection(url.trim(), named(url.trim(), withTimeout(url.trim(), props, timeout)));
    }

    /** The name this service gives its own database sessions, so they are told apart from EBX's (see DbSessions). */
    public static final String APPLICATION_NAME = "EBX Observability";

    /** The connection named {@value #APPLICATION_NAME} in the database's session list, where the driver allows it. */
    static Properties named(String url, Properties p) {
        String lower = url.toLowerCase(Locale.ROOT);
        if (lower.startsWith("jdbc:postgresql:")) {
            putUnlessInUrl(p, lower, "ApplicationName", APPLICATION_NAME);
        } else if (lower.startsWith("jdbc:sqlserver:")) {
            putUnlessInUrl(p, lower, "applicationName", APPLICATION_NAME);
        } else if (lower.startsWith("jdbc:oracle:")) {
            putUnlessInUrl(p, lower, "v$session.program", APPLICATION_NAME);
        }
        return p;
    }

    /** Longest wait for any answer of the database once connected, at least (a query timeout needs the network to cancel). */
    static final Duration MIN_READ_TIMEOUT = Duration.ofSeconds(60);

    /**
     * The driver's own connect timeout and read timeout, unless the address already sets them. The read timeout (three
     * times the connect timeout, at least {@link #MIN_READ_TIMEOUT}) ends a query whose connection was dropped without a
     * reset: a query timeout alone cannot, since cancelling it needs the same network.
     */
    static Properties withTimeout(String url, Properties props, Duration timeout) {
        Properties p = new Properties();
        if (props != null) {
            p.putAll(props);
        }
        if (timeout == null || timeout.isZero() || timeout.isNegative()) {
            return p;
        }
        String sec = String.valueOf(Math.max(1, timeout.toSeconds()));
        Duration read = timeout.multipliedBy(3).compareTo(MIN_READ_TIMEOUT) < 0 ? MIN_READ_TIMEOUT : timeout.multipliedBy(3);
        String lower = url.toLowerCase(Locale.ROOT);
        if (lower.startsWith("jdbc:postgresql:")) {
            putUnlessInUrl(p, lower, "connectTimeout", sec);
            putUnlessInUrl(p, lower, "loginTimeout", sec);
            putUnlessInUrl(p, lower, "socketTimeout", String.valueOf(read.toSeconds()));
        } else if (lower.startsWith("jdbc:sqlserver:")) {
            putUnlessInUrl(p, lower, "loginTimeout", sec);
            putUnlessInUrl(p, lower, "socketTimeout", String.valueOf(read.toMillis()));
        } else if (lower.startsWith("jdbc:oracle:")) {
            putUnlessInUrl(p, lower, "oracle.net.CONNECT_TIMEOUT", String.valueOf(Math.max(1000, timeout.toMillis())));
            putUnlessInUrl(p, lower, "oracle.jdbc.ReadTimeout", String.valueOf(read.toMillis()));
        }
        return p;
    }

    private static void putUnlessInUrl(Properties p, String lowerUrl, String name, String value) {
        if (!lowerUrl.contains(name.toLowerCase(Locale.ROOT) + "=") && !p.containsKey(name)) {
            p.setProperty(name, value);
        }
    }

    /** Why this JMX client jar is refused, or null when it may be loaded (null or blank: none is used). */
    public static String clientJarProblem(String jar) {
        if (jar == null || jar.isBlank()) {
            return null;
        }
        Path f;
        try {
            f = Path.of(jar.trim());
        } catch (RuntimeException e) {
            return "JMX client jar: not a valid file path.";
        }
        if (f.getFileName() == null || !CLIENT_JAR.matcher(f.getFileName().toString()).matches()) {
            return "Only the JBoss EAP / WildFly JMX client is loaded: the server's bin/client/jboss-client.jar (or wildfly-client-all*.jar).";
        }
        if (!Files.isRegularFile(f, LinkOption.NOFOLLOW_LINKS)) {
            return "JMX client jar not found (or a link): " + jar.trim() + ".";
        }
        return null;
    }
}
