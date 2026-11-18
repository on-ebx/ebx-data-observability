package com.on.ebx.observability.collect;

import com.on.ebx.observability.config.ObsConfig;

import javax.management.MBeanServerConnection;
import javax.management.ObjectName;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The application servers EBX supports (EBX administration guide, "Supported environments"): Tomcat 10.1,
 * JBoss EAP 8 (WildFly, its open-source base, works the same) and WebSphere Liberty 23 or later (Open Liberty too).
 * What differs between them for monitoring: how the server is recognized, where its logs are and which files to follow,
 * and the JMX names of its request threads, connectors, sessions and connection pools (read in {@link JmxProbe}).
 */
public enum AppServer {

    TOMCAT("tomcat", "Tomcat"),
    JBOSS("jboss", "JBoss"),
    LIBERTY("liberty", "Liberty");

    private final String id;
    private final String label;

    AppServer(String id, String label) {
        this.id = id;
        this.label = label;
    }

    /** tomcat, jboss or liberty: in properties, JSON and event sources */
    public String id() { return id; }

    /** Short name for screens: Tomcat, JBoss, Liberty */
    public String label() { return label; }

    /** The type set in the properties, or null for auto. */
    public static AppServer of(String type) {
        if (type == null) {
            return null;
        }
        return switch (type.trim().toLowerCase(Locale.ROOT)) {
            case "tomcat" -> TOMCAT;
            case "jboss", "wildfly", "eap", "jboss-eap" -> JBOSS;
            case "liberty", "websphere", "websphere-liberty", "open-liberty", "openliberty" -> LIBERTY;
            default -> null;
        };
    }

    /**
     * The server of an environment: the type set in its properties, else what JMX found, else what its log folder
     * holds, else Tomcat (the most common, and what this module supported first).
     */
    public static AppServer resolve(ObsConfig.Instance in, AppServer fromJmx) {
        AppServer set = in.getServer() == null ? null : of(in.getServer().effectiveType());
        if (set != null) {
            return set;
        }
        if (fromJmx != null) {
            return fromJmx;
        }
        String dir = in.getServer() == null ? null : in.getServer().getLogDir();
        AppServer fromLogs = dir == null ? null : fromLogDir(Path.of(dir));
        return fromLogs != null ? fromLogs : TOMCAT;
    }

    // ---------------------------------------------------------------- recognizing the server

    /** From a JVM's system properties (local attach, or the Runtime MBean), or null when it is none of the three. */
    public static AppServer fromProperties(Properties p) {
        if (p == null) {
            return null;
        }
        if (p.getProperty("catalina.base") != null || p.getProperty("catalina.home") != null) {
            return TOMCAT;
        }
        if (p.getProperty("jboss.home.dir") != null || p.getProperty("jboss.server.base.dir") != null) {
            return JBOSS;
        }
        String cmd = p.getProperty("sun.java.command", "");
        if (p.getProperty("wlp.install.dir") != null || p.getProperty("wlp.user.dir") != null || cmd.contains("ws-server.jar")) {
            return LIBERTY;
        }
        if (cmd.contains("jboss-modules.jar")) {
            return JBOSS;
        }
        if (cmd.contains("org.apache.catalina.startup.Bootstrap")) {
            return TOMCAT;
        }
        return null;
    }

    /** From the MBeans the server registers, or null. */
    public static AppServer fromMBeans(MBeanServerConnection c) {
        if (any(c, "Catalina:type=Server")) {
            return TOMCAT;
        }
        if (any(c, "jboss.as:management-root=server") || any(c, "jboss.root:*")) {
            return JBOSS;
        }
        if (any(c, "WebSphere:feature=kernel,name=ServerInfo") || any(c, "WebSphere:*")) {
            return LIBERTY;
        }
        return null;
    }

    /** From the files in its log folder: catalina / localhost_access_log, server.log, messages.log. */
    public static AppServer fromLogDir(Path dir) {
        if (dir == null || !Files.isDirectory(dir)) {
            return null;
        }
        try (var files = Files.list(dir)) {
            AppServer found = null;
            for (Path f : (Iterable<Path>) files::iterator) {
                String n = f.getFileName().toString();
                if (n.startsWith("catalina") || n.startsWith("localhost_access_log")) {
                    return TOMCAT;
                }
                if (n.equals("messages.log")) {
                    found = LIBERTY;
                } else if (n.equals("server.log") && found == null) {
                    found = JBOSS;
                }
            }
            return found;
        } catch (Exception e) {
            return null;
        }
    }

    // ---------------------------------------------------------------- folders

    /** The server's own folder (catalina.base, jboss.server.base.dir, Liberty's server output folder), or null. */
    public String baseDir(Properties p) {
        return switch (this) {
            case TOMCAT -> LocalJvmLocator.absolute(p, "catalina.base");
            case JBOSS -> first(LocalJvmLocator.absolute(p, "jboss.server.base.dir"), LocalJvmLocator.absolute(p, "jboss.home.dir"));
            case LIBERTY -> first(LocalJvmLocator.absolute(p, "server.output.dir"), libertyServerDir(p), p.getProperty("user.dir"));
        };
    }

    /** The server's log folder as its system properties give it, or null. */
    public String logDir(Properties p) {
        String found = switch (this) {
            case TOMCAT -> child(LocalJvmLocator.absolute(p, "catalina.base"), "logs");
            case JBOSS -> first(LocalJvmLocator.absolute(p, "jboss.server.log.dir"), child(LocalJvmLocator.absolute(p, "jboss.server.base.dir"), "log"));
            case LIBERTY -> first(LocalJvmLocator.absolute(p, "com.ibm.ws.logging.log.directory"),
                    child(LocalJvmLocator.absolute(p, "server.output.dir"), "logs"), child(libertyServerDir(p), "logs"),
                    child(p.getProperty("user.dir"), "logs"));
        };
        return found != null && Files.isDirectory(Path.of(found)) ? found : null;
    }

    /** wlp.user.dir/servers/&lt;server name&gt;: the name is the first word after ws-server.jar in the command. */
    private static String libertyServerDir(Properties p) {
        String user = LocalJvmLocator.absolute(p, "wlp.user.dir");
        String name = p.getProperty("wlp.server.name");
        if (name == null) {
            String cmd = p.getProperty("sun.java.command", "");
            int i = cmd.indexOf("ws-server.jar");
            if (i >= 0) {
                String[] rest = cmd.substring(i + "ws-server.jar".length()).trim().split("\\s+");
                name = rest.length > 0 && !rest[0].isEmpty() && !rest[0].startsWith("-") ? rest[0] : null;
            }
        }
        if (user == null || name == null) {
            return null;
        }
        return Path.of(user, "servers", name).toString();
    }

    private static String child(String dir, String name) {
        return dir == null ? null : Path.of(dir, name).toString();
    }

    private static String first(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank() && Files.isDirectory(Path.of(v))) {
                return v;
            }
        }
        for (String v : values) {
            if (v != null && !v.isBlank()) {
                return v;
            }
        }
        return null;
    }

    // ---------------------------------------------------------------- log files

    /** Liberty's rotated files: messages_26.11.12_09.41.22.0.log */
    private static final Pattern LIBERTY_ROTATED = Pattern.compile(".*_\\d{2}\\.\\d{2}\\.\\d{2}_\\d{2}\\.\\d{2}\\.\\d{2}\\.\\d+\\.log$");
    /** Undertow's rotated access log: access_log.2026-11-11.log */
    private static final Pattern DATED = Pattern.compile(".*\\d{4}-\\d{2}-\\d{2}.*");

    /**
     * The files to follow in the log folder. Tomcat writes a new dated file each day, so dated files are followed.
     * JBoss and Liberty write to a fixed name and rename it when they rotate: the renamed copy is skipped, since its
     * lines were already read.
     */
    public boolean follows(String name, boolean withAccess) {
        if (withAccess && accessLog(name)) {
            return true;
        }
        return switch (this) {
            case TOMCAT -> name.endsWith(".log") || name.endsWith(".out");
            case JBOSS -> name.equals("server.log");
            case LIBERTY -> name.equals("messages.log");
        };
    }

    /** True for the access log: localhost_access_log.*.txt, access_log.log (Undertow), http_access.log (Liberty). */
    public boolean accessLog(String name) {
        return switch (this) {
            case TOMCAT -> name.startsWith("localhost_access_log") && name.endsWith(".txt");
            case JBOSS -> name.contains("access") && name.endsWith(".log") && !DATED.matcher(name).matches();
            case LIBERTY -> name.contains("access") && name.endsWith(".log") && !LIBERTY_ROTATED.matcher(name).matches();
        };
    }

    /** Event source of a log file: "tomcat:catalina.log" (dates dropped, so known-issue rules stay stable). */
    public String source(String file) {
        return id + ":" + file.replaceAll("[._-]?\\d{4}-\\d{2}-\\d{2}", "");
    }

    /**
     * A whole-number response time in the access log (%D) in milliseconds: Tomcat 10 and later and Undertow write
     * milliseconds, Liberty microseconds.
     */
    public double accessTimeToMs(double value) {
        return this == LIBERTY ? value / 1000d : value;
    }

    // ---------------------------------------------------------------- HTTP ports

    /** The ports a server listens on for web requests, split by protocol. */
    public record Ports(List<Integer> http, List<Integer> https) {
        /** All of them: plain HTTP first, then HTTPS. */
        public List<Integer> all() {
            List<Integer> out = new ArrayList<>(http);
            https.stream().filter(s -> !http.contains(s)).forEach(out::add);
            return out;
        }
    }

    /** The server's HTTP ports: plain HTTP first, then HTTPS. */
    public static List<Integer> httpPorts(MBeanServerConnection c) {
        return ports(c).all();
    }

    /** The server's HTTP and HTTPS ports (Tomcat connectors, JBoss listeners, Liberty endpoints; AJP left out). */
    public static Ports ports(MBeanServerConnection c) {
        Set<Integer> plain = new LinkedHashSet<>();
        Set<Integer> secure = new LinkedHashSet<>();
        for (ObjectName n : query(c, "Catalina:type=Connector,*")) {
            Object protocol = attr(c, n, "protocol");
            if (protocol != null && protocol.toString().toUpperCase(Locale.ROOT).contains("AJP")) {
                continue;
            }
            Integer port = number(n.getKeyProperty("port"));
            if (port != null) {
                boolean https = Boolean.TRUE.equals(attr(c, n, "secure")) || "https".equalsIgnoreCase(String.valueOf(attr(c, n, "scheme")));
                (https ? secure : plain).add(port);
            }
        }
        for (String kind : new String[] {"http-listener", "https-listener"}) {
            for (ObjectName n : query(c, "jboss.as:subsystem=undertow,server=*," + kind + "=*")) {
                Object binding = attr(c, n, "socketBinding");
                if (binding == null) {
                    continue;
                }
                for (ObjectName sb : query(c, "jboss.as:socket-binding-group=*,socket-binding=" + binding)) {
                    Object p = attr(c, sb, "boundPort");
                    if (p == null) {
                        p = attr(c, sb, "port");
                    }
                    if (p instanceof Number num && num.intValue() > 0) {
                        (kind.startsWith("https") ? secure : plain).add(num.intValue());
                    }
                }
            }
        }
        for (ObjectName n : query(c, "WebSphere:feature=channelfw,type=endpoint,*")) {
            Object p = attr(c, n, "Port");
            String name = String.valueOf(n.getKeyProperty("name"));
            if (p instanceof Number num && num.intValue() > 0) {
                (name.toLowerCase(Locale.ROOT).contains("ssl") ? secure : plain).add(num.intValue());
            }
        }
        List<Integer> https = new ArrayList<>(secure);
        https.removeAll(plain);
        return new Ports(new ArrayList<>(plain), https);
    }

    // ---------------------------------------------------------------- JMX helpers

    static boolean any(MBeanServerConnection c, String pattern) {
        return !query(c, pattern).isEmpty();
    }

    static Set<ObjectName> query(MBeanServerConnection c, String pattern) {
        try {
            return c.queryNames(new ObjectName(pattern), null);
        } catch (Exception e) {
            return Set.of();
        }
    }

    static Object attr(MBeanServerConnection c, ObjectName n, String attribute) {
        try {
            return c.getAttribute(n, attribute);
        } catch (Exception e) {
            return null;
        }
    }

    private static Integer number(String s) {
        return s != null && !s.isEmpty() && s.chars().allMatch(Character::isDigit) ? Integer.valueOf(s) : null;
    }
}
