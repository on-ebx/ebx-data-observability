package com.on.ebx.observability.collect;

import com.sun.jna.Native;
import net.bytebuddy.agent.VirtualMachine;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import javax.management.remote.JMXConnector;
import javax.management.remote.JMXConnectorFactory;
import javax.management.remote.JMXServiceURL;

/**
 * Finds Java processes on this machine and opens their local JMX connector,
 * the way VisualVM does (Attach API, no JMX port needed). Works when this
 * service runs on the same host, under the same OS user as the application
 * server (Tomcat, JBoss EAP / WildFly or Liberty) that runs EBX.
 *
 * <p>Two ways to attach, tried in this order:
 * <ol>
 *   <li>the JDK's Attach API (jdk.attach), used by reflection so the service also starts on a JRE;</li>
 *   <li>on a JRE without jdk.attach: Byte Buddy Agent, which speaks the same attach protocol in plain Java
 *       through JNA. Java processes are then found from the hsperfdata folder and the process list.</li>
 * </ol>
 *
 * <p>A process is selected by any combination of: its process id, a text or
 * folder (for example the project root C:/on/ebx/FT) found in its name, working
 * folder, ebx.home, ebx.properties or the server's folder (catalina.base, jboss.server.base.dir,
 * Liberty's server folder; relative paths are resolved against the process's working folder),
 * and an HTTP or HTTPS port the server listens on.
 */
@Component
public class LocalJvmLocator {

    /**
     * serverType: tomcat, jboss, liberty or null; serverBase: its folder; serverLogDir: its log folder (when found);
     * httpPorts: every port it serves web requests on (plain HTTP first, then HTTPS); httpsPorts: those that are HTTPS.
     */
    public record LocalJvm(String pid, String displayName, boolean ebx, String ebxHome, String serverType, String serverBase,
                           String serverLogDir, String workingDir, List<Integer> httpPorts, List<Integer> httpsPorts,
                           String javaVersion, String error) { }

    private static final Logger log = LoggerFactory.getLogger(LocalJvmLocator.class);
    private static final String VM = "com.sun.tools.attach.VirtualMachine";
    private static final String DESCRIPTOR = "com.sun.tools.attach.VirtualMachineDescriptor";
    static final String NOT_AVAILABLE = "Local Java processes cannot be reached: this Java has no Attach API (jdk.attach) "
            + "and the Byte Buddy fallback could not load JNA. Run the service with a JDK, or use a JMX port instead. On Linux, JNA "
            + "unpacks its native library into the temporary folder: when /tmp is mounted noexec, start the service with "
            + "-Djna.tmpdir=<a folder of this user that allows running programs>.";

    /** How this service attaches to other Java processes on this machine. */
    interface Attacher {
        String name();
        /** pid -> display name (main class or command) of the Java processes this user can see */
        Map<String, String> list() throws Exception;
        Properties systemProperties(String pid) throws Exception;
        String startLocalManagementAgent(String pid) throws Exception;
    }

    private volatile Attacher attacher;
    private volatile boolean resolved;

    /** True when local Java processes can be listed and attached to (JDK, or Byte Buddy on a JRE). */
    public boolean available() {
        return attacher() != null;
    }

    /** "JDK Attach API", "Byte Buddy (no JDK)", or null when neither works. */
    public String method() {
        Attacher a = attacher();
        return a == null ? null : a.name();
    }

    private Attacher attacher() {
        if (!resolved) {
            synchronized (this) {
                if (!resolved) {
                    attacher = jdkAvailable() ? new JdkAttacher() : ByteBuddyAttacher.create();
                    resolved = true;
                    log.info("Local Java process discovery: {}", attacher == null ? "not available (no jdk.attach, no JNA)" : attacher.name());
                }
            }
        }
        return attacher;
    }

    static boolean jdkAvailable() {
        try {
            Class.forName(VM);
            return true;
        } catch (ClassNotFoundException | LinkageError e) {
            return false;
        }
    }

    /** Lists local JVMs; EBX ones are flagged, and application servers show their type, folders and HTTP ports. */
    public List<LocalJvm> list() {
        List<LocalJvm> out = new ArrayList<>();
        Attacher a = attacher();
        if (a == null) {
            out.add(new LocalJvm(null, null, false, null, null, null, null, null, List.of(), List.of(), null, NOT_AVAILABLE));
            return out;
        }
        String self = String.valueOf(ProcessHandle.current().pid());
        try {
            for (Map.Entry<String, String> d : a.list().entrySet()) {
                String pid = d.getKey();
                if (pid.equals(self)) {
                    continue;
                }
                String name = d.getValue();
                try {
                    Properties p = a.systemProperties(pid);
                    name = displayName(name, p);
                    AppServer server = AppServer.fromProperties(p);
                    AppServer.Ports ports = server != null ? ports(a.startLocalManagementAgent(pid)) : new AppServer.Ports(List.of(), List.of());
                    out.add(new LocalJvm(pid, name, isEbx(p) || ebxDeployed(server == null ? null : server.baseDir(p)), absolute(p, "ebx.home"), server == null ? null : server.id(),
                            server == null ? null : server.baseDir(p), server == null ? null : server.logDir(p),
                            p.getProperty("user.dir"), ports.all(), ports.https(), p.getProperty("java.version"), null));
                } catch (Exception e) {
                    out.add(new LocalJvm(pid, name, false, null, null, null, null, null, List.of(), List.of(), null, "cannot attach: " + rootMessage(e)));
                }
            }
        } catch (Exception e) {
            out.add(new LocalJvm(null, null, false, null, null, null, null, null, List.of(), List.of(), null, "cannot list local JVMs: " + rootMessage(e)));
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
     * {@code httpPort} = an HTTP or HTTPS port the application server listens on (null = any).
     */
    public String connectorAddress(String match, Integer httpPort) throws Exception {
        Attacher a = attacher();
        if (a == null) {
            throw new IllegalStateException(NOT_AVAILABLE);
        }
        String self = String.valueOf(ProcessHandle.current().pid());
        String m = match == null ? "" : match.trim();
        boolean byPid = !m.isEmpty() && m.chars().allMatch(Character::isDigit);
        String needle = norm(m);
        // a folder given through a link (/opt/ebx -> /apps/ebx-6.2) is also compared as the folder it points to
        String needleReal = byPid || m.isEmpty() ? "" : norm(realPath(m));
        List<String> refused = new ArrayList<>();
        for (Map.Entry<String, String> d : a.list().entrySet()) {
            String pid = d.getKey();
            if (pid.equals(self) || (byPid && !pid.equals(m))) {
                continue;
            }
            Properties p;
            try {
                p = a.systemProperties(pid);
            } catch (Exception e) {
                // said in the error below: the process may be the EBX looked for
                String hint = attachHint(Path.of("/proc"), pid);
                refused.add("pid " + pid + " (" + d.getValue() + "): " + rootMessage(e) + (hint == null ? "" : " [" + hint + "]"));
                continue;
            }
            boolean textHit;
            if (byPid) {
                textHit = true;
            } else if (needle.isEmpty()) {
                AppServer server = AppServer.fromProperties(p);
                textHit = isEbx(p) || ebxDeployed(server == null ? null : server.baseDir(p));
            } else {
                textHit = norm(displayName(d.getValue(), p)).contains(needle) || folderHit(p.getProperty("user.dir"), needle, needleReal);
                for (String key : new String[] {"ebx.home", "ebx.properties", "catalina.base", "catalina.home", "jboss.server.base.dir", "jboss.home.dir",
                        "server.output.dir", "wlp.user.dir"}) {
                    textHit = textHit || folderHit(absolute(p, key), needle, needleReal);
                }
            }
            if (!textHit) {
                continue;
            }
            String address = a.startLocalManagementAgent(pid);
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
            why.append(" listening on HTTP or HTTPS port ").append(httpPort);
        }
        why.append(" was found");
        if (!refused.isEmpty()) {
            // the EBX looked for may be one of these: what refused it tells what to fix
            why.append("; ").append(refused.size()).append(refused.size() == 1 ? " Java process" : " Java processes").append(" could not be read: ")
                    .append(String.join("; ", refused.subList(0, Math.min(3, refused.size()))))
                    .append(". Reading a Java process needs the same OS user and the same primary group as the process (or root), and a process "
                            + "started without -XX:+DisableAttachMechanism; if its attach file in /tmp was cleaned away, restart EBX or use a JMX port");
        } else {
            why.append(" (same OS user and group required)");
        }
        return fail(why.toString());
    }

    /**
     * On Linux, why attaching to a process cannot work, read from {@code /proc}: another effective user or group than
     * this service (HotSpot accepts only the same user and group, or root), or -XX:+DisableAttachMechanism on its
     * command line. Null when nothing is found (or not on Linux).
     */
    static String attachHint(Path proc, String pid) {
        try {
            Path status = proc.resolve(pid).resolve("status");
            if (!Files.isReadable(status)) {
                return null;
            }
            List<String> why = new ArrayList<>();
            String[] mine = ids(proc.resolve("self").resolve("status"));
            String[] its = ids(status);
            if (mine != null && its != null && !"0".equals(mine[0])) {
                if (!mine[0].equals(its[0])) {
                    why.add("runs as another OS user (uid " + its[0] + ", this service " + mine[0] + ")");
                } else if (!mine[1].equals(its[1])) {
                    why.add("same OS user but another primary group (gid " + its[1] + ", this service " + mine[1]
                            + "): start this service with the group of EBX");
                }
            }
            Path cmdline = proc.resolve(pid).resolve("cmdline");
            if (Files.isReadable(cmdline) && new String(Files.readAllBytes(cmdline), StandardCharsets.UTF_8).contains("+DisableAttachMechanism")) {
                why.add("started with -XX:+DisableAttachMechanism: use a JMX port");
            }
            return why.isEmpty() ? null : String.join("; ", why);
        } catch (Exception e) {
            return null;
        }
    }

    /** Effective uid and gid (the second value of the Uid: and Gid: lines) of a /proc status file, else null. */
    static String[] ids(Path status) {
        try {
            String uid = null;
            String gid = null;
            for (String line : Files.readAllLines(status, StandardCharsets.UTF_8)) {
                String[] f = line.trim().split("\\s+");
                if (f.length > 2 && f[0].equals("Uid:")) {
                    uid = f[2];
                } else if (f.length > 2 && f[0].equals("Gid:")) {
                    gid = f[2];
                }
            }
            return uid == null || gid == null ? null : new String[] {uid, gid};
        } catch (Exception e) {
            return null;
        }
    }

    /** A folder of the process (as given, or as the link it is reached through points to) holds the needle. */
    static boolean folderHit(String folder, String needle, String needleReal) {
        if (folder == null || folder.isBlank()) {
            return false;
        }
        if (norm(folder).contains(needle)) {
            return true;
        }
        return !needleReal.isEmpty() && norm(realPath(folder)).contains(needleReal);
    }

    /** The real path of an existing folder (links followed), else null. */
    static String realPath(String folder) {
        try {
            Path p = Path.of(folder.trim());
            return Files.exists(p) ? p.toRealPath().toString() : null;
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * EBX deployed in the application server of a process, for an EBX started without the ebx.home or ebx.properties
     * system property (its location then set in the server's configuration): an ebx* application in webapps (Tomcat),
     * deployments (JBoss / WildFly), or apps / dropins (Liberty) of the server folder, or a Tomcat context file
     * conf/Catalina/&lt;host&gt;/ebx*.xml (an application whose folder is outside webapps).
     */
    static boolean ebxDeployed(String serverBase) {
        if (serverBase == null || serverBase.isBlank()) {
            return false;
        }
        for (String sub : new String[] {"webapps", "deployments", "apps", "dropins"}) {
            Path dir = Path.of(serverBase.trim(), sub);
            if (!Files.isDirectory(dir)) {
                continue;
            }
            try (Stream<Path> files = Files.list(dir)) {
                if (files.anyMatch(f -> f.getFileName().toString().toLowerCase(Locale.ROOT).startsWith("ebx"))) {
                    return true;
                }
            } catch (Exception ignored) {
                // not readable
            }
        }
        Path catalina = Path.of(serverBase.trim(), "conf", "Catalina");
        if (Files.isDirectory(catalina)) {
            try (Stream<Path> files = Files.find(catalina, 2, (f, attrs) -> attrs.isRegularFile()
                    && f.getFileName().toString().toLowerCase(Locale.ROOT).matches("ebx.*\\.xml"))) {
                return files.findAny().isPresent();
            } catch (Exception ignored) {
                // not readable
            }
        }
        return false;
    }

    /**
     * The Java processes of this OS user from the process table (all of them for root): those missing from the
     * hsperfdata folder of this machine's /tmp, such as an EBX whose service has a private /tmp (systemd PrivateTmp),
     * runs with -XX:-UsePerfData, or another temporary folder. The JDK, and the Byte Buddy fallback, still reach them through /proc/&lt;pid&gt;/root/tmp.
     */
    /**
     * The OS users other than this service's that run Java processes on this machine (EBX may be one of them), as far as
     * the system tells: on Windows the owner of another account's process is often not readable, and then not listed.
     */
    public static Set<String> otherJavaUsers() {
        String me = System.getProperty("user.name", "");
        Set<String> out = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        ProcessHandle.allProcesses().forEach(h -> {
            ProcessHandle.Info info = h.info();
            String user = info.user().orElse("");
            boolean mine = user.isEmpty() || user.equalsIgnoreCase(me) || user.toLowerCase(Locale.ROOT).endsWith("\\" + me.toLowerCase(Locale.ROOT));
            if (!mine && ByteBuddyAttacher.isJavaLauncher(info.command().orElse(""))) {
                out.add(user);
            }
        });
        return out;
    }

    static Map<String, String> javaProcesses() {
        Map<String, String> out = new LinkedHashMap<>();
        String me = System.getProperty("user.name", "");
        boolean root = "root".equals(me);
        ProcessHandle.allProcesses().forEach(h -> {
            ProcessHandle.Info info = h.info();
            String cmd = info.command().orElse("");
            String user = info.user().orElse("");
            // the user name may come with a domain (DOMAIN\name on Windows)
            boolean mine = user.isEmpty() || root || user.equalsIgnoreCase(me) || user.toLowerCase(Locale.ROOT).endsWith("\\" + me.toLowerCase(Locale.ROOT));
            if (mine && ByteBuddyAttacher.isJavaLauncher(cmd)) {
                out.putIfAbsent(String.valueOf(h.pid()), cmd);
            }
        });
        return out;
    }

    private static String fail(String message) {
        throw new IllegalStateException(message);
    }

    /** HTTP and HTTPS ports of the application server behind a local connector address (Tomcat, JBoss or Liberty). */
    static List<Integer> httpPorts(String address) {
        return ports(address).all();
    }

    static AppServer.Ports ports(String address) {
        if (address == null) {
            return new AppServer.Ports(List.of(), List.of());
        }
        try (JMXConnector c = JMXConnectorFactory.connect(new JMXServiceURL(address))) {
            return AppServer.ports(c.getMBeanServerConnection());
        } catch (Exception ignored) {
            // not reachable: no ports
            return new AppServer.Ports(List.of(), List.of());
        }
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

    /** The name a process gives itself (main class or jar), else what the process list says. */
    static String displayName(String listed, Properties p) {
        String cmd = p == null ? null : p.getProperty("sun.java.command");
        return cmd != null && !cmd.isBlank() ? cmd.trim() : listed;
    }

    // ---------------------------------------------------------------- 1. the JDK's Attach API
    /** jdk.attach by reflection, so this class also loads on a JRE. */
    static final class JdkAttacher implements Attacher {
        public String name() { return "JDK Attach API"; }

        public Map<String, String> list() throws Exception {
            Map<String, String> out = new LinkedHashMap<>();
            Class<?> desc = Class.forName(DESCRIPTOR);
            for (Object d : (List<?>) Class.forName(VM).getMethod("list").invoke(null)) {
                out.put((String) desc.getMethod("id").invoke(d), (String) desc.getMethod("displayName").invoke(d));
            }
            // also those missing from this /tmp (a private /tmp, -XX:-UsePerfData): the JDK attaches to them all the same
            javaProcesses().forEach(out::putIfAbsent);
            return out;
        }

        public Properties systemProperties(String pid) throws Exception {
            Object vm = attach(pid);
            try {
                return (Properties) Class.forName(VM).getMethod("getSystemProperties").invoke(vm);
            } finally {
                detach(vm);
            }
        }

        public String startLocalManagementAgent(String pid) throws Exception {
            Object vm = attach(pid);
            try {
                return (String) Class.forName(VM).getMethod("startLocalManagementAgent").invoke(vm);
            } finally {
                detach(vm);
            }
        }

        private static Object attach(String pid) throws Exception {
            return Class.forName(VM).getMethod("attach", String.class).invoke(null, pid);
        }

        private static void detach(Object vm) {
            try {
                Class.forName(VM).getMethod("detach").invoke(vm);
            } catch (Exception ignored) {
                // already detached
            }
        }
    }

    // ---------------------------------------------------------------- 2. backup: Byte Buddy Agent (JRE)
    /**
     * Byte Buddy Agent's {@code VirtualMachine}: the HotSpot (or OpenJ9) attach protocol
     * in plain Java over JNA (Unix socket, Windows named pipe). Used only when jdk.attach is missing.
     */
    static final class ByteBuddyAttacher implements Attacher {
        private final Class<? extends VirtualMachine> type;

        private ByteBuddyAttacher(Class<? extends VirtualMachine> type) {
            this.type = type;
        }

        /** Null when Byte Buddy or JNA (or its native library for this OS) cannot be loaded. */
        static ByteBuddyAttacher create() {
            try {
                Class<? extends VirtualMachine> t = VirtualMachine.Resolver.INSTANCE.run();
                if (Native.POINTER_SIZE <= 0) {   // reading it loads JNA's native library now, not on the first check
                    throw new IllegalStateException("JNA native library not loaded");
                }
                return new ByteBuddyAttacher(t);
            } catch (Exception | LinkageError e) {
                // a missing or unloadable native library (JNA) is a LinkageError
                log.warn("Byte Buddy attach fallback not usable: {}", e.toString());
                return null;
            }
        }

        public String name() { return "Byte Buddy (no JDK)"; }

        /**
         * HotSpot lists its processes as files named after their pid in {@code <tmp>/hsperfdata_<user>}: the same
         * source the JDK uses. Java processes started with -XX:-UsePerfData are not there, so java executables
         * from the process list are added too.
         */
        public Map<String, String> list() {
            Map<String, String> out = new LinkedHashMap<>();
            for (Path dir : perfDataFolders()) {
                try (Stream<Path> files = Files.list(dir)) {
                    files.map(f -> f.getFileName().toString())
                            .filter(n -> !n.isEmpty() && n.chars().allMatch(Character::isDigit))
                            .filter(n -> ProcessHandle.of(Long.parseLong(n)).map(ProcessHandle::isAlive).orElse(false))
                            .forEach(n -> out.putIfAbsent(n, command(Long.parseLong(n))));
                } catch (Exception ignored) {
                    // folder not readable
                }
            }
            javaProcesses().forEach(out::putIfAbsent);
            return out;
        }

        public Properties systemProperties(String pid) throws Exception {
            VirtualMachine vm = attach(pid);
            try {
                return vm.getSystemProperties();
            } finally {
                vm.detach();
            }
        }

        public String startLocalManagementAgent(String pid) throws Exception {
            VirtualMachine vm = attach(pid);
            try {
                return vm.startLocalManagementAgent();
            } finally {
                vm.detach();
            }
        }

        private VirtualMachine attach(String pid) throws Exception {
            String tmp = type == VirtualMachine.ForHotSpot.class ? privateTmp(Path.of("/proc"), pid, Path.of("/tmp")) : null;
            if (tmp != null) {
                // Byte Buddy looks for the attach socket in this service's /tmp only: a process with its own /tmp
                // (systemd PrivateTmp) is reached through /proc/<pid>/root/tmp, as the JDK does
                return VirtualMachine.ForHotSpot.attach(pid,
                        new VirtualMachine.ForHotSpot.Connection.ForJnaPosixSocket.Factory(tmp, 15, 100, TimeUnit.MILLISECONDS));
            }
            // ForHotSpot.attach(String) or ForOpenJ9.attach(String)
            return (VirtualMachine) type.getMethod("attach", String.class).invoke(null, pid);
        }

        /**
         * The /tmp of a Linux process when it is not this service's /tmp (systemd PrivateTmp, another mount
         * namespace), as {@code /proc/<pid>/root/tmp}; null when it is the same folder, or not on Linux.
         */
        static String privateTmp(Path proc, String pid, Path mine) {
            try {
                Path theirs = proc.resolve(pid).resolve("root").resolve("tmp");
                if (!Files.isDirectory(theirs) || !Files.isDirectory(mine) || Files.isSameFile(theirs, mine)) {
                    return null;
                }
                return theirs.toString();
            } catch (Exception e) {
                return null;   // not readable (another user): the default path is tried
            }
        }

        static List<Path> perfDataFolders() {
            String user = System.getProperty("user.name", "");
            List<Path> dirs = new ArrayList<>();
            for (String tmp : new String[] {System.getProperty("java.io.tmpdir"), "/tmp", System.getenv("TEMP"), System.getenv("TMP")}) {
                if (tmp == null || tmp.isBlank()) {
                    continue;
                }
                Path d = Path.of(tmp, "hsperfdata_" + user);
                if (Files.isDirectory(d) && !dirs.contains(d)) {
                    dirs.add(d);
                }
            }
            return dirs;
        }

        private static String command(long pid) {
            return ProcessHandle.of(pid).flatMap(h -> h.info().command()).orElse("pid " + pid);
        }

        /** java, javaw, or a Windows service runner that hosts a JVM (tomcat10.exe, JBoss's prunsrv / wildfly-service.exe) */
        static boolean isJavaLauncher(String command) {
            if (command == null || command.isBlank()) {
                return false;
            }
            // Both separators: a Windows path is still read correctly when this runs (or is tested) on macOS or Linux.
            String n = command.substring(Math.max(command.lastIndexOf('/'), command.lastIndexOf('\\')) + 1).toLowerCase(Locale.ROOT);
            if (n.endsWith(".exe")) {
                n = n.substring(0, n.length() - 4);
            }
            // jsvc: Apache Commons Daemon, which runs Tomcat as a Linux service on some systems
            return n.equals("java") || n.equals("javaw") || n.equals("jsvc") || n.equals("jsvc.exec") || n.matches("tomcat\\d*") || n.equals("prunsrv") || n.matches("(wildfly|jboss)[\\w-]*service");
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
