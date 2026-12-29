package com.on.ebx.observability.config;

import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

class SecretResolverTest {

    @TempDir
    Path dir;
    private final SecretResolver r = new SecretResolver(new ObjectMapper());
    private final ObsConfig.Secrets s = new ObsConfig.Secrets();
    private String key;

    @BeforeEach
    void setUp() throws Exception {
        key = SecretCipher.generateKey();
        Path kf = dir.resolve("master.key");
        Files.writeString(kf, key + "\n");
        s.setMasterKey("file:" + kf);
        r.configure(s);
    }

    @Test
    void anOlderPlainModeIsIgnored() {
        s.setMode("plain");
        r.configure(s);
        assertThat(r.resolve("s3cret")).isNull();
        assertThat(r.resolve(SecretCipher.encrypt("s3cret", key))).isEqualTo("s3cret");
        assertThat(r.protect("typed")).startsWith("ENC(");
        assertThat(r.protectForCheck("typed")).startsWith("ENC(");
    }

    /** Only a resolver that was never given the settings (a command-line tool, a test) uses a value as given. */
    @Test
    void withoutTheSettingsAValueIsUsedAsGiven() {
        SecretResolver bare = new SecretResolver(new ObjectMapper());
        assertThat(bare.resolve("s3cret")).isEqualTo("s3cret");
        assertThat(bare.protect("typed")).isEqualTo("typed");
    }

    @Test
    void plainTextIsRefusedAndWhatIsTypedIsEncrypted() {
        assertThat(r.resolve("s3cret")).isNull();
        String saved = r.protect("typed");
        assertThat(saved).startsWith("ENC(");
        assertThat(r.resolve(saved)).isEqualTo("typed");
        assertThat(r.protect("env:X")).isEqualTo("env:X");
        assertThat(r.resolveLenient("https://hooks.example.com/x")).isEqualTo("https://hooks.example.com/x");
    }

    @Test
    void aFileMayHoldAnEncValue() throws Exception {
        Path f = dir.resolve("pw.txt");
        Files.writeString(f, SecretCipher.encrypt("from-file", key) + "\n");
        assertThat(r.resolve("file:" + f)).isEqualTo("from-file");
    }

    @Test
    void withoutTheKeyEncValuesDoNotResolve() {
        String enc = SecretCipher.encrypt("x", key);
        s.setMasterKey("env:OBS_TEST_KEY_THAT_IS_NOT_SET");
        r.configure(s);
        assertThat(r.resolve(enc)).isNull();
        assertThat(r.masterKey()).isNull();
    }

    /** A Test before the first setup made the master key: the typed password is still used, and never saved. */
    @Test
    void aPasswordTypedForATestWorksBeforeThereIsAMasterKey() throws Exception {
        s.setMasterKey("env:OBS_TEST_KEY_THAT_IS_NOT_SET");
        r.configure(s);
        assertThat(r.masterKey()).isNull();
        String forCheck = r.protectForCheck("typed");
        assertThat(forCheck).startsWith("ENC(");
        assertThat(r.resolve(forCheck)).isEqualTo("typed");
        assertThat(r.protectForCheck("env:X")).isEqualTo("env:X");
        assertThat(r.protectForCheck(" ")).isNull();
        // the setup then makes the master key: the value typed for the Test still resolves in this run
        r.configure(fileKey());
        assertThat(r.resolve(forCheck)).isEqualTo("typed");
        // with a master key it is encrypted with that key, as when saved
        assertThat(SecretCipher.decrypt(r.protectForCheck("again"), key)).isEqualTo("again");
    }

    private ObsConfig.Secrets fileKey() {
        ObsConfig.Secrets k = new ObsConfig.Secrets();
        k.setMasterKey("file:" + dir.resolve("master.key"));
        return k;
    }

    @Test
    void describeNeverShowsTheSecret() {
        assertThat(SecretResolver.describe("s3cret")).isEqualTo("(plain text)");
        assertThat(SecretResolver.describe(SecretCipher.encrypt("s3cret", key))).isEqualTo("(encrypted)");
        assertThat(SecretResolver.describe("env:A")).isEqualTo("env:A");
    }

    @Test
    void cachedResolutionIsFastUnderLoad() {
        // compared with one real decryption on the same machine, so a slow or busy machine cannot fail it
        String enc = SecretCipher.encrypt("hot", key);
        r.resolve(enc);
        long c0 = System.nanoTime();
        SecretCipher.decrypt(SecretCipher.encrypt("cold", key), key);
        long oneDecryption = System.nanoTime() - c0;
        long t0 = System.nanoTime();
        for (int i = 0; i < 1_000; i++) {
            r.resolve(enc);
        }
        long thousandCached = System.nanoTime() - t0;
        assertThat(thousandCached).as("1,000 cached look-ups vs one key derivation").isLessThan(oneDecryption);
    }
}
