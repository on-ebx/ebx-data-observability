package com.on.ebx.observability.setup;

import com.on.ebx.observability.access.UserStore;
import com.on.ebx.observability.api.InstanceForm;
import com.on.ebx.observability.collect.LocalJvmLocator;
import com.on.ebx.observability.config.ConfigService;
import com.on.ebx.observability.config.EbxPropertiesReader;
import com.on.ebx.observability.config.JndiDataSourceReader;
import com.on.ebx.observability.config.InstanceIds;
import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.config.SecretCipher;
import com.on.ebx.observability.config.SecretResolver;
import com.on.ebx.observability.config.SecureFiles;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.function.UnaryOperator;

/**
 * First-run setup: when there is no settings file (or it lists no EBX environment), the
 * browser opens a guided setup instead of the dashboard. It finds the EBX servers running on
 * this machine, tests them, and writes a complete, documented settings file.
 */
@Service
public class SetupService {

    private static final Logger LOG = LoggerFactory.getLogger(SetupService.class);
    static final String TEMPLATE = "/setup/ebx-data-observability.template.properties";

    private final ConfigService config;
    private final LocalJvmLocator locator;
    /** The named users, to know whether an administrator exists; null when not known (tests). */
    private final UserStore users;

    public SetupService(ConfigService config, LocalJvmLocator locator) {
        this(config, locator, null);
    }

    @Autowired
    public SetupService(ConfigService config, LocalJvmLocator locator, UserStore users) {
        this.config = config;
        this.locator = locator;
        this.users = users;
    }

    /** True while the service has nothing to monitor: no settings file, or no EBX environment in it. */
    public boolean needed() {
        return !Files.exists(config.file()) || config.get().getInstances().isEmpty();
    }

    public boolean adminConfigured() {
        String p = config.get().getSecurity().getAdmin().getPassword();
        return p != null && !p.isBlank();
    }

    /**
     * Someone already holds the keys: an admin password is set, or a named user is an administrator. From then on the
     * setup is for a signed-in admin only, and it never sets or replaces the admin password, even when every
     * environment was deleted. Without it (the very first run) the setup is open from this machine or with the setup token.
     */
    public boolean locked() {
        return adminConfigured() || users != null && users.hasAdmin();
    }

    /**
     * An EBX found running on this machine, with everything the setup can fill in for it. baseUrl is the first of
     * addresses (plain HTTP first, then HTTPS) and httpPort its port; addresses lists one per port the server serves on.
     * A database password found in the server's settings is never in it: only a reference (databasePasswordRef) the
     * browser sends back with Test and Save.
     */
    public record Found(String id, String environment, String baseUrl, String folder, String logDir, String ebxProperties,
                        String serverType, String serverLogDir, String jmxLocalMatch, Integer httpPort, List<String> addresses, boolean databaseEmbedded, String javaVersion,
                        String pid, String process, String ebxHome, String serverBase, String database,
                        String databaseFrom, String databaseUrl, String databaseUser, String databasePasswordRef) { }

    /** The EBX running on this machine; hold turns a found password into the reference the browser gets. */
    public List<Found> discover(UnaryOperator<String> hold) {
        List<Found> out = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        for (LocalJvmLocator.LocalJvm j : locator.list()) {
            if (!j.ebx() || j.error() != null) {
                continue;
            }
            List<String> addresses = addresses(j.httpPorts(), j.httpsPorts());
            Integer port = j.httpPorts() == null || j.httpPorts().isEmpty() ? null : j.httpPorts().get(0);
            String base = j.serverBase() != null ? j.serverBase() : j.workingDir();
            String folder = projectFolder(j.ebxHome(), j.serverBase());
            String ebxProps = j.ebxHome() == null ? null : existing(Path.of(j.ebxHome()).resolve("ebx.properties"));
            String logDir = ebxLogDir(j.ebxHome(), ebxProps);
            String serverLogs = j.serverLogDir() == null ? null : existing(Path.of(j.serverLogDir()));
            String id = uniqueId(suggestId(folder), ids);
            // ebx.properties without ebx.persistence.url: EBX uses the JNDI datasource jdbc/EBX_REPOSITORY of Tomcat
            String dbFrom = null;
            JndiDataSourceReader.DataSource jndi = null;
            String dbName = databaseName(ebxProps);
            if (repositoryUrl(ebxProps) != null) {
                dbFrom = "ebx.properties";
            } else {
                jndi = JndiDataSourceReader.find(j.serverBase(), j.serverLogDir() == null ? null : JndiDataSourceReader.serverFolderOfLogs(j.serverLogDir()));
                if (jndi != null) {
                    dbFrom = jndi.file();
                    dbName = databaseNameOfUrl(jndi.url(), false);
                }
            }
            out.add(new Found(id, "dev", addresses.isEmpty() ? null : addresses.get(0), folder, logDir, ebxProps, j.serverType(), serverLogs,
                    folder != null ? folder : base, port, addresses, embeddedDatabase(ebxProps), j.javaVersion(),
                    j.pid(), j.displayName(), slash(j.ebxHome()), slash(j.serverBase()), dbName,
                    dbFrom, jndi == null ? null : jndi.url(), jndi == null ? null : jndi.user(), jndi == null ? null : hold.apply(jndi.password())));
        }
        return out;
    }

    /** http://localhost:<port> for each plain port, https://localhost:<port> for each HTTPS one, in that order. */
    static List<String> addresses(List<Integer> all, List<Integer> https) {
        List<String> out = new ArrayList<>();
        if (all == null) {
            return out;
        }
        for (Integer p : all) {
            boolean secure = https != null && https.contains(p);
            out.add((secure ? "https" : "http") + "://localhost:" + p);
        }
        return out;
    }

    public record Form(String adminPassword, String viewerPassword, String edition, List<InstanceForm> environments,
                       String criticalEmail, String warningEmail, String mailHost, Integer mailPort, String mailFrom,
                       String mailUser, String mailPassword, boolean encrypt, String adminUser) { }

    /** Writes the settings: a documented file on the first run, otherwise the changes go into the existing file. */
    public synchronized Map<String, Object> complete(Form f) throws IOException {
        List<InstanceForm> envs = f.environments() == null ? List.of() : f.environments();
        if (envs.isEmpty()) {
            throw new IllegalArgumentException("Add at least one EBX environment.");
        }
        boolean keepAdmin = locked();
        if (!keepAdmin && (f.adminPassword() == null || f.adminPassword().isBlank())) {
            throw new IllegalArgumentException("Choose an admin password.");
        }
        if (f.adminUser() != null && !f.adminUser().isBlank() && !f.adminUser().trim().matches("[A-Za-z0-9._@-]{1,40}")) {
            throw new IllegalArgumentException("Admin user name: letters, digits, . _ - or @ (no spaces).");
        }
        // each environment has a free name (label); its id is made from the name, or kept when it already exists
        List<String> taken = new ArrayList<>();
        if (Files.exists(config.file())) {
            config.get().getInstances().forEach(x -> taken.add(x.getId()));
        }
        Set<String> seen = new HashSet<>();
        List<InstanceForm> named = new ArrayList<>();
        for (InstanceForm e : envs) {
            String label = e.label() != null && !e.label().isBlank() ? e.label().trim() : (e.id() == null ? "" : e.id().trim());
            String problem = InstanceIds.labelProblem(label);
            if (problem != null) {
                throw new IllegalArgumentException(problem);
            }
            if (!seen.add(label.toLowerCase(Locale.ROOT))) {
                throw new IllegalArgumentException("Two environments are called '" + label + "'.");
            }
            if (e.baseUrl() == null || !e.baseUrl().trim().matches("(?i)https?://\\S+")) {
                throw new IllegalArgumentException("The address of '" + label + "' must start with http:// or https://.");
            }
            if (e.environment() != null && !e.environment().trim().matches("[A-Za-z0-9_-]{1,30}")) {
                throw new IllegalArgumentException("Type of '" + label + "': one word, such as dev, test or prod.");
            }
            String id = e.id() == null ? "" : e.id().trim();
            if (!(InstanceIds.validId(id) && taken.stream().anyMatch(id::equalsIgnoreCase))) {
                id = InstanceIds.newId(label, taken);   // a new environment: the id comes from its name
            }
            taken.add(id);
            named.add(e.withIdAndLabel(id, label));
        }
        envs = named;

        boolean fresh = !Files.exists(config.file());
        if (fresh) {
            config.writeRaw(template());
        }

        Map<String, String> values = new LinkedHashMap<>();
        String key = null;
        if (f.encrypt()) {
            Path keyFile = config.get().secretsDir().resolve("master.key");
            if (!Files.exists(keyFile)) {
                SecureFiles.createOwnerOnly(keyFile, SecretCipher.generateKey() + System.lineSeparator());
            }
            key = Files.readString(keyFile, StandardCharsets.UTF_8).trim();
            values.put("obs.secrets.mode", "encrypted");
            values.put("obs.secrets.master-key", "file:" + keyFile.toString().replace('\\', '/'));
        } else {
            // encrypted is the default: plain text only when asked for (a test machine)
            values.put("obs.secrets.mode", "plain");
        }
        String k = key;
        UnaryOperator<String> protect = v -> {
            if (v == null || v.isBlank()) {
                return null;
            }
            if (SecretResolver.isReference(v.trim()) || SecretResolver.isEncrypted(v)) {
                return v.trim();
            }
            return k != null ? SecretCipher.encrypt(v, k) : v;
        };

        // environments: the new ones replace those with the same name; the template's placeholder goes
        List<ObsConfig.Instance> list = new ArrayList<>(fresh ? List.of() : config.get().getInstances());
        for (InstanceForm e : envs) {
            ObsConfig.Instance in = e.toInstance();
            in.setPassword(protect.apply(in.getPassword()));
            in.getJmx().setPassword(protect.apply(in.getJmx().getPassword()));
            in.getDatabase().setPassword(protect.apply(in.getDatabase().getPassword()));
            list.stream().filter(x -> x.getId() != null && x.getId().equalsIgnoreCase(in.getId())).findFirst()
                    .ifPresent(old -> in.setStandby(old.getStandby()));   // keep its failover standby
            list.removeIf(x -> x.getId() != null && x.getId().equalsIgnoreCase(in.getId()));
            list.add(in);
        }
        config.saveInstances(list);

        if (f.edition() != null && (f.edition().equals("lite") || f.edition().equals("full"))) {
            values.put("obs.edition", f.edition());
        }
        if (!keepAdmin) {
            // the admin account is chosen once: a later setup keeps it, whoever sends one
            put(values, "obs.security.admin.user", trim(f.adminUser()));
            put(values, "obs.security.admin.password", protect.apply(f.adminPassword()));
        }
        put(values, "obs.security.viewer.password", protect.apply(f.viewerPassword()));
        put(values, "obs.alerts.critical.email", emails(f.criticalEmail()));
        put(values, "obs.alerts.warning.email", emails(f.warningEmail()));
        put(values, "obs.mail.host", trim(f.mailHost()));
        if (f.mailPort() != null) {
            values.put("obs.mail.port", String.valueOf(f.mailPort()));
        }
        put(values, "obs.mail.from", trim(f.mailFrom()));
        put(values, "obs.mail.user", trim(f.mailUser()));
        put(values, "obs.mail.password", protect.apply(f.mailPassword()));
        config.setValues(values);
        LOG.info("Setup saved {} environment(s) to {}", envs.size(), config.file());

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("saved", config.file().toString());
        out.put("environments", list.stream().map(ObsConfig.Instance::getId).toList());
        out.put("admin", config.get().getSecurity().getAdmin().getUser());
        return out;
    }

    String template() throws IOException {
        try (InputStream in = SetupService.class.getResourceAsStream(TEMPLATE)) {
            if (in == null) {
                throw new IOException("Settings template missing from the application: " + TEMPLATE);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static void put(Map<String, String> m, String k, String v) {
        if (v != null && !v.isBlank()) {
            m.put(k, v);
        }
    }

    private static String emails(String list) {
        if (list == null || list.isBlank()) {
            return null;
        }
        for (String a : list.split(",")) {
            if (!a.isBlank() && !a.trim().matches("[^@\\s]+@[^@\\s]+\\.[^@\\s]+")) {
                throw new IllegalArgumentException("'" + a.trim() + "' is not an email address.");
            }
        }
        return list.trim();
    }

    private static String trim(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private static String existing(Path p) {
        return Files.exists(p) ? p.toString().replace('\\', '/') : null;
    }

    /** The folder both EBX home and the application server live in (the project folder), or the closest one known. */
    static String projectFolder(String ebxHome, String catalinaBase) {
        if (ebxHome != null && catalinaBase != null) {
            Path a = Path.of(ebxHome).toAbsolutePath().normalize();
            Path b = Path.of(catalinaBase).toAbsolutePath().normalize();
            Path common = null;
            for (Path p = a; p != null; p = p.getParent()) {
                if (b.startsWith(p)) {
                    common = p;
                    break;
                }
            }
            if (common != null && common.getNameCount() > 0) {
                return common.toString().replace('\\', '/');
            }
        }
        String one = catalinaBase != null ? catalinaBase : ebxHome;
        return one == null ? null : Path.of(one).toAbsolutePath().normalize().toString().replace('\\', '/');
    }

    static String suggestId(String folder) {
        if (folder == null) {
            return "ebx";
        }
        String name = Path.of(folder).getFileName() == null ? "ebx" : Path.of(folder).getFileName().toString();
        name = name.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_-]+", "-").replaceAll("(^-+|-+$)", "")
                .replaceAll("-?(workspace|server|home)$", "");
        return name.isBlank() ? "ebx" : name;
    }

    private static String uniqueId(String id, Set<String> used) {
        String c = id;
        for (int n = 2; !used.add(c); n++) {
            c = id + "-" + n;
        }
        return c;
    }

    /** ebx.logs.directory from ebx.properties, else the usual ebx.home/ebxLog when it exists. */
    static String ebxLogDir(String ebxHome, String ebxProps) {
        if (ebxProps != null) {
            try (Reader r = Files.newBufferedReader(Path.of(ebxProps), StandardCharsets.ISO_8859_1)) {
                Properties p = new Properties();
                p.load(r);
                String d = p.getProperty("ebx.logs.directory");
                if (d != null && !d.isBlank()) {
                    String home = ebxHome == null ? "" : ebxHome.replace('\\', '/');
                    d = d.trim().replace("${ebx.home}", home);
                    Path dp = Path.of(d);
                    if (!dp.isAbsolute() && ebxHome != null) {
                        dp = Path.of(ebxHome).resolve(d);
                    }
                    if (Files.isDirectory(dp)) {
                        return dp.normalize().toString().replace('\\', '/');
                    }
                }
            } catch (Exception e) {
                LOG.debug("ebx.properties {}: {}", ebxProps, e.getMessage());
            }
        }
        return ebxHome == null ? null : existing(Path.of(ebxHome).resolve("ebxLog"));
    }

    /** True when the repository is an embedded H2 file: EBX locks it, so a second connection would fail. */
    private static String slash(String s) {
        return s == null ? null : s.replace('\\', '/');
    }

    /** ebx.persistence.url of an ebx.properties; null when the file or the setting is missing. */
    static String repositoryUrl(String ebxProps) {
        if (ebxProps == null) {
            return null;
        }
        try {
            String u = EbxPropertiesReader.read(ebxProps).url();
            return u == null || u.isBlank() ? null : u;
        } catch (Exception e) {
            return null;
        }
    }

    /** The repository database named in ebx.properties, in words (PostgreSQL, Oracle, H2 embedded...); null when unknown. */
    static String databaseName(String ebxProps) {
        return databaseNameOfUrl(repositoryUrl(ebxProps), embeddedDatabase(ebxProps));
    }

    static String databaseNameOfUrl(String url, boolean embedded) {
        if (url == null || !url.startsWith("jdbc:")) {
            return null;
        }
        String kind = url.substring(5).split("[:;]", 2)[0].toLowerCase(Locale.ROOT);
        return switch (kind) {
            case "postgresql" -> "PostgreSQL";
            case "oracle" -> "Oracle";
            case "sqlserver" -> "SQL Server";
            case "db2" -> "Db2";
            case "mysql" -> "MySQL";
            case "mariadb" -> "MariaDB";
            case "h2" -> embedded ? "H2 (embedded)" : "H2";
            default -> kind;
        };
    }

    static boolean embeddedDatabase(String ebxProps) {
        if (ebxProps == null) {
            return false;
        }
        try {
            EbxPropertiesReader.Repository r = EbxPropertiesReader.read(ebxProps);
            String url = r.url() == null ? "" : r.url().toLowerCase(Locale.ROOT);
            return url.startsWith("jdbc:h2:") && !url.startsWith("jdbc:h2:tcp:") && !url.startsWith("jdbc:h2:ssl:");
        } catch (Exception e) {
            return false;
        }
    }
}
