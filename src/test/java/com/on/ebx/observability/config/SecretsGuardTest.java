package com.on.ebx.observability.config;

import com.on.ebx.observability.harness.TestEnv;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;

import static org.assertj.core.api.Assertions.assertThat;

/** Passwords are encrypted by default: the master key is made when needed, and plain passwords in the file are encrypted. */
class SecretsGuardTest {

    @TempDir
    Path dir;

    private static final String PLAIN = "obs.security.admin.user=admin\nobs.security.admin.password=Adm1n-secret\nobs.mail.password=mail-secret\n";

    @Test
    void anOlderPlainFileGetsAKeyAndItsPasswordsEncrypted() throws Exception {
        try (TestEnv env = new TestEnv(dir, PLAIN)) {
            SecretsGuard guard = new SecretsGuard(env.config, env.secrets);
            SecretsGuard.Result r = guard.protect();

            Path key = env.config.get().secretsDir().resolve("master.key");
            assertThat(r.keyFileCreated()).isEqualTo(key);
            assertThat(r.encrypted()).isEqualTo(2);
            if (SecureFiles.posix(key)) {
                assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(key))).isEqualTo("rw-------");
            }
            String file = Files.readString(env.file);
            assertThat(file).doesNotContain("Adm1n-secret", "mail-secret").contains("obs.security.admin.password=ENC(")
                    .contains("obs.secrets.master-key=file:");
            // and they still work
            ObsConfig c = env.config.get();
            assertThat(env.secrets.resolve(c.getSecurity().getAdmin().getPassword())).isEqualTo("Adm1n-secret");
            assertThat(env.secrets.resolve(c.getMail().getPassword())).isEqualTo("mail-secret");
            // a second start changes nothing
            assertThat(guard.protect()).isEqualTo(new SecretsGuard.Result(null, 0));
        }
    }

    @Test
    void anOlderPlainModeNoLongerKeepsPasswordsReadable() throws Exception {
        try (TestEnv env = new TestEnv(dir, "obs.secrets.mode=plain\n" + PLAIN)) {
            SecretsGuard.Result r = new SecretsGuard(env.config, env.secrets).protect();
            assertThat(r.encrypted()).isEqualTo(2);
            assertThat(Files.readString(env.file)).doesNotContain("Adm1n-secret", "mail-secret");
            assertThat(env.secrets.resolve(env.config.get().getSecurity().getAdmin().getPassword())).isEqualTo("Adm1n-secret");
        }
    }

    @Test
    void noNewKeyWhenEncryptedPasswordsLostTheirs() throws Exception {
        String enc = SecretCipher.encrypt("Adm1n-secret", SecretCipher.generateKey());
        try (TestEnv env = new TestEnv(dir, "obs.security.admin.password=" + enc + "\nobs.mail.password=mail-secret\n")) {
            assertThat(new SecretsGuard(env.config, env.secrets).protect()).isEqualTo(new SecretsGuard.Result(null, 0));
            // a new key could not read the ENC value: nothing made, nothing rewritten
            assertThat(env.config.get().secretsDir().resolve("master.key")).doesNotExist();
            assertThat(Files.readString(env.file)).contains("mail-secret");
        }
    }

    @Test
    void aNamedKeyThatIsMissingIsNeverReplaced() throws Exception {
        try (TestEnv env = new TestEnv(dir, "obs.secrets.master-key=file:" + dir.resolve("elsewhere.key").toString().replace('\\', '/') + "\n" + PLAIN)) {
            assertThat(new SecretsGuard(env.config, env.secrets).protect()).isEqualTo(new SecretsGuard.Result(null, 0));
            assertThat(env.config.get().secretsDir().resolve("master.key")).doesNotExist();
        }
    }

    @Test
    void anExistingDefaultKeyFileIsUsed() throws Exception {
        try (TestEnv env = new TestEnv(dir, PLAIN)) {
            Path key = env.config.get().secretsDir().resolve("master.key");
            SecureFiles.createOwnerOnly(key, SecretCipher.generateKey() + "\n");
            env.secrets.configure(env.config.get());
            assertThat(env.secrets.masterKey()).isNotNull();
            SecretsGuard.Result r = new SecretsGuard(env.config, env.secrets).protect();
            assertThat(r.keyFileCreated()).isNull();
            assertThat(r.encrypted()).isEqualTo(2);
        }
    }
}
