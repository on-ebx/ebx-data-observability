package com.on.ebx.observability.collect;

import org.springframework.stereotype.Component;

import javax.management.MBeanServerConnection;
import javax.management.ObjectName;
import javax.management.remote.JMXConnector;
import javax.management.remote.JMXConnectorFactory;
import javax.management.remote.JMXServiceURL;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Properties;

/**
 * Finds Java processes on this machine and opens their local JMX connector,
 * the way VisualVM does (Attach API, no JMX port needed). Works when this
 * service runs on the same host, with a JDK, under the same OS user as the
 * Tomcat that runs EBX. The Attach API is used by reflection so the module
 * still starts on a runtime without jdk.attach (local mode then reports why).
 *
 * <p>A process is selected by any combination of: its process id, a text or
 * folder (for example the project root C:/on/ebx/FT) found in its name, working
 * folder, ebx.home, ebx.properties or catalina.base (relative paths are resolved
 * against the process's working folder), and the HTTP port of its Tomcat connector.
 */
@Component
public class LocalJvmLocator {

    public record LocalJvm(String pid, String displayName, boolean ebx, String ebxHome, String catalinaBase,
                           String workingDir, List<Integer> httpPorts, String javaVersion, String error) { }

    private static final String VM = "com.sun.tools.attach.VirtualMachine";
    private static final String DESCRIPTOR = "com.sun.tools.attach.VirtualMachineDescriptor";

    public boolean available() {
        try {
            Class.forName(VM);
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        }
    }

    /** Lists local JVMs; EBX ones are flagged, and Tomcat ones show their HTTP connector ports. */
    public List<LocalJvm> list() {
        List<LocalJvm> out = new ArrayList<>();
        if (!available()) {
            out.add(new LocalJvm(null, null, false, null, null, null, List.of(), null,
                    "The Attach API (jdk.attach) is not available: run this service with a JDK, not a JRE."));
            return out;
        }
        String self = String.valueOf(ProcessHandle.current().pid());
        try {
            for (Object d : descriptors()) {
                String pid = id(d);
                if (pid.equals(self)) {
                    continue;
                }
                String name = displayName(d);
                try {
                    Properties p = systemProperties(d);
                    boolean tomcat = p.getProperty("catalina.base") != null;
                    List<Integer> ports = tomcat ? httpPorts(startAgent(d)) : List.of();
                    out.add(new LocalJvm(pid, name, isEbx(p), absolute(p, "ebx.home"), absolute(p, "catalina.base"),
                            p.getProperty("user.dir"), ports, p.getProperty("java.version"), null));
                } catch (Exception e) {
                    out.add(new LocalJvm(pid, name, false, null, null, null, List.of(), null, "cannot attach: " + rootMessage(e)));
                }
            }
        } catch (Exception e) {
            out.add(new LocalJvm(null, null, false, null, null, null, List.of(), null, "cannot list local JVMs: " + rootMessage(e)));
        }
        return out;
    }

    /** Same as {@link #connectorAddress(String, Integer)} without an HTTP port. */
    public String connectorAddress(String match) throws Exception {
        return connectorAddress(match, null);
    }

    /**
     * Local JMX connector address of the JVM that matches every criterion given:
     * {@code match} = process id, or text / folder found in the process (blank = any JVM running EBX);
     * {@code httpPort} = a Tomcat HTTP connector port (null = any).
     */
    public String connectorAddress(String match, Integer httpPort) throws Exception {
        if (!available()) {
            throw new IllegalStateException("The Attach API (jdk.attach) is not available: run this service with a JDK.");
        }
        String self = String.valueOf(ProcessHandle.current().pid());
        String m = match == null ? "" : match.trim();
        boolean byPid = !m.isEmpty() && m.chars().allMatch(Character::isDigit);
        String needle = norm(m);
        for (Object d : descriptors()) {
            String pid = id(d);
            if (pid.equals(self) || (byPid && !pid.equals(m))) {
                continue;
            }
            Properties p;
            try {
                p = systemProperties(d);
            } catch (Exception e) {
                continue;
            }
            boolean textHit;
            if (byPid) {
                textHit = true;
            } else if (needle.isEmpty()) {
                textHit = isEbx(p);
            } else {
                textHit = norm(displayName(d)).contains(needle)
                        || norm(p.getProperty("user.dir")).contains(needle)
                        || norm(absolute(p, "ebx.home")).contains(needle)
                        || norm(absolute(p, "ebx.properties")).contains(needle)
                        || norm(absolute(p, "catalina.base")).contains(needle);
            }
            if (!textHit) {
                continue;
            }
            String address = startAgent(d);
            if (httpPort == null || httpPorts(address).contains(httpPort)) {
                return address;
            }
        }
        StringBuilder why = new StringBuilder("No local Java process");
        if (byPid) {
            why.append(" with id ").append(m);
        } else if (!needle.isEmpty()) {
            why.append(" matching '").append(match).append("'");
        } else {
            why.append(" running EBX");
        }
        if (httpPort != null) {
            why.append(" with an HTTP connector on port ").append(httpPort);
        }
        return fail(why.append(" was found (same OS user required)").toString());
    }

    private static String fail(String message) {
        throw new IllegalStateException(message);
    }

    /** HTTP/1.1 connector ports of the Tomcat behind a local connector address. */
    static List<Integer> httpPorts(String address) {
        List<Integer> ports = new ArrayList<>();
        List<Integer> secure = new ArrayList<>();
        if (address == null) {
            return ports;
        }
        try (JMXConnector c = JMXConnectorFactory.connect(new JMXServiceURL(address))) {
            MBeanServerConnection s = c.getMBeanServerConnection();
            for (ObjectName n : s.queryNames(new ObjectName("Catalina:type=Connector,*"), null)) {
                Object protocol;
                try {
                    protocol = s.getAttribute(n, "protocol");
                } catch (Exception e) {
                    protocol = null;
                }
                if (protocol != null && protocol.toString().toUpperCase(Locale.ROOT).contains("AJP")) {
                    continue;
                }
                String port = n.getKeyProperty("port");
                if (port != null && port.chars().allMatch(Character::isDigit)) {
                    boolean https;
                    try {
                        Object sec = s.getAttribute(n, "secure");
                        Object scheme = s.getAttribute(n, "scheme");
                        https = Boolean.TRUE.equals(sec) || "https".equalsIgnoreCase(String.valueOf(scheme));
                    } catch (Exception e) {
                        https = false;
                    }
                    // plain HTTP ports first: the address used for EBX's REST checks
                    (https ? secure : ports).add(Integer.parseInt(port));
                }
            }
            ports.addAll(secure);
        } catch (Exception ignored) {
            // not a Tomcat, or not reachable: no ports
        }
        return ports;
    }

    static boolean isEbx(Properties p) {
        return p.getProperty("ebx.properties") != null || p.getProperty("ebx.home") != null;
    }

    /** A system property holding a path, made absolute against the process's working folder. */
    static String absolute(Properties p, String key) {
        String v = p.getProperty(key);
        if (v == null || v.isBlank()) {
            return v;
        }
        String clean = v.trim();
        if (clean.length() > 1 && clean.startsWith("\"") && clean.endsWith("\"")) {
            clean = clean.substring(1, clean.length() - 1);
        }
        try {
            Path path = Path.of(clean);
            String wd = p.getProperty("user.dir");
            if (!path.isAbsolute() && wd != null) {
                path = Path.of(wd).resolve(path);
            }
            return path.normalize().toString();
        } catch (Exception e) {
            return clean;
        }
    }

    /** Lower case, forward slashes, no trailing slash: C:\On\EBX\FT\ and c:/on/ebx/ft compare equal. */
    static String norm(String s) {
        if (s == null) {
            return "";
        }
        String n = s.trim().replace('\\', '/').toLowerCase(Locale.ROOT);
        while (n.endsWith("/")) {
            n = n.substring(0, n.length() - 1);
        }
        return n;
    }

    private static List<?> descriptors() throws Exception {
        return (List<?>) Class.forName(VM).getMethod("list").invoke(null);
    }

    private static String id(Object descriptor) throws Exception {
        return (String) Class.forName(DESCRIPTOR).getMethod("id").invoke(descriptor);
    }

    private static String displayName(Object descriptor) throws Exception {
        return (String) Class.forName(DESCRIPTOR).getMethod("displayName").invoke(descriptor);
    }

    private static Properties systemProperties(Object descriptor) throws Exception {
        Object vm = attach(descriptor);
        try {
            return (Properties) Class.forName(VM).getMethod("getSystemProperties").invoke(vm);
        } finally {
            detach(vm);
        }
    }

    private static String startAgent(Object descriptor) throws Exception {
        Object vm = attach(descriptor);
        try {
            return (String) Class.forName(VM).getMethod("startLocalManagementAgent").invoke(vm);
        } finally {
            detach(vm);
        }
    }

    private static Object attach(Object descriptor) throws Exception {
        return Class.forName(VM).getMethod("attach", Class.forName(DESCRIPTOR)).invoke(null, descriptor);
    }

    private static void detach(Object vm) {
        try {
            Class.forName(VM).getMethod("detach").invoke(vm);
        } catch (Exception ignored) {
            // already detached
        }
    }

    private static String rootMessage(Throwable e) {
        Throwable t = e;
        while (t.getCause() != null && t.getCause() != t) {
            t = t.getCause();
        }
        return t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
    }
}
