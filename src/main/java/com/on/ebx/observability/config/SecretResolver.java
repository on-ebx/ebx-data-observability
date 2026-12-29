package com.on.ebx.observability.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Resolves the secrets in the properties file. A secret value is one of:
 * <ul>
 *   <li>plain text - never used once the settings are known: passwords are always encrypted (it is encrypted at start)</li>
 *   <li>ENC(v1:...) - encrypted with the master key (see {@link SecretCipher}); always accepted</li>
 *   <li>env:NAME - environment variable (or JVM system property)</li>
 *   <li>file:/path - first line of a file (Docker / Kubernetes secrets)</li>
 *   <li>vault:secret/path[#field] - HashiCorp Vault KV v2, using VAULT_ADDR and VAULT_TOKEN</li>
 * </ul>
 * What a reference points at may itself be ENC(...). A plain-text value in the settings is refused (resolves to
 * null) and reported by the validator. Only a resolver that was never given the settings (a command-line tool, a
 * test) uses a value as given.
 * Resolved values are cached (files are re-read when they change), so the hot paths
 * (every EBX call, every MCP request) never touch the disk or derive keys again.
 */
@Component
public class SecretResolver {

    private static final Logger LOG = LoggerFactory.getLogger(SecretResolver.class);
    private static final Duration VAULT_CACHE = Duration.ofMinutes(5);
    private static final long FILE_RECHECK_MS = 2000;
    private static final int MAX_CACHE = 2000;
    /** The name of the default key file in obs.home/secrets. */
    public static final String DEFAULT_KEY_FILE = "master.key";

    private final ObjectMapper mapper;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final Map<String, Cached> vaultCache = new ConcurrentHashMap<>();
    private final Map<String, FileCached> fileCache = new ConcurrentHashMap<>();
    private final Map<String, String> decrypted = new ConcurrentHashMap<>();
    private final Set<String> warned = ConcurrentHashMap.newKeySet();
    /** The settings are known: plain text is refused and what is typed is encrypted. */
    private volatile boolean configured;
    private volatile String[] keyFingerprint;
    private volatile String masterKeyRef = ObsConfig.Secrets.AUTOMATIC_KEY;
    /** obs.home/secrets/master.key: the master key when none is named and OBS_MASTER_KEY is not set */
    private volatile Path defaultKeyFile;

    private record Cached(String value, long at) { }

    private record FileCached(String value, long mtime, long size, long checkedAt) { }

    public SecretResolver(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    /** Follows the configuration: the master key reference. */
    @Autowired(required = false)
    public void attach(ConfigService config) {
        configure(config.get());
        config.onChange(this::configure);
    }

    /** Follows the master key reference and where the default key file is (obs.home/secrets). */
    public void configure(ObsConfig c) {
        defaultKeyFile = c.secretsDir().resolve(DEFAULT_KEY_FILE);
        configure(c.getSecrets());
    }

    public void configure(ObsConfig.Secrets s) {
        String ref = s == null || ObsConfig.Secrets.automaticKey(s.getMasterKey()) ? ObsConfig.Secrets.AUTOMATIC_KEY : s.getMasterKey().trim();
        if (!configured || !ref.equals(masterKeyRef)) {
            decrypted.clear();
            warned.clear();
        }
        configured = true;
        masterKeyRef = ref;
    }

    /** The default key file of this service (obs.home/secrets/master.key), or null before the settings are known. */
    public Path defaultKeyFile() {
        return defaultKeyFile;
    }

    public static boolean isReference(String value) {
        return value != null && (value.startsWith("env:") || value.startsWith("file:") || value.startsWith("vault:"));
    }

    public static boolean isEncrypted(String value) {
        return value != null && SecretCipher.isEncrypted(value.trim());
    }

    /** Plain text: neither a reference nor ENC(...). */
    public static boolean isPlain(String value) {
        return value != null && !value.isBlank() && !isReference(value.trim()) && !isEncrypted(value);
    }

    /** Returns the secret, or null when it cannot be resolved (or is plain text in the settings). */
    public String resolve(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String v = value.trim();
        try {
            if (isReference(v)) {
                String target = resolveReference(v);
                return target != null && SecretCipher.isEncrypted(target.trim()) ? decrypt(target.trim()) : target;
            }
            if (SecretCipher.isEncrypted(v)) {
                return decrypt(v);
            }
        } catch (Exception e) {
            warnOnce("resolve:" + describe(value), "Could not resolve secret " + describe(value) + ": " + e.getMessage());
            return null;
        }
        if (configured) {
            warnOnce("plain", "A password is written in plain text in the settings file; it is not used. "
                    + "Restart the service (it encrypts plain passwords at start), or encrypt it on Configuration > Passwords or with scripts/encrypt.");
            return null;
        }
        return value;
    }

    /** For values that may be secret but are often plain (webhook URLs): plain text is accepted in both modes. */
    public String resolveLenient(String value) {
        return isPlain(value) ? value.trim() : resolve(value);
    }

    public boolean canResolve(String value) {
        return resolve(value) != null;
    }

    /** The master key, or null when it is not available on this host. */
    public String masterKey() {
        return masterKey(masterKeyRef);
    }

    /** The key a given obs.secrets.master-key value points at (null when not available). */
    public String masterKey(String ref) {
        if (ObsConfig.Secrets.automaticKey(ref)) {
            // the default: OBS_MASTER_KEY when it is set, else the key file the service made in obs.home/secrets
            String env = System.getenv("OBS_MASTER_KEY");
            if (env != null && !env.isBlank()) {
                return env.trim();
            }
            Path f = defaultKeyFile;
            return f == null || !Files.isRegularFile(f) ? null : masterKey("file:" + f);
        }
        try {
            String k = isReference(ref.trim()) ? resolveReference(ref.trim()) : ref;
            return k == null || k.isBlank() ? null : k.trim();
        } catch (Exception e) {
            return null;
        }
    }

    /** The master key for these settings: as {@link #masterKey(String)}, with their own default key file. */
    public String masterKey(String ref, ObsConfig c) {
        if (ObsConfig.Secrets.automaticKey(ref) && System.getenv("OBS_MASTER_KEY") == null) {
            Path f = c.secretsDir().resolve(DEFAULT_KEY_FILE);
            return Files.isRegularFile(f) ? masterKey("file:" + f) : null;
        }
        return masterKey(ref);
    }

    /** Where the master key comes from, in words, for the Passwords screen and messages. */
    public String masterKeySource() {
        if (!ObsConfig.Secrets.automaticKey(masterKeyRef)) {
            return describe(masterKeyRef);
        }
        String env = System.getenv("OBS_MASTER_KEY");
        if (env != null && !env.isBlank()) {
            return "env:OBS_MASTER_KEY";
        }
        return defaultKeyFile == null ? "env:OBS_MASTER_KEY" : "file:" + defaultKeyFile.toString().replace('\\', '/');
    }

    public String masterKeyRef() {
        return masterKeyRef;
    }

    /** Encrypts with the configured master key; throws IllegalArgumentException when there is none. */
    public String encrypt(String plain) {
        return SecretCipher.encrypt(plain, masterKey());
    }

    /**
     * The form in which a secret typed on a screen is saved: references and ENC values as they are;
     * plain text is encrypted (kept as typed only by a resolver that was never given the settings).
     */
    public String protect(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String v = value.trim();
        if (isReference(v) || SecretCipher.isEncrypted(v)) {
            return v;
        }
        return configured ? encrypt(value) : value;
    }

    /**
     * A password typed for a Test (setup, Add environment), where plain text is not used: encrypted
     * with the master key when there is one, else with a key of this run only, never written anywhere. So a Test works
     * before the first setup has made the master key.
     */
    public String protectForCheck(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String v = value.trim();
        if (isReference(v) || SecretCipher.isEncrypted(v) || !configured) {
            return protect(value);
        }
        return masterKey() != null ? encrypt(value) : SecretCipher.encrypt(value, RUN_KEY);
    }

    /** The key of this run for {@link #protectForCheck}: random, in memory only. */
    private static final String RUN_KEY = SecretCipher.generateKey();

    private String decrypt(String enc) {
        String key = masterKey();
        if (key == null) {
            // a password typed for a Test before there is a master key
            try {
                return SecretCipher.decrypt(enc, RUN_KEY);
            } catch (RuntimeException notThisRun) {
                // not one of those: said below
            }
            warnOnce("nokey", "An ENC(...) password cannot be decrypted: the master key " + masterKeyRef + " is not available on this host.");
            return null;
        }
        String[] fp = keyFingerprint;
        if (fp == null || !fp[0].equals(key)) {
            fp = new String[] {key, SecretCipher.fingerprint(key)};
            keyFingerprint = fp;
        }
        String cacheKey = fp[1] + '|' + enc;
        String hit = decrypted.get(cacheKey);
        if (hit != null) {
            return hit;
        }
        String plain;
        try {
            plain = SecretCipher.decrypt(enc, key);
        } catch (IllegalArgumentException wrongKey) {
            // typed for a Test before the master key existed (the key made since by the setup)
            try {
                plain = SecretCipher.decrypt(enc, RUN_KEY);
            } catch (RuntimeException notThisRun) {
                throw wrongKey;
            }
        }
        if (decrypted.size() > MAX_CACHE) {
            decrypted.clear();
        }
        decrypted.put(cacheKey, plain);
        return plain;
    }

    private String resolveReference(String value) throws Exception {
        if (value.startsWith("env:")) {
            String name = value.substring(4).trim();
            String v = System.getenv(name);
            return v != null ? v : System.getProperty(name);
        }
        if (value.startsWith("file:")) {
            return readFile(Path.of(value.substring(5).trim()));
        }
        if (value.startsWith("vault:")) {
            return resolveVault(value.substring(6).trim());
        }
        return value;
    }

    private String readFile(Path p) throws IOException {
        String k = p.toString();
        long now = System.currentTimeMillis();
        FileCached c = fileCache.get(k);
        if (c != null && now - c.checkedAt() < FILE_RECHECK_MS) {
            return c.value();
        }
        if (!Files.isReadable(p)) {
            fileCache.remove(k);
            return null;
        }
        long mtime = Files.getLastModifiedTime(p).toMillis();
        long size = Files.size(p);
        if (c != null && c.mtime() == mtime && c.size() == size) {
            fileCache.put(k, new FileCached(c.value(), mtime, size, now));
            return c.value();
        }
        if (size > 64 * 1024) {
            throw new IOException("secret file is larger than 64 KB");
        }
        String content = Files.readString(p, StandardCharsets.UTF_8);
        int nl = content.indexOf('\n');
        String v = (nl >= 0 ? content.substring(0, nl) : content).trim();
        if (fileCache.size() > MAX_CACHE) {
            fileCache.clear();
        }
        fileCache.put(k, new FileCached(v, mtime, size, now));
        return v;
    }

    private void warnOnce(String key, String message) {
        if (warned.add(key)) {
            LOG.warn(message);
        }
    }

    /** Safe text for logs and screens: shows the reference or the kind of value, never the secret. */
    public static String describe(String value) {
        if (value == null || value.isBlank()) {
            return "(not set)";
        }
        if (isReference(value.trim())) {
            return value.trim();
        }
        return isEncrypted(value) ? "(encrypted)" : "(plain text)";
    }

    private String resolveVault(String ref) throws Exception {
        Cached c = vaultCache.get(ref);
        if (c != null && System.currentTimeMillis() - c.at() < VAULT_CACHE.toMillis()) {
            return c.value();
        }
        String addr = System.getenv("VAULT_ADDR");
        String token = System.getenv("VAULT_TOKEN");
        if (addr == null || token == null) {
            LOG.warn("vault: reference used but VAULT_ADDR / VAULT_TOKEN are not set");
            return null;
        }
        String path = ref;
        String field = null;
        int hash = ref.indexOf('#');
        if (hash > 0) {
            path = ref.substring(0, hash);
            field = ref.substring(hash + 1);
        }
        // KV v2: secret/ebx/prod-obs -> /v1/secret/data/ebx/prod-obs
        int slash = path.indexOf('/');
        String apiPath = slash > 0 ? path.substring(0, slash) + "/data" + path.substring(slash) : path;
        HttpRequest req = HttpRequest.newBuilder(URI.create(stripSlash(addr) + "/v1/" + apiPath))
                .timeout(Duration.ofSeconds(5))
                .header("X-Vault-Token", token)
                .GET().build();
        HttpResponse<String> rsp = HttpCalls.send(http, req, HttpResponse.BodyHandlers.ofString());
        if (rsp.statusCode() != 200) {
            LOG.warn("Vault returned HTTP {} for {}", rsp.statusCode(), path);
            return null;
        }
        JsonNode data = mapper.readTree(rsp.body()).path("data").path("data");
        String value = null;
        if (field != null) {
            value = data.path(field).asString(null);
        } else if (data.has("value")) {
            value = data.path("value").asString(null);
        } else {
            Iterator<JsonNode> it = data.iterator();
            if (it.hasNext()) {
                value = it.next().asString(null);
            }
        }
        vaultCache.put(ref, new Cached(value, System.currentTimeMillis()));
        return value;
    }

    private static String stripSlash(String s) {
        return s.endsWith("/") ? s.substring(0, s.length() - 1) : s;
    }
}
