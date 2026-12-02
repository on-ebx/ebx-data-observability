package com.on.ebx.observability.config;

import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/**
 * Keeps the passwords of the settings file encrypted (the default, obs.secrets.mode=encrypted):
 * <ul>
 *   <li>the master key: when none is available and none is named, one is made, obs.home/secrets/master.key, readable by
 *       the service's account only, and obs.secrets.master-key points at it. Never when the file already holds
 *       ENC(...) values: a new key could not read them, so the screens say the key is missing instead;</li>
 *   <li>passwords still written in plain text (an older settings file, one edited by hand) are replaced by their
 *       ENC(...) form, so nothing stops working and nothing stays readable in the file.</li>
 * </ul>
 * Done at start, before the first collection ({@code CollectorService} depends on it), when switching to encrypted on
 * the Passwords screen, and after the raw settings file is saved from the screens. Nothing happens before the first-run
 * setup has written a settings file, nor with obs.secrets.mode=plain.
 */
@Component
public class SecretsGuard {

    private static final Logger LOG = LoggerFactory.getLogger(SecretsGuard.class);

    private final ConfigService config;
    private final SecretResolver secrets;

    public SecretsGuard(ConfigService config, SecretResolver secrets) {
        this.config = config;
        this.secrets = secrets;
    }

    /** What was done: the key file made (or null) and how many plain passwords were encrypted. */
    public record Result(Path keyFileCreated, int encrypted) { }

    @PostConstruct
    void atStart() {
        try {
            protect();
        } catch (Exception e) {
            // never stops the service: the Passwords screen and the banner say what is wrong
            LOG.error("Passwords could not be encrypted at start: {}", e.getMessage());
        }
    }

    /** In encrypted mode: makes the master key when needed, then encrypts the plain passwords of the file. */
    public synchronized Result protect() throws IOException {
        if (!Files.isRegularFile(config.file())) {
            return new Result(null, 0);
        }
        secrets.configure(config.get());
        if (!config.get().getSecrets().encrypted()) {
            return new Result(null, 0);
        }
        Path created = ensureKey();
        if (secrets.masterKey() == null) {
            return new Result(created, 0);
        }
        int n = config.encryptPlainSecrets(SecretKeys::isSecret, secrets::encrypt);
        if (n > 0) {
            LOG.warn("{} password(s) written in plain text in {} were encrypted (ENC).", n, config.file());
        }
        return new Result(created, n);
    }

    /**
     * Makes the default master key when no key is available, none is named and nothing is encrypted yet; returns the
     * key file made, or null when nothing was made (a key is there, or one cannot be made safely: logged).
     */
    public synchronized Path ensureKey() throws IOException {
        ObsConfig c = config.get();
        secrets.configure(c);
        if (secrets.masterKey() != null) {
            return null;
        }
        if (!ObsConfig.Secrets.automaticKey(c.getSecrets().getMasterKey())) {
            LOG.error("The master key {} is not available on this host: passwords cannot be encrypted or read. Make it available, "
                    + "or remove obs.secrets.master-key to use a key file made by the service.", SecretResolver.describe(c.getSecrets().getMasterKey()));
            return null;
        }
        if (ConfigValidator.secretValues(c).values().stream().anyMatch(SecretResolver::isEncrypted)) {
            LOG.error("The settings hold ENC(...) passwords but their master key is not on this host (OBS_MASTER_KEY, or {}). "
                    + "Restore that key; a new one could not read them.", secrets.defaultKeyFile());
            return null;
        }
        Path file = c.secretsDir().resolve(SecretResolver.DEFAULT_KEY_FILE);
        if (!Files.exists(file)) {
            SecureFiles.createOwnerOnly(file, SecretCipher.generateKey() + System.lineSeparator());
            LOG.warn("Master key created: {} (readable by this account only). Back it up: without it, the encrypted passwords "
                    + "cannot be read.", file);
        }
        config.setValues(Map.of("obs.secrets.master-key", "file:" + file.toString().replace('\\', '/')));
        secrets.configure(config.get());
        return file;
    }
}
