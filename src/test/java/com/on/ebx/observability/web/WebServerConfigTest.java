package com.on.ebx.observability.web;

import tools.jackson.databind.ObjectMapper;
import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.config.SecretResolver;
import org.apache.catalina.valves.RemoteIpValve;
import org.junit.jupiter.api.Test;
import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;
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

    @Test
    void onlyTheListedProxiesAreTrustedForForwardedHeaders() {
        TomcatServletWebServerFactory none = new TomcatServletWebServerFactory();
        WebServerConfig.trustProxies(none, List.of());
        assertThat(none.getEngineValves()).isEmpty();

        TomcatServletWebServerFactory f = new TomcatServletWebServerFactory();
        WebServerConfig.trustProxies(f, List.of("10.0.0.5", "::1"));
        RemoteIpValve v = (RemoteIpValve) f.getEngineValves().iterator().next();
        Pattern trusted = Pattern.compile(v.getInternalProxies());
        assertThat(trusted.matcher("10.0.0.5").matches()).isTrue();
        assertThat(trusted.matcher("::1").matches()).isTrue();
        // not Tomcat's default (every private network), and no look-alikes
        assertThat(trusted.matcher("10.0.0.6").matches()).isFalse();
        assertThat(trusted.matcher("10.0.0.50").matches()).isFalse();
        assertThat(trusted.matcher("192.168.1.1").matches()).isFalse();
        assertThat(v.getHostHeader()).isEqualTo("X-Forwarded-Host");
    }
}
