package com.on.ebx.observability.api;

import com.on.ebx.observability.config.ConfigService;
import com.on.ebx.observability.config.ConfigValidator;
import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.config.SecretCipher;
import com.on.ebx.observability.config.SecretKeys;
import com.on.ebx.observability.config.SecretResolver;
import com.on.ebx.observability.config.SecureFiles;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Configuration > Passwords (administrators): plain or encrypted, the master key, and each password of the settings. */
@RestController
@RequestMapping("/api/v1")
public class SecretsController {

    private final ConfigService config;
    private final ConfigView view;
    private final SecretResolver secrets;

    public SecretsController(ConfigService config, ConfigView view, SecretResolver secrets) {
        this.config = config;
        this.view = view;
        this.secrets = secrets;
    }

    // ---------------------------------------------------------------- passwords (plain or encrypted)
    @GetMapping("/admin/secrets")
    public Map<String, Object> secretsStatus() {
        ObsConfig c = config.get();
        String key = secrets.masterKey();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("mode", c.getSecrets().encrypted() ? "encrypted" : "plain");
        out.put("masterKey", SecretResolver.describe(c.getSecrets().getMasterKey()));
        out.put("keyAvailable", key != null);
        out.put("fingerprint", key == null ? null : SecretCipher.fingerprint(key));
        List<Map<String, Object>> rows = new ArrayList<>();
        ConfigValidator.secretValues(c).forEach((k, v) -> {
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("key", k);
            r.put("kind", SecretResolver.isReference(v.trim()) ? "reference" : SecretResolver.isEncrypted(v) ? "encrypted" : "plain");
            r.put("value", SecretResolver.describe(v));
            boolean ok = secrets.canResolve(v);
            r.put("resolves", ok);
            r.put("problem", ok ? null : secretProblem(v, c.getSecrets().encrypted(), key != null));
            r.put("removable", !k.equals("obs.security.admin.password"));
            rows.add(r);
        });
        out.put("secrets", rows);
        return out;
    }

    /** Why a stored password cannot be used on this server, in plain words. */
    static String secretProblem(String v, boolean encryptedMode, boolean keyAvailable) {
        String t = v.trim();
        if (t.startsWith("env:")) {
            String name = t.substring(4).trim();
            return "the environment variable " + name + " is not set for the service" + (System.getenv(name) == null ? "" : " (or its value cannot be read)");
        }
        if (t.startsWith("file:")) {
            Path f = Path.of(t.substring(5).trim());
            return Files.isRegularFile(f) ? "the file " + f + " is empty or cannot be read" : "the file " + f + " does not exist";
        }
        if (t.startsWith("vault:")) {
            return "Vault did not give it (check VAULT_ADDR, VAULT_TOKEN and the path)";
        }
        if (SecretResolver.isEncrypted(t)) {
            return keyAvailable ? "it was encrypted with another master key" : "no master key on this server to decrypt it";
        }
        return encryptedMode ? "plain text is refused in Encrypted mode" : "it cannot be used";
    }

    public record SecretForm(String key, String value, Boolean remove) { }

    /**
     * Sets one password of the configuration directly (Configuration > Passwords): the value typed is stored encrypted
     * in Encrypted mode (as typed in Plain mode); an env:, file: or vault: reference is stored as it is. Remove takes
     * the setting out of the file (for a feature that is not used).
     */
    @PutMapping("/admin/secrets/value")
    public Map<String, Object> setSecret(@RequestBody SecretForm form) throws IOException {
        ObsConfig c = config.get();
        String k = form == null || form.key() == null ? "" : form.key().trim();
        if (!ConfigValidator.secretValues(c).containsKey(k)) {
            throw new IllegalArgumentException("Not a password of this configuration: " + k);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        if (Boolean.TRUE.equals(form.remove())) {
            if (k.equals("obs.security.admin.password")) {
                throw new IllegalArgumentException("The admin password cannot be removed here: change it instead.");
            }
            Map<String, String> v = new LinkedHashMap<>();
            v.put(k, null);
            config.setValues(v);
            out.put("removed", true);
        } else {
            String raw = form.value() == null ? "" : form.value();
            if (raw.isBlank()) {
                throw new IllegalArgumentException("Type the password, or a reference (env:NAME, file:path, vault:path#field).");
            }
            boolean reference = SecretResolver.isReference(raw.trim());
            if (!reference && c.getSecrets().encrypted() && secrets.masterKey() == null) {
                throw new IllegalArgumentException("No master key on this server to encrypt it: create a master key file first.");
            }
            String stored = reference ? raw.trim() : secrets.protect(raw);
            config.setValues(Map.of(k, stored));
            boolean ok = secrets.canResolve(stored);
            out.put("stored", reference ? "reference" : SecretResolver.isEncrypted(stored) ? "encrypted" : "plain");
            out.put("resolves", ok);
            out.put("problem", ok ? null : secretProblem(stored, c.getSecrets().encrypted(), secrets.masterKey() != null));
        }
        out.put("warnings", view.warnings());
        return out;
    }

    public record EncryptForm(String value) { }

    /** Encrypts one value with the master key; the answer is the ENC(...) text to paste into the file. */
    @PostMapping("/admin/secrets/encrypt")
    public Map<String, Object> encryptValue(@RequestBody EncryptForm form) {
        if (form == null || form.value() == null || form.value().isEmpty()) {
            throw new IllegalArgumentException("Type the password to encrypt.");
        }
        return Map.of("encrypted", secrets.encrypt(form.value()));
    }

    /** Rewrites every plain-text password in the file as ENC(...); references are left alone. */
    @PostMapping("/admin/secrets/encrypt-all")
    public Map<String, Object> encryptAll() throws IOException {
        if (secrets.masterKey() == null) {
            throw new IllegalArgumentException("No master key is available: set OBS_MASTER_KEY, or create a key file first.");
        }
        int n = config.encryptPlainSecrets(SecretKeys::isSecret, secrets::encrypt);
        return Map.of("encrypted", n, "warnings", view.warnings());
    }

    /** Creates a random master key in a file next to the store (once) and points obs.secrets.master-key at it. */
    @PostMapping("/admin/secrets/key-file")
    public Map<String, Object> createKeyFile() throws IOException {
        Path dir = config.get().secretsDir();
        Path file = dir.resolve("master.key");
        boolean created = false;
        if (!Files.exists(file)) {
            // readable by the account of the service only, from the moment it exists
            SecureFiles.createOwnerOnly(file, SecretCipher.generateKey() + System.lineSeparator());
            created = true;
        }
        Map<String, String> v = new LinkedHashMap<>();
        v.put("obs.secrets.master-key", "file:" + file.toString().replace('\\', '/'));
        config.setValues(v);
        return Map.of("file", file.toString(), "created", created, "warnings", view.warnings());
    }
}
