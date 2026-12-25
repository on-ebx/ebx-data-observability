package com.on.ebx.observability.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.core.env.CommandLinePropertySource;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.Environment;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.Reader;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;

/**
 * Owns ebx-data-observability.properties: loads and binds it, reloads it
 * when it changes on disk, and writes the changes made on the screens
 * back into the same file (keeping comments and unknown keys).
 */
@Service
public class ConfigService {

    private static final Logger LOG = LoggerFactory.getLogger(ConfigService.class);

    private final Path file;
    private final List<Consumer<ObsConfig>> listeners = new CopyOnWriteArrayList<>();
    private volatile ObsConfig current = new ObsConfig();
    private volatile long loadedMtime = -1;
    private volatile String loadError;

    /** obs.home and obs.server.port given at start (command line, -D, environment): they win over the file */
    private final Map<String, String> overrides;

    public ConfigService(Environment env) {
        String configured = env.getProperty("OBS_CONFIG", env.getProperty("obs.config", "./ebx-data-observability.properties"));
        this.file = Path.of(configured).toAbsolutePath().normalize();
        this.overrides = overrides(env);
        reload();
        if (!overrides().isEmpty()) {
            LOG.info("Set at start, over the settings file: {}", overrides());
        }
    }

    /**
     * The port and the data folder can be given at start, over the settings file: as a command-line argument
     * (--obs.server.port=9090, --obs.home=D:/obs-data), a Java system property (-Dobs.server.port=9090), or an
     * environment variable (OBS_PORT or OBS_SERVER_PORT, OBS_HOME). The start scripts pass --port and --home this way.
     */
    static Map<String, String> overrides(Environment env) {
        Map<String, String> out = new LinkedHashMap<>();
        for (String key : List.of("obs.home", "obs.server.port")) {
            String v = startValue(env, key);
            if (v == null && key.equals("obs.server.port")) {
                v = System.getenv("OBS_PORT");
            }
            if (v != null && !v.isBlank()) {
                out.put(key, v.trim());
            }
        }
        String port = out.get("obs.server.port");
        if (port != null && !port.matches("\\d{1,5}")) {
            LOG.warn("Ignoring the port given at start, '{}': not a number", port);
            out.remove("obs.server.port");
        }
        return Collections.unmodifiableMap(out);
    }

    /** A value from the command line, the Java system properties or the environment: not from the settings file. */
    private static String startValue(Environment env, String key) {
        if (env instanceof ConfigurableEnvironment ce) {
            for (PropertySource<?> ps : ce.getPropertySources()) {
                String n = ps.getName();
                if (ps instanceof CommandLinePropertySource
                        || StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME.equals(n)
                        || StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME.equals(n)) {
                    Object v = ps.getProperty(key);
                    if (v != null) {
                        return v.toString();
                    }
                }
            }
            return null;
        }
        String v = System.getProperty(key);
        return v != null ? v : System.getenv(key.toUpperCase(Locale.ROOT).replace('.', '_'));
    }

    private volatile String fileHome;
    private volatile int filePort;

    /** What was set at start and differs from the settings file (obs.home, obs.server.port). */
    public Map<String, String> overrides() {
        Map<String, String> out = new LinkedHashMap<>();
        String home = overrides.get("obs.home");
        if (home != null && !samePath(home, fileHome)) {
            out.put("obs.home", home);
        }
        String port = overrides.get("obs.server.port");
        if (port != null && Integer.parseInt(port) != filePort) {
            out.put("obs.server.port", port);
        }
        return out;
    }

    /** The port written in the settings file (what applies when started without --port). */
    public int filePort() {
        return filePort;
    }

    private static boolean samePath(String a, String b) {
        try {
            return b != null && Path.of(a).toAbsolutePath().normalize().equals(Path.of(b).toAbsolutePath().normalize());
        } catch (Exception e) {
            return a.equals(b);
        }
    }

    private ObsConfig withOverrides(ObsConfig c) {
        fileHome = c.getHome();
        filePort = c.getServer().getPort();
        String home = overrides.get("obs.home");
        if (home != null) {
            c.setHome(home);
        }
        String port = overrides.get("obs.server.port");
        if (port != null) {
            c.getServer().setPort(Integer.parseInt(port));
        }
        return c;
    }

    public ObsConfig get() {
        return current;
    }

    public Path file() {
        return file;
    }

    public String loadError() {
        return loadError;
    }

    public void onChange(Consumer<ObsConfig> listener) {
        listeners.add(listener);
    }

    /** Re-reads the file if its modification time changed. */
    public synchronized boolean reloadIfChanged() {
        try {
            long mtime = Files.exists(file) ? Files.getLastModifiedTime(file).toMillis() : -1;
            if (mtime != loadedMtime) {
                reload();
                return true;
            }
        } catch (IOException e) {
            LOG.warn("Cannot check {}: {}", file, e.getMessage());
        }
        return false;
    }

    public synchronized void reload() {
        try {
            if (!Files.exists(file)) {
                loadError = "Configuration file not found: " + file + " (running with defaults)";
                LOG.warn(loadError);
                loadedMtime = -1;
                current = withOverrides(new ObsConfig());
                fire();
                return;
            }
            String text = Files.readString(file, StandardCharsets.UTF_8);
            current = withOverrides(bind(text));
            loadedMtime = Files.getLastModifiedTime(file).toMillis();
            loadError = null;
            LOG.info("Loaded {} ({} EBX environments, {} table checks, {} ignore rules)",
                    file, current.getInstances().size(), current.getChecks().size(), current.getIgnore().size());
            fire();
        } catch (Exception e) {
            loadError = "Configuration could not be read; the previous configuration is still active. " + rootMessage(e);
            LOG.error(loadError, e);
        }
    }

    /** Binds properties text to the model. Throws when the text is not valid. */
    public static ObsConfig bind(String text) throws IOException {
        Properties props = new Properties();
        try (Reader r = new StringReader(text)) {
            props.load(r);
        }
        Binder binder = new Binder(new MapConfigurationPropertySource(props));
        return binder.bind("obs", Bindable.of(ObsConfig.class)).orElseGet(ObsConfig::new);
    }

    public synchronized String readRaw() throws IOException {
        return Files.exists(file) ? Files.readString(file, StandardCharsets.UTF_8) : "";
    }

    /** Validates then saves full file text (raw editor on the Configuration screen). */
    public synchronized void writeRaw(String text) throws IOException {
        bind(text);
        save(text);
    }

    public synchronized void saveInstances(List<ObsConfig.Instance> instances) throws IOException {
        List<String> block = new ArrayList<>();
        for (int i = 0; i < instances.size(); i++) {
            block.addAll(instanceLines(i, instances.get(i)));
            if (i < instances.size() - 1) {
                block.add("");
            }
        }
        edit("obs.instances[", block, "Environments: one block per EBX instance");
    }

    public synchronized void saveChecks(List<ObsConfig.Check> checks) throws IOException {
        List<String> block = new ArrayList<>();
        for (int i = 0; i < checks.size(); i++) {
            block.addAll(checkLines(i, checks.get(i)));
            if (i < checks.size() - 1) {
                block.add("");
            }
        }
        edit("obs.checks[", block, "Business-critical tables (freshness and volume)");
    }

    public synchronized void saveIgnoreRules(List<ObsConfig.IgnoreRule> rules) throws IOException {
        List<String> block = new ArrayList<>();
        for (int i = 0; i < rules.size(); i++) {
            block.addAll(ignoreLines(i, rules.get(i)));
            if (i < rules.size() - 1) {
                block.add("");
            }
        }
        edit("obs.ignore[", block, "Known issues: ignore rules (counted, never alerted)");
    }

    /** Writes the user list (obs.security.users[n]) in one block, in place of the old one; the rest of the file is kept. */
    public synchronized void saveUsers(List<UserAccount> users) throws IOException {
        List<String> block = new ArrayList<>();
        for (int i = 0; i < users.size(); i++) {
            block.addAll(userLines(i, users.get(i)));
            if (i < users.size() - 1) {
                block.add("");
            }
        }
        edit("obs.security.users[", block, "Users: managed on Configuration → Users (passwords as hashes only)");
    }

    /** Sets several keys in one write; a null or blank value removes the key. Validates before saving. */
    public synchronized void setValues(Map<String, String> values) throws IOException {
        List<String> lines = new ArrayList<>(List.of(readRaw().split("\\R", -1)));
        if (!lines.isEmpty() && lines.get(lines.size() - 1).isEmpty()) {
            lines.remove(lines.size() - 1);
        }
        for (Map.Entry<String, String> e : values.entrySet()) {
            String v = e.getValue() == null || e.getValue().isBlank() ? null : e.getValue().trim();
            lines = PropertiesFileEditor.setValue(lines, e.getKey(), v);
        }
        String text = String.join(System.lineSeparator(), lines) + System.lineSeparator();
        bind(text);
        save(text);
    }

    /**
     * Rewrites every plain-text secret of the file as ENC(...), keeping comments, order and
     * everything else as written. Returns how many values were encrypted.
     */
    public synchronized int encryptPlainSecrets(Predicate<String> isSecretKey,
                                                UnaryOperator<String> encrypt) throws IOException {
        List<String> lines = new ArrayList<>(List.of(readRaw().split("\\R", -1)));
        if (!lines.isEmpty() && lines.get(lines.size() - 1).isEmpty()) {
            lines.remove(lines.size() - 1);
        }
        int n = 0;
        boolean continued = false;
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            boolean thisContinued = continued;
            continued = endsWithContinuation(line);
            String t = line.stripLeading();
            if (thisContinued || continued || t.isEmpty() || t.startsWith("#") || t.startsWith("!")) {
                continue;
            }
            Properties one = new Properties();
            try (Reader r = new StringReader(line)) {
                one.load(r);
            }
            if (one.size() != 1) {
                continue;
            }
            String key = one.stringPropertyNames().iterator().next();
            String value = one.getProperty(key);
            if (isSecretKey.test(key) && SecretResolver.isPlain(value)) {
                lines.set(i, PropertiesFileEditor.line(key, encrypt.apply(value)));
                n++;
            }
        }
        if (n > 0) {
            String text = String.join(System.lineSeparator(), lines) + System.lineSeparator();
            bind(text);
            save(text);
        }
        return n;
    }

    private static boolean endsWithContinuation(String line) {
        int k = 0;
        for (int i = line.length() - 1; i >= 0 && line.charAt(i) == '\\'; i--) {
            k++;
        }
        return k % 2 == 1;
    }

    /** Sets (or adds) one key, keeping the rest of the file as written. */
    public synchronized void setValue(String key, String value) throws IOException {
        List<String> lines = new ArrayList<>(List.of(readRaw().split("\\R", -1)));
        if (!lines.isEmpty() && lines.get(lines.size() - 1).isEmpty()) {
            lines.remove(lines.size() - 1);
        }
        List<String> updated = PropertiesFileEditor.setValue(lines, key, value);
        save(String.join(System.lineSeparator(), updated) + System.lineSeparator());
    }

    private void edit(String prefix, List<String> block, String header) throws IOException {
        List<String> lines = new ArrayList<>(List.of(readRaw().split("\\R", -1)));
        if (!lines.isEmpty() && lines.get(lines.size() - 1).isEmpty()) {
            lines.remove(lines.size() - 1);
        }
        List<String> updated = PropertiesFileEditor.replaceKeys(lines, prefix, block, header);
        save(String.join(System.lineSeparator(), updated) + System.lineSeparator());
    }

    private void save(String text) throws IOException {
        Files.createDirectories(file.getParent());
        // owner-only on Linux and macOS: the file may hold plain passwords
        Path tmp = SecureFiles.writeTemporary(file.resolveSibling(file.getFileName() + ".tmp"), text);
        try {
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException atomicNotSupported) {
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        }
        reload();
    }

    // ---------------------------------------------------------------- serializers
    static List<String> instanceLines(int i, ObsConfig.Instance in) {
        String p = "obs.instances[" + i + "].";
        List<String> l = new ArrayList<>();
        add(l, p + "id", in.getId());
        add(l, p + "label", in.getLabel());
        add(l, p + "environment", in.getEnvironment());
        add(l, p + "base-url", in.getBaseUrl());
        add(l, p + "tls-certificate", in.getTlsCertificate());
        add(l, p + "user", in.getUser());
        add(l, p + "password", in.getPassword());
        add(l, p + "logs", in.getLogs());
        add(l, p + "log-dir", in.getLogDir());
        add(l, p + "ebx-properties", in.getEbxProperties());
        if (in.getStorage() != null) {
            add(l, p + "storage.repository-dir", in.getStorage().getRepositoryDir());
            if (!in.getStorage().isWriteTest()) {
                add(l, p + "storage.write-test", "false");
            }
        }
        if (!in.isEnabled()) {
            add(l, p + "enabled", "false");
        }
        if (in.getTimezone() != null) {
            add(l, p + "timezone", in.getTimezone());
        }
        LicenseLimits lic = in.getLicense();
        if (lic != null && lic.configured()) {
            add(l, p + "license.warning-days", lic.getWarningDays() == null ? null : String.valueOf(lic.getWarningDays()));
            add(l, p + "license.critical-days", lic.getCriticalDays() == null ? null : String.valueOf(lic.getCriticalDays()));
            add(l, p + "license.trial-warning-days", lic.getTrialWarningDays() == null ? null : String.valueOf(lic.getTrialWarningDays()));
            add(l, p + "license.trial-critical-days", lic.getTrialCriticalDays() == null ? null : String.valueOf(lic.getTrialCriticalDays()));
        }
        ObsConfig.AppServer srv = in.getServer();
        if (srv != null) {
            if (!"auto".equals(srv.effectiveType())) {
                add(l, p + "server.type", srv.effectiveType());
            }
            if (srv.getLogDir() != null) {
                add(l, p + "server.log-dir", srv.getLogDir());
                if (!srv.isAccessLog()) {
                    add(l, p + "server.access-log", "false");
                }
            }
        }
        ObsConfig.Jmx j = in.getJmx();
        if (j != null && (j.isEnabled() || j.isLocal() || j.getUrl() != null || j.getPort() != null)) {
            add(l, p + "jmx.enabled", String.valueOf(j.isEnabled()));
            if (j.isLocal()) {
                add(l, p + "jmx.local", "true");
                add(l, p + "jmx.local-match", j.getLocalMatch());
                add(l, p + "jmx.local-http-port", j.getLocalHttpPort() == null ? null : String.valueOf(j.getLocalHttpPort()));
            }
            add(l, p + "jmx.url", j.getUrl());
            add(l, p + "jmx.host", j.getHost());
            add(l, p + "jmx.port", j.getPort() == null ? null : String.valueOf(j.getPort()));
            add(l, p + "jmx.user", j.getUser());
            add(l, p + "jmx.password", j.getPassword());
            add(l, p + "jmx.client-jar", j.getClientJar());
        }
        ObsConfig.Database db = in.getDatabase();
        if (db != null) {
            if (!db.isEnabled()) {
                add(l, p + "database.enabled", "false");
            }
            add(l, p + "database.source", db.getSource());
            add(l, p + "database.url", db.getUrl());
            add(l, p + "database.user", db.getUser());
            add(l, p + "database.password", db.getPassword());
            add(l, p + "database.table-prefix", db.getTablePrefix());
        }
        ObsConfig.Alerting al = in.getAlerting();
        if (al != null && !al.isEnabled()) {
            add(l, p + "alerting.enabled", "false");
            add(l, p + "alerting.off-until", al.getOffUntil());
            add(l, p + "alerting.off-by", al.getOffBy());
            add(l, p + "alerting.off-at", al.getOffAt());
            add(l, p + "alerting.off-reason", al.getOffReason());
        }
        ObsConfig.Standby sb = in.getStandby();
        if (sb != null && sb.configured()) {
            add(l, p + "standby.mode", sb.effectiveMode());
            add(l, p + "standby.url", sb.getUrl());
            add(l, p + "standby.activation-key", sb.getActivationKey());
            add(l, p + "standby.tls-certificate", sb.getTlsCertificate());
            if (sb.automatic()) {
                add(l, p + "standby.trigger", "automatic");
            }
        }
        return l;
    }

    static List<String> checkLines(int i, ObsConfig.Check c) {
        String p = "obs.checks[" + i + "].";
        List<String> l = new ArrayList<>();
        add(l, p + "instances", c.getInstances());
        add(l, p + "dataspace", c.getDataspace());
        add(l, p + "dataset", c.getDataset());
        add(l, p + "table", c.getTable());
        add(l, p + "freshness", duration(c.getFreshness()));
        add(l, p + "volume-deviation", c.getVolumeDeviation() == null ? null : String.valueOf(c.getVolumeDeviation()));
        add(l, p + "max-rows", c.getMaxRows() == null ? null : String.valueOf(c.getMaxRows()));
        add(l, p + "min-rows", c.getMinRows() == null ? null : String.valueOf(c.getMinRows()));
        add(l, p + "date-field", c.getDateField());
        add(l, p + "label", c.getLabel());
        return l;
    }

    static List<String> userLines(int i, UserAccount u) {
        String p = "obs.security.users[" + i + "].";
        List<String> l = new ArrayList<>();
        add(l, p + "name", u.getName());
        add(l, p + "display-name", u.getDisplayName());
        add(l, p + "email", u.getEmail());
        add(l, p + "role", u.roleOrViewer().name().toLowerCase(Locale.ROOT));
        add(l, p + "password-hash", u.getPasswordHash());
        l.add(p + "enabled=" + u.isEnabled());
        if (u.isMustChangePassword()) {
            l.add(p + "must-change-password=true");
        }
        return l;
    }

    static List<String> ignoreLines(int i, ObsConfig.IgnoreRule r) {
        String p = "obs.ignore[" + i + "].";
        List<String> l = new ArrayList<>();
        add(l, p + "scope", r.getScope());
        add(l, p + "match.text", r.getMatch() == null ? null : r.getMatch().getText());
        add(l, p + "match.type", r.getMatch() == null ? null : r.getMatch().getType());
        add(l, p + "source", r.getSource());
        add(l, p + "action", r.getAction());
        add(l, p + "owner", r.getOwner());
        add(l, p + "reason", r.getReason());
        add(l, p + "expires", r.getExpires());
        return l;
    }

    private static void add(List<String> lines, String key, String value) {
        if (value != null && !value.isBlank()) {
            lines.add(PropertiesFileEditor.line(key, value));
        }
    }

    static String duration(Duration d) {
        if (d == null) {
            return null;
        }
        long s = d.getSeconds();
        if (s % 86400 == 0) {
            return (s / 86400) + "d";
        }
        if (s % 3600 == 0) {
            return (s / 3600) + "h";
        }
        if (s % 60 == 0) {
            return (s / 60) + "m";
        }
        return s + "s";
    }

    private void fire() {
        for (Consumer<ObsConfig> l : listeners) {
            try {
                l.accept(current);
            } catch (Exception e) {
                LOG.warn("Config listener failed: {}", e.getMessage());
            }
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
