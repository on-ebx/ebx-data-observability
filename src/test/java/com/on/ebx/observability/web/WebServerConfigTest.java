package com.on.ebx.observability.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.config.SecretResolver;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/** The HTTPS key store is checked before Tomcat uses it, so a bad one never stops the service. */
class WebServerConfigTest {

    @TempDir
    Path dir;

    private Path keyStore(String password) throws Exception {
        Path ks = dir.resolve("obs-https.p12");
        String keytool = Path.of(System.getProperty("java.home"), "bin", "keytool").toString();
        Process p = new ProcessBuilder(keytool, "-genkeypair", "-alias", "obs", "-keyalg", "RSA", "-keysize", "2048",
                "-validity", "30", "-storetype", "PKCS12", "-keystore", ks.toString(), "-storepass", password,
                "-dname", "CN=localhost").redirectErrorStream(true).start();
        assertThat(p.waitFor(60, TimeUnit.SECONDS)).isTrue();
        assertThat(p.exitValue()).isZero();
        return ks;
    }

    @Test
    void keyStoreIsCheckedBeforeUse() throws Exception {
        SecretResolver secrets = new SecretResolver(new ObjectMapper());
        ObsConfig.Https https = new ObsConfig.Https();
        https.setEnabled(true);
        assertThat(WebServerConfig.checkKeyStore(https, secrets)).contains("key-store is not set");

        https.setKeyStore(dir.resolve("missing.p12").toString());
        assertThat(WebServerConfig.checkKeyStore(https, secrets)).contains("not found");

        https.setKeyStore(keyStore("changeit-123").toString());
        https.setKeyStorePassword("wrong-password");
        assertThat(WebServerConfig.checkKeyStore(https, secrets)).contains("cannot be opened");

        https.setKeyStorePassword("changeit-123");
        assertThat(WebServerConfig.checkKeyStore(https, secrets)).isNull();

        https.setKeyAlias("nope");
        assertThat(WebServerConfig.checkKeyStore(https, secrets)).contains("no entry named 'nope'");
        https.setKeyAlias("obs");
        assertThat(WebServerConfig.checkKeyStore(https, secrets)).isNull();
    }
}
